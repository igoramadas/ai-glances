import assert from "node:assert/strict"
import { mkdtemp, readFile, rm, stat, writeFile } from "node:fs/promises"
import type { IncomingMessage } from "node:http"
import type { AddressInfo } from "node:net"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { test, type TestContext } from "node:test"
import { ConfigError, loadConfig, newPassword, newToken, parseConfig } from "../src/config.ts"
import { limit } from "../src/json.ts"
import { Login, type Visitor } from "../src/login.ts"
import { isHttps, isSameOrigin, readClient } from "../src/network.ts"
import { homePage, loginPage } from "../src/page.ts"
import { createUsageServer } from "../src/server.ts"
import { PROVIDER_IDS, UsageError, type Limit, type ProviderUsage } from "../src/types.ts"
import { Usage, type Read } from "../src/usage.ts"
import { used } from "./helpers.ts"

const MINUTE = 60_000
const TOKEN = newToken()
const PASSWORD = newPassword()

// Over HTTP

async function start(t: TestContext, { read = async () => [used("5h", 42)], url = null, password = PASSWORD }: { read?: Read; url?: string | null; password?: string | null } = {}) {
  const server = createUsageServer({ token: TOKEN, password, url, cacheMinutes: 5 }, new Usage(read, 5))
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve))
  t.after(() => { server.close(); server.closeAllConnections() })
  const base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`
  const get = (path: string, headers: Record<string, string> = {}) => fetch(base + path, { headers, redirect: "manual" })
  const post = (path: string, fields: Record<string, string>, headers: Record<string, string> = {}) =>
    fetch(base + path, { method: "POST", body: new URLSearchParams(fields), headers: { origin: base, ...headers }, redirect: "manual" })
  const cookies = (response: Response) => response.headers.getSetCookie().map((cookie) => cookie.split(";")[0]).join("; ")
  return { base, get, post, cookies }
}

test("the homepage needs the password, and signing out ends the session", async (t) => {
  let reads = 0
  const { get, post, cookies } = await start(t, { read: async () => { reads++; return [used("5h", 42)] } })
  const closed = await get("/")
  assert.equal(closed.status, 200)
  const login = await closed.text()
  assert.match(login, /type="password"/)
  // A stranger learns nothing about what is behind it, and can't make the server read anything.
  assert.doesNotMatch(login, /Claude|ChatGPT|\d+\.\d+\.\d+/)
  assert.equal(reads, 0)

  const wrong = await post("/login", { password: "wrong" })
  assert.equal(wrong.status, 403)
  assert.deepEqual(wrong.headers.getSetCookie(), [])
  assert.match(await wrong.text(), /That password is wrong/)

  const right = await post("/login", { password: PASSWORD })
  assert.equal(right.status, 303)
  assert.equal(right.headers.get("location"), "./")
  for (const cookie of right.headers.getSetCookie()) {
    assert.match(cookie, /; HttpOnly; SameSite=Strict$/)
    assert.doesNotMatch(cookie, /Secure/)
  }
  const cookie = cookies(right)
  const page = await (await get("/", { cookie })).text()
  assert.match(page, /42%/)
  for (const secret of [PASSWORD, TOKEN]) assert.ok(!page.includes(secret))
  assert.equal(reads, PROVIDER_IDS.length)
  await get("/", { cookie })
  assert.equal(reads, PROVIDER_IDS.length)

  const out = await post("/logout", {}, { cookie })
  assert.match(out.headers.getSetCookie()[0]!, /^ai-glances-session=; Path=\/; Max-Age=0/)
  // The old cookie is worth nothing, also for someone who kept a copy.
  assert.match(await (await get("/", { cookie })).text(), /type="password"/)
})

test("the token and the password don't open what the other is for", async (t) => {
  const { get, post, cookies } = await start(t)
  assert.equal((await post("/login", { password: TOKEN })).status, 403)
  assert.equal((await get("/v1/usage", { authorization: `Bearer ${PASSWORD}` })).status, 401)
  const cookie = cookies(await post("/login", { password: PASSWORD }))
  assert.equal((await get("/v1/usage", { cookie })).status, 401)
  assert.match(await (await get("/", { authorization: `Bearer ${TOKEN}` })).text(), /type="password"/)
})

test("a form from another site is refused", async (t) => {
  const { get, post, cookies } = await start(t)
  for (const origin of ["https://evil.example", "null", ""]) {
    const response = await post("/login", { password: PASSWORD }, { origin })
    assert.equal(response.status, 403, origin)
    assert.deepEqual(response.headers.getSetCookie(), [])
  }
  const cookie = cookies(await post("/login", { password: PASSWORD }))
  assert.equal((await post("/logout", {}, { cookie, origin: "https://evil.example" })).status, 403)
  assert.match(await (await get("/", { cookie })).text(), /42%/)
})

test("pages forbid scripts, frames, caching and search engines", async (t) => {
  const { get, post, cookies } = await start(t)
  const cookie = cookies(await post("/login", { password: PASSWORD }))
  for (const headers of [{}, { cookie }] as Record<string, string>[]) {
    const response = await get("/", headers)
    const policy = response.headers.get("content-security-policy")!
    assert.match(policy, /^default-src 'none'; style-src 'sha256-[\w+/=]+';.*frame-ancestors 'none'/)
    assert.doesNotMatch(policy, /script|unsafe/)
    assert.equal(response.headers.get("cache-control"), "no-store, no-transform")
    assert.equal(response.headers.get("x-frame-options"), "DENY")
    assert.equal(response.headers.get("x-robots-tag"), "noindex, nofollow")
    assert.doesNotMatch(await response.text(), /<script| style="|https?:/)
  }
  assert.equal((await get("/fonts/geist.woff2")).headers.get("content-type"), "font/woff2")
  assert.equal((await get("/fonts/..%2Fstyle.css")).status, 404)
  assert.equal((await get("/constructor")).status, 404)
  assert.equal((await post("/", {})).status, 405)
  assert.equal((await get("/login")).headers.get("location"), "./")
})

test("behind an HTTPS proxy the cookies are Secure", async (t) => {
  const { base, get, post, cookies } = await start(t)
  const proxied = { "x-forwarded-proto": "https", "x-forwarded-for": "203.0.113.9" }
  assert.equal((await post("/login", { password: PASSWORD }, proxied)).status, 403)
  const response = await post("/login", { password: PASSWORD }, { ...proxied, origin: base.replace("http:", "https:") })
  for (const cookie of response.headers.getSetCookie()) assert.match(cookie, /^__Host-\w+=[^;]+; Path=\/; .*; Secure$/)
  const cookie = cookies(response)
  assert.match(await (await get("/", { cookie, ...proxied })).text(), /42%/)
})

test("wrong passwords don't stop the phone, and a forged address doesn't give more tries", async (t) => {
  const { get, post } = await start(t)
  const guess = (forged: string) => post("/login", { password: "wrong" }, { "x-forwarded-for": `${forged}, 203.0.113.9` })
  for (let index = 0; index < 10; index++) assert.equal((await guess(`198.51.100.${index}`)).status, 403)
  const response = await guess("192.168.1.2")
  assert.equal(response.status, 429)
  assert.equal(response.headers.get("retry-after"), "900")
  assert.match(await response.text(), /Try again in 15 minutes/)
  // Not even the right one, or the limit would be no limit.
  assert.equal((await post("/login", { password: PASSWORD }, { "x-forwarded-for": "203.0.113.9" })).status, 429)
  assert.equal((await post("/login", { password: PASSWORD }, { "x-forwarded-for": "203.0.113.10" })).status, 303)
  assert.equal((await get("/v1/usage", { authorization: `Bearer ${TOKEN}`, "x-forwarded-for": "203.0.113.9" })).status, 200)
})

test("without a password there is no homepage", async (t) => {
  const { get, post } = await start(t, { password: null })
  assert.equal((await get("/")).status, 404)
  assert.equal((await post("/login", { password: "" })).status, 404)
  assert.equal((await get("/v1/usage", { authorization: `Bearer ${TOKEN}` })).status, 200)
})

// Tries and sessions

test("strangers can't lock out a known browser or the home network", () => {
  let time = 0
  const login = new Login(PASSWORD, TOKEN, () => time)
  const visitor = (address: string, values: Partial<Visitor> = {}): Visitor => ({ address, local: false, device: undefined, ...values })
  const first = login.signIn(PASSWORD, visitor("owner"))
  assert.ok("device" in first)
  for (let index = 0; index < 200; index++) assert.deepEqual(login.signIn("wrong", visitor(`stranger ${index}`)), { error: "wrong" })
  assert.deepEqual(login.signIn(PASSWORD, visitor("stranger 1000")), { error: "wait", ms: 15 * MINUTE })
  assert.ok("session" in login.signIn(PASSWORD, visitor("owner", { device: first.device })))
  assert.ok("session" in login.signIn(PASSWORD, visitor("192.168.1.5", { local: true })))
  // A made-up or changed device cookie is no way around the limit.
  for (const device of ["", ".", "a.b", `x${first.device}`, `${first.device}.x`]) {
    assert.ok("error" in login.signIn(PASSWORD, visitor("stranger 1000", { device })), device)
  }
  assert.deepEqual(login.signIn("wrong", visitor("outside", { local: true })), { error: "wrong" })
  assert.ok("session" in login.signIn(PASSWORD, visitor("outside", { local: true })))
  assert.ok("error" in login.signIn(PASSWORD, visitor("stranger 1000")))
  // A real one has its own limit.
  for (let index = 0; index < 10; index++) login.signIn("wrong", visitor("thief", { device: first.device }))
  assert.ok("error" in login.signIn(PASSWORD, visitor("thief", { device: first.device })))
  time += 15 * MINUTE
  assert.ok("session" in login.signIn(PASSWORD, visitor("stranger 1000")))
})

test("a session ends after 30 days, or with a new password", () => {
  let time = 0
  const login = new Login(PASSWORD, TOKEN, () => time)
  const result = login.signIn(PASSWORD, { address: "a", local: true, device: undefined })
  assert.ok("session" in result)
  time = 30 * 24 * 60 * MINUTE - 1
  assert.ok(login.isSignedIn(result.session))
  time++
  assert.ok(!login.isSignedIn(result.session))
  time = 0
  assert.ok(!new Login(newPassword(), TOKEN, () => time).isSignedIn(result.session))
})

// Behind a proxy

const request = (peer: string, headers: Record<string, string> = {}) => ({ headers, socket: { remoteAddress: peer } }) as unknown as IncomingMessage

test("the client's address is the last public one, and only a private proxy may name it", () => {
  const forwarded = (peer: string, value: string) => readClient(request(peer, { "x-forwarded-for": value }))
  assert.deepEqual(readClient(request("192.168.1.5")), { address: "192.168.1.5", local: true })
  assert.deepEqual(readClient(request("::ffff:192.168.1.5")), { address: "192.168.1.5", local: true })
  assert.deepEqual(readClient(request("203.0.113.9")), { address: "203.0.113.9", local: false })
  assert.deepEqual(forwarded("192.168.1.2", "1.1.1.1, 203.0.113.9, 192.168.1.3"), { address: "203.0.113.9", local: false })
  assert.deepEqual(forwarded("127.0.0.1", "100.100.1.1"), { address: "100.100.1.1", local: false })
  assert.deepEqual(forwarded("203.0.113.9", "192.168.1.5"), { address: "203.0.113.9", local: false })
  for (const value of ["", "outside", "unknown", "1.1.1.1, unknown", "1.1.1.1, "]) assert.equal(forwarded("192.168.1.2", value).address, "192.168.1.2", value)
  assert.equal(forwarded("::1", "2001:db8:0:1:aaaa::1").address, forwarded("::1", "2001:DB8::1:bbbb:0:0:2").address)
  assert.notEqual(forwarded("::1", "2001:db8:0:1::1").address, forwarded("::1", "2001:db8:0:2::1").address)
})

test("HTTPS and the origin are known from the proxy or the settings", () => {
  const url = "https://usage.example.com"
  assert.ok(isHttps(request("192.168.1.2", { "x-forwarded-proto": "https" }), null))
  assert.ok(!isHttps(request("203.0.113.9", { "x-forwarded-proto": "https" }), null))
  assert.ok(isHttps(request("192.168.1.2", { host: "usage.example.com" }), url))
  assert.ok(!isHttps(request("192.168.1.2", { host: "192.168.1.20:8377" }), url))
  assert.ok(isSameOrigin(request("192.168.1.2", { origin: url, host: "usage.example.com" }), null))
  assert.ok(isSameOrigin(request("192.168.1.2", { origin: url, host: "192.168.1.20:8377" }), url))
  assert.ok(!isSameOrigin(request("192.168.1.2", { origin: "https://example.com", host: "usage.example.com" }), url))
  assert.ok(!isSameOrigin(request("192.168.1.2", { host: "usage.example.com" }), url))
  assert.ok(isSameOrigin(request("192.168.1.2", { origin: "http://192.168.1.20:8377", host: "192.168.1.20:8377" }), url))
  assert.ok(!isSameOrigin(request("192.168.1.2", { origin: "http://usage.example.com", host: "usage.example.com" }), url))
  assert.ok(!isSameOrigin(request("192.168.1.2", { origin: "http://usage.example.com", host: "usage.example.com", "x-forwarded-proto": "https" }), null))
  assert.ok(!isSameOrigin(request("192.168.1.2", { origin: "ftp://usage.example.com", host: "usage.example.com" }), null))
})

// What the page shows

const NOW = "2026-12-23T12:00:00.000Z"
const at = (minutes: number) => new Date(Date.parse(NOW) + minutes * MINUTE).toISOString()
const provider = (values: Partial<ProviderUsage>): ProviderUsage => ({ id: "claude", name: "Claude", readAt: at(-3), limits: [], error: null, ...values })
const show = (providers: ProviderUsage[]) => homePage({ version: 1, generatedAt: NOW, providers }, 5).replace(/<style>.*<\/style>/s, "")

test("every kind of limit is shown as reported", () => {
  const page = show([
    provider({ limits: [used("5h", 42.4, at(125)), used("weekly", 83, at(3 * 1440 + 60), "Opus"), used("daily", 100, at(-5)), used("monthly", 130)] }),
    provider({ id: "deepseek", name: "DeepSeek", limits: [limit("balance", { amount: { value: 12.4, unit: "USD", kind: "left" } })] }),
    provider({ id: "copilot", name: "GitHub Copilot", limits: [limit("monthly", { amount: { value: 6720, unit: "credits", kind: "used" } })] }),
    provider({ id: "zai", name: "Z.ai", limits: [limit("monthly", { usedPercent: 9, toolsOnly: true })] }),
  ])
  for (const part of ["42%", "Resets in 2 h 5 min", "Opus · Weekly", "83%", "High", "Resets in 3 d 1 h", "Has reset since", "Limit reached", "130%", 'value="100"',
    "$12.40", "6,720 credits", "Tools · Monthly", "3 min ago", 'http-equiv="refresh" content="300"']) assert.ok(page.includes(part), part)
  assert.match(page, /<strong>Claude<\/strong> has used the most: 130% of its <span>monthly limit/)
})

test("failures, old figures and providers that aren't set up are told apart", () => {
  const page = show([
    provider({ readAt: at(-180), limits: [used("5h", 99)], error: { code: "unavailable", message: "No answer." } }),
    provider({ id: "zai", name: "Z.ai", readAt: null, error: { code: "sign_in", message: "The key was rejected." } }),
    provider({ id: "meta", name: "Meta Muse Code", readAt: null, error: { code: "not_configured", message: "There is no key." } }),
  ])
  assert.match(page, /Old, read <time[^>]*>3 h ago/)
  assert.match(page, /class="error">No answer\./)
  assert.match(page, /class="error">The key was rejected\./)
  assert.match(page, /Not set up: Meta Muse Code/)
  assert.doesNotMatch(page, /There is no key|has used the most/)
  assert.match(show([provider({ readAt: null, error: { code: "not_configured", message: "" } })]), /Nothing is set up yet/)
})

test("a provider's text can't become markup", () => {
  const evil = `<img src=x onerror=alert(1)>"'&`
  const amount = { value: 1, unit: evil, kind: "left" } as NonNullable<Limit["amount"]>
  const page = show([provider({ name: evil, limits: [used("5h", 1, null, evil), limit("balance", { amount })] }), provider({ error: { code: "unavailable", message: evil } })])
  assert.doesNotMatch(page, /<img src=x/)
  assert.ok(page.includes("&#60;img src=x onerror=alert(1)&#62;&#34;&#39;&#38;"))
  assert.doesNotMatch(loginPage(evil), /<img src=x/)
})

