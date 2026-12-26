import assert from "node:assert/strict"
import { mkdtemp, readFile, rm, stat, writeFile } from "node:fs/promises"
import type { AddressInfo } from "node:net"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { test, type TestContext } from "node:test"
import { setImmediate } from "node:timers/promises"
import { ConfigError, loadConfig, newToken, parseConfig } from "../src/config.ts"
import { isLoopback, isPrivate } from "../src/network.ts"
import { createUsageServer } from "../src/server.ts"
import { PROVIDER_IDS, UsageError, type Limit, type ProviderId, type UsageResponse } from "../src/types.ts"
import { createRead, Usage, type Read } from "../src/usage.ts"
import { fakeFetch, fakeRun, used } from "./helpers.ts"

const MINUTE = 60_000
const TOKEN = newToken()
const byId = async (usage: Usage, id: ProviderId) => (await usage.get()).providers.find((provider) => provider.id === id)!

// Cache

test("the background loop warms, refreshes and stops without requests", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout", "Date"] })
  let reads = 0
  const usage = new Usage(async () => [used("5h", ++reads)], 5)
  usage.start()
  usage.start()
  assert.equal(reads, PROVIDER_IDS.length)
  assert.equal((await usage.get(0)).providers[0]?.limits[0]?.usedPercent, 1)
  t.mock.timers.tick(5 * MINUTE - 1)
  assert.equal(reads, PROVIDER_IDS.length)
  t.mock.timers.tick(1)
  assert.equal(reads, 2 * PROVIDER_IDS.length)
  await setImmediate()
  assert.equal((await usage.get(0)).providers[0]?.limits[0]?.usedPercent, PROVIDER_IDS.length + 1)
  usage.stop()
  t.mock.timers.tick(5 * MINUTE)
  assert.equal(reads, 2 * PROVIDER_IDS.length)
})

test("failed providers retry at their own deadlines without waiting for a slow read", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout", "Date"] })
  const reads = new Map<ProviderId, number>()
  const usage = new Usage(async (id) => {
    const count = (reads.get(id) ?? 0) + 1
    reads.set(id, count)
    if (id === "claude") return new Promise(() => {})
    if (count === 1 && id === "zai") throw new UsageError("unavailable", "No answer.")
    if (count === 1 && id === "deepseek") throw new UsageError("rate_limited", "Later.", 2 * MINUTE)
    return []
  }, 5)
  t.after(() => usage.stop())
  usage.start()
  await setImmediate()
  t.mock.timers.tick(MINUTE - 1)
  assert.equal(reads.get("zai"), 1)
  t.mock.timers.tick(1)
  assert.equal(reads.get("zai"), 2)
  assert.equal(reads.get("deepseek"), 1)
  await setImmediate()
  t.mock.timers.tick(MINUTE)
  assert.equal(reads.get("deepseek"), 2)
  assert.equal(reads.get("chatgpt"), 1)
  assert.equal(reads.get("claude"), 1)
})

test("a reading is kept for the cache time and shared by requests at the same time", async () => {
  let time = 1_798_000_000_000
  let reads = 0
  const usage = new Usage(async () => { reads++; return [used("5h", reads)] }, 5, () => time)
  await Promise.all([usage.get(), usage.get(), usage.get()])
  assert.equal(reads, PROVIDER_IDS.length)
  time += 5 * MINUTE - 1
  assert.equal((await byId(usage, "claude")).readAt, "2026-12-23T04:26:40.000Z")
  assert.equal(reads, PROVIDER_IDS.length)
  time += 1
  await usage.get()
  assert.equal(reads, 2 * PROVIDER_IDS.length)
})

test("a provider that fails keeps its last figures and doesn't touch the others", async () => {
  let time = 1_798_000_000_000
  let broken = false
  const usage = new Usage(async (id) => {
    if (broken && id === "claude") throw new UsageError("unavailable", "No answer.")
    if (broken && id === "zai") throw new Error("boom")
    return [used("5h", 10)]
  }, 5, () => time)
  await usage.get()
  broken = true
  time += 5 * MINUTE
  const log = console.error
  const logged: string[] = []
  console.error = (line: string) => logged.push(line)
  const { providers } = await usage.get().finally(() => (console.error = log))
  const [claude, chatgpt] = providers
  assert.deepEqual(claude?.limits, [used("5h", 10)])
  assert.equal(claude?.readAt, "2026-12-23T04:26:40.000Z")
  assert.deepEqual(claude?.error, { code: "unavailable", message: "No answer." })
  assert.equal(chatgpt?.error, null)
  assert.equal(chatgpt?.readAt, "2026-12-23T04:31:40.000Z")
  assert.equal(providers.find(({ id }) => id === "zai")?.error?.code, "unavailable")
  assert.deepEqual(logged, ["zai: unexpected Error"])
  // Failures are tried again after a minute.
  broken = false
  time += MINUTE
  assert.equal((await byId(usage, "claude")).error, null)
})

test("a pause a provider asked for is kept", async () => {
  let time = 0
  let reads = 0
  const usage = new Usage(async (id) => {
    if (id === "zai") { reads++; throw new UsageError("rate_limited", "Later.", 10 * MINUTE) }
    return []
  }, 1, () => time)
  for (const minutes of [0, 9, 1]) { time += minutes * MINUTE; await usage.get() }
  assert.equal(reads, 2)
})

test("a forced read respects rate-limit backoff but still reads other providers", async () => {
  let time = 0
  let limited = 0
  let other = 0
  const usage = new Usage(async (id) => {
    if (id === "zai" && ++limited === 1) throw new UsageError("rate_limited", "Later.", MINUTE)
    if (id === "claude") other++
    return [used("5h", 1)]
  }, 5, () => time)
  await usage.get(undefined, true)
  time = MINUTE - 1
  const { providers } = await usage.get(undefined, true)
  assert.equal(providers.find(({ id }) => id === "zai")?.error?.code, "rate_limited")
  assert.equal(limited, 1)
  assert.equal(other, 2)
  time++
  await usage.get(undefined, true)
  assert.equal(limited, 2)
})

test("a slow provider doesn't hold up the answer", async () => {
  let finish = () => {}
  const read: Read = (id) => id === "claude" ? new Promise((resolve) => (finish = () => resolve([used("5h", 7)]))) : Promise.resolve([used("5h", 1)])
  const usage = new Usage(read, 5, Date.now, 20)
  const early = await usage.get()
  assert.equal(early.providers[0]?.error?.code, "unavailable")
  assert.deepEqual(early.providers[1]?.limits, [used("5h", 1)])
  finish()
  assert.deepEqual((await byId(usage, "claude")).limits, [used("5h", 7)])
})

test("only what is set up is read", async () => {
  const config = parseConfig({ token: TOKEN, providers: {
    claude: false, chatgpt: { command: "/no/such/codex" }, antigravity: false, meta: false, copilot: false, grok: false, deepseek: { key: "secret" }, zai: { key: " " },
  } })
  const { run, calls } = fakeRun({})
  const { fetch, urls } = fakeFetch({ balance: { balance_infos: [{ currency: "USD", total_balance: "1" }] } })
  const { providers } = await new Usage(createRead(config, run, fetch), 5).get()
  assert.deepEqual(providers.filter(({ error }) => error?.code !== "not_configured").map(({ id }) => id), ["deepseek"])
  assert.equal(calls.length, 0)
  assert.equal(urls.length, 1)
})

test("copilot is read with its command, or with a key when there is one", async () => {
  const read = async (copilot: object) => {
    const { run, calls } = fakeRun({})
    const { fetch, urls } = fakeFetch({ "/usage": { usageItems: [] }, "/user": { login: "monalisa" } })
    await createRead(parseConfig({ token: TOKEN, providers: { copilot } }), run, fetch)("copilot").catch(() => {})
    return [calls.length, urls.length]
  }
  // Any program will do as the command, because nothing is really run.
  const command = process.execPath
  assert.deepEqual(await read({ command, key: "" }), [1, 0])
  assert.deepEqual(await read({ command, key: "secret" }), [0, 2])
})