test("a slow provider doesn't hold up the page", async (t) => {
  const { get, post, cookies } = await start(t, { read: async (id) => {
    if (id === "claude") return new Promise(() => {})
    if (id === "zai") throw new UsageError("sign_in", "The key was rejected.")
    return [used("5h", 1)]
  } })
  const page = await (await get("/", { cookie: cookies(await post("/login", { password: PASSWORD })) })).text()
  assert.match(page, /Reading it for the first time/)
  assert.match(page, /content="5"/)
})

// Settings

test("a config from before the homepage gets a password and keeps the rest", async (t) => {
  const folder = await mkdtemp(join(tmpdir(), "aiglances-"))
  t.after(() => rm(folder, { recursive: true }))
  const file = join(folder, "config.json")
  const old = { token: TOKEN, host: "192.168.1.20", providers: { zai: { key: "secret" }, meta: false } }
  await writeFile(file, JSON.stringify(old))
  const { password } = await loadConfig(folder, {})
  assert.match(password!, /^([a-z2-9]{5}-){3}[a-z2-9]{5}$/)
  assert.deepEqual(JSON.parse(await readFile(file, "utf8")), { ...old, password })
  assert.equal((await stat(file)).mode & 0o777, 0o600)
  assert.equal((await loadConfig(folder, {})).password, password)

  // One from the environment isn't written down, and a mistake in the file changes nothing in it.
  await writeFile(file, JSON.stringify(old))
  assert.equal((await loadConfig(folder, { AIGLANCES_PASSWORD: "from the environment" })).password, "from the environment")
  assert.deepEqual(JSON.parse(await readFile(file, "utf8")), old)
  await writeFile(file, JSON.stringify({ ...old, prot: 1 }))
  await assert.rejects(loadConfig(folder, {}), ConfigError)
  assert.deepEqual(JSON.parse(await readFile(file, "utf8")), { ...old, prot: 1 })
})

test("a weak password is refused", () => {
  for (const password of ["short", "elevenchars", 123456789012, TOKEN]) assert.throws(() => parseConfig({ token: TOKEN, password }), /"password"/)
  assert.equal(parseConfig({ token: TOKEN, password: "twelve chars" }).password, "twelve chars")
  assert.equal(parseConfig({ token: TOKEN }).password, null)
})