// HTTP

async function start(t: TestContext, usage: Usage): Promise<string> {
  const server = createUsageServer({ token: TOKEN, password: null, url: null, cacheMinutes: 5 }, usage)
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve))
  t.after(() => { server.close(); server.closeAllConnections() })
  return `http://127.0.0.1:${(server.address() as AddressInfo).port}`
}

test("usage needs the token, health doesn't", async (t) => {
  let reads = 0
  const url = await start(t, new Usage(async () => { reads++; return [used("5h", 1)] }, 5))
  const get = (path: string, authorization?: string, method = "GET") =>
    fetch(url + path, { method, headers: authorization === undefined ? {} : { authorization } })
  for (const authorization of [undefined, "", "Bearer ", `Bearer ${TOKEN}x`, `Bearer ${TOKEN.slice(1)}`, TOKEN, `Basic ${TOKEN}`]) {
    const response = await get("/v1/usage", authorization)
    assert.equal(response.status, 401)
    assert.deepEqual(await response.json(), { error: "unauthorized" })
  }
  assert.equal((await get(`/v1/usage?token=${TOKEN}`)).status, 401)
  assert.equal((await get("/v1/usage?refresh=1")).status, 401)
  assert.equal(reads, 0)

  const response = await get("/v1/usage", `Bearer ${TOKEN}`)
  assert.equal(response.status, 200)
  assert.equal(response.headers.get("cache-control"), "no-store")
  assert.equal(response.headers.get("access-control-allow-origin"), null)
  const body = await response.json() as { version: number; providers: object[] }
  assert.equal(body.version, 1)
  assert.deepEqual(Object.keys(body.providers[0]!), ["id", "name", "readAt", "limits", "error"])
  assert.equal(body.providers.length, 13)

  assert.deepEqual(await (await get("/health")).json(), { status: "ok" })
  assert.equal((await get("/v1/usage", `Bearer ${TOKEN}`, "POST")).status, 405)
  assert.equal((await get("/v2/usage", `Bearer ${TOKEN}`)).status, 404)
})

test("normal requests use the cache even during an explicit refresh", { timeout: 5_000 }, async (t) => {
  let reads = 0
  const { promise: reading, resolve: started } = Promise.withResolvers<void>()
  const { promise: result, resolve: finish } = Promise.withResolvers<Limit[]>()
  const usage = new Usage(async (id) => {
    if (id !== "claude") return []
    if (++reads === 1) return [used("5h", 1)]
    started()
    return result
  }, 5)
  usage.start()
  t.after(() => usage.stop())
  await usage.get(0)
  const url = await start(t, usage)
  const get = async (query = "") => {
    const response = await fetch(`${url}/v1/usage${query}`, { headers: { authorization: `Bearer ${TOKEN}` } })
    assert.equal(response.status, 200)
    return (await response.json() as UsageResponse).providers[0]
  }
  assert.deepEqual((await get("?refresh=0"))?.limits, [used("5h", 1)])
  assert.equal(reads, 1)
  const fresh = get("?refresh=1")
  try {
    await reading
    assert.deepEqual((await get())?.limits, [used("5h", 1)])
    assert.equal(reads, 2)
  } finally {
    finish([used("5h", 7)])
  }
  assert.deepEqual((await fresh)?.limits, [used("5h", 7)])
  assert.deepEqual((await get("?refresh=true"))?.limits, [used("5h", 7)])
  assert.equal(reads, 3)
})

test("a cached request waits for pending initial reads after other providers have finished", async (t) => {
  const { promise, reject } = Promise.withResolvers<Limit[]>()
  const usage = new Usage(async (id) => id === "claude" ? promise : [used("5h", 1)], 5)
  usage.start()
  t.after(() => usage.stop())
  await setImmediate()
  const cached = usage.get(0)
  reject(new UsageError("not_configured", "No command."))
  assert.equal((await cached).providers[0]?.error?.code, "not_configured")
})

test("a cached request only waits up to the warm-up timeout", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout", "Date"] })
  const usage = new Usage(async (id) => id === "claude" ? new Promise(() => {}) : [used("5h", 1)], 5, Date.now, 20)
  usage.start()
  t.after(() => usage.stop())
  const cached = usage.get(0)
  await setImmediate()
  t.mock.timers.tick(20)
  const { providers } = await cached
  assert.equal(providers[0]?.error?.code, "unavailable")
  assert.deepEqual(providers[1]?.limits, [used("5h", 1)])
})

// Config

test("the first start writes a private config with a random token", async (t) => {
  const folder = join(await mkdtemp(join(tmpdir(), "aiglances-")), "config")
  t.after(() => rm(join(folder, ".."), { recursive: true }))
  const { token, host, port } = await loadConfig(folder, {})
  assert.match(token, /^[\w-]{43}$/)
  assert.deepEqual([host, port], ["127.0.0.1", 8377])
  const file = join(folder, "config.json")
  assert.equal((await stat(file)).mode & 0o777, 0o600)
  assert.equal((await stat(folder)).mode & 0o777, 0o700)
  assert.equal((await loadConfig(folder, {})).token, token)

  await writeFile(file, `{"token":"${token}", oops`)
  await assert.rejects(loadConfig(folder, {}), (error: Error) => error instanceof ConfigError && !error.message.includes(token))
  assert.match(await readFile(file, "utf8"), /oops/)
})

test("mistakes in the config are named", () => {
  const wrong: [object, RegExp][] = [
    [{}, /"token"/], [{ token: "short" }, /"token"/], [{ token: TOKEN, prot: 1 }, /"prot"/], [{ token: TOKEN, port: 70_000 }, /"port"/],
    [{ token: TOKEN, url: "ftp://a" }, /"url"/], [{ token: TOKEN, providers: { openai: {} } }, /"providers.openai"/],
    [{ token: TOKEN, providers: { claude: { command: "claude" } } }, /absolute/], [{ token: TOKEN, providers: { zai: { kye: "" } } }, /"providers.zai.kye"/],
    [{ token: TOKEN, providers: { claude: { key: "sk" } } }, /"providers.claude.key"/],
  ]
  for (const [config, message] of wrong) assert.throws(() => parseConfig(config), message)
})

test("environment variables win over the file", () => {
  const token = newToken()
  const config = parseConfig(
    { token: TOKEN, port: 1, providers: { "opencode-go": { key: "file" }, copilot: { key: "file", monthlyAllowance: 1500 } } },
    { AIGLANCES_KEY_DEVIN: "env", AIGLANCES_TOKEN: token, AIGLANCES_PORT: "9000", AIGLANCES_HOST: "10.0.0.2", AIGLANCES_KEY_OPENCODE_GO: "env" },
  )
  assert.deepEqual([config.token, config.port, config.host], [token, 9000, "10.0.0.2"])
  assert.deepEqual([config.providers["opencode-go"].key, config.providers.devin.key], ["env", "env"])
  assert.deepEqual([config.providers.copilot.key, config.providers.copilot.monthlyAllowance], ["file", 1500])
})

test("private addresses", () => {
  for (const address of ["127.0.0.1", "10.1.2.3", "172.31.0.1", "192.168.1.20", "100.101.1.1", "::1", "fd7a::1", "fe80::1"]) assert.ok(isPrivate(address), address)
  for (const address of ["8.8.8.8", "172.32.0.1", "100.128.0.1", "0.0.0.0", "::", "2001:db8::1", "home.example"]) assert.ok(!isPrivate(address), address)
  for (const host of ["localhost", "127.0.0.1", "::1", "[::1]"]) assert.ok(isLoopback(host), host)
  for (const host of ["192.168.1.20", "fd7a::1", "[fd7a::1]", "127.example.com", "127.0.0.1.nip.io"]) assert.ok(!isLoopback(host), host)
})
