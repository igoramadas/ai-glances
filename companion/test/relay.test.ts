import assert from "node:assert/strict"
import { createDecipheriv } from "node:crypto"
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { test } from "node:test"
import { ConfigError, loadConfig, newToken, parseConfig, readRelay, saveRelay } from "../src/config.ts"
import type { Fetch } from "../src/http.ts"
import { setupLink } from "../src/network.ts"
import { canUpload, HEARTBEAT, newRelayCode, RELAY_URL, relayKeys, RelayPusher, seal, type RelaySettings } from "../src/relay.ts"
import { Usage } from "../src/usage.ts"
import { used } from "./helpers.ts"

/** The apps' tests use the same code, token and message. */
const CODE = "relay_AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"

function open(key: Buffer, sealed: string): string {
  const bytes = Buffer.from(sealed, "base64url")
  const decipher = createDecipheriv("aes-256-gcm", key, bytes.subarray(0, 12))
  decipher.setAAD(Buffer.from("ai-glances-relay-v1")).setAuthTag(bytes.subarray(-16))
  return decipher.update(bytes.subarray(12, -16), undefined, "utf8") + decipher.final("utf8")
}

test("the token and key come from the code, and only the key opens an upload", () => {
  const { token, key } = relayKeys(CODE)
  assert.equal(token.length, 43)
  assert.ok(!CODE.includes(token) && token !== key.toString("base64url"))
  assert.equal(open(key, seal(key, "figures")), "figures")
  assert.throws(() => open(relayKeys(newRelayCode()).key, seal(key, "figures")))
})

test("changed figures are uploaded at once, unchanged ones now and then", async () => {
  let time = 1_798_000_000_000
  let percent = 1
  const uploads: string[] = []
  let status = 204
  const fetch: Fetch = async (url, init) => {
    assert.equal(url, `${RELAY_URL}/v1/usage`)
    assert.equal(new Headers(init.headers).get("authorization"), `Bearer ${relayKeys(CODE).token}`)
    assert.equal(init.redirect, "manual")
    uploads.push(String(init.body))
    return new Response(null, { status, headers: status === 429 ? { "retry-after": "120" } : {} })
  }
  const usage = new Usage(async () => [used("5h", percent)], 1, () => time)
  const relay = { code: CODE, url: RELAY_URL }
  const pusher = new RelayPusher(relay, async () => relay, usage, fetch, () => time)
  await usage.get()
  await pusher.push()
  await pusher.push()
  assert.equal(uploads.length, 1)
  assert.ok(!uploads[0]!.includes("claude"))
  assert.equal(JSON.parse(open(relayKeys(CODE).key, uploads[0]!)).providers[0].limits[0].usedPercent, 1)
  time += HEARTBEAT
  await pusher.push()
  assert.equal(uploads.length, 2)
  percent = 2
  time += 60_000
  await usage.get()
  status = 429
  await pusher.push()
  status = 204
  await pusher.push()
  assert.equal(uploads.length, 3)
  time += 120_000
  await pusher.push()
  assert.equal(uploads.length, 4)
})

/** A pusher whose saved setting can change, and what it asks of the relay. [during] runs while an upload is on its way. */
function pushing(during: () => void | Promise<void> = () => {}) {
  const relay: RelaySettings = { code: CODE, url: RELAY_URL }
  const state = { time: 1_798_000_000_000, saved: async (): Promise<RelaySettings | null> => ({ ...relay }), requests: [] as string[] }
  const fetch: Fetch = async (url, init) => {
    assert.equal(new Headers(init.headers).get("authorization"), `Bearer ${relayKeys(CODE).token}`)
    if (init.method === "PUT") await during()
    state.requests.push(`${init.method} ${new URL(url).host}`)
    return new Response(null, { status: 204 })
  }
  const usage = new Usage(async () => [used("5h", 1)], 1, () => state.time)
  return { state, pusher: new RelayPusher(relay, () => state.saved(), usage, fetch, () => state.time) }
}
const PUT = `PUT ${new URL(RELAY_URL).host}`
const DELETE = `DELETE ${new URL(RELAY_URL).host}`

test("a running server stops for good when the relay is turned off or its setting changes", async () => {
  for (const saved of [null, { code: newRelayCode(), url: RELAY_URL }, { code: CODE, url: "https://relay.example.com" }]) {
    const { state, pusher } = pushing()
    await pusher.push()
    const before = state.saved
    state.saved = async () => saved
    state.time += HEARTBEAT
    await pusher.push()
    state.saved = before
    state.time += HEARTBEAT
    await pusher.push()
    assert.deepEqual(state.requests, [PUT, DELETE])
  }
})

test("an upload that was on its way when the relay was turned off is deleted", async () => {
  for (const fails of [false, true]) {
    const { state, pusher } = pushing(() => {
      state.saved = async () => null
      // The relay can have it although the answer got lost.
      if (fails) throw new Error("timeout")
    })
    await pusher.push()
    // At once, not at the next upload.
    assert.deepEqual(state.requests, fails ? [DELETE] : [PUT, DELETE])
    state.time += HEARTBEAT
    await pusher.push()
    assert.equal(state.requests.at(-1), DELETE)
  }
})

test("nothing is uploaded while the setting can't be read, and an unchecked upload is checked again", async () => {
  const { state, pusher } = pushing()
  const saved = state.saved
  const unreadable = async () => { throw new Error("half-edited") }
  state.saved = unreadable
  await pusher.push()
  assert.deepEqual(state.requests, [])
  state.saved = saved
  await pusher.push()
  assert.deepEqual(state.requests, [PUT])

  // Turned off during an upload, and unreadable right after it.
  const other = pushing(() => { other.state.saved = unreadable })
  await other.pusher.push()
  other.state.saved = async () => null
  await other.pusher.push()
  assert.deepEqual(other.state.requests, [PUT, DELETE])
})

test("reading the saved relay setting never writes the file", async (t) => {
  const folder = await mkdtemp(join(tmpdir(), "relay-"))
  t.after(() => rm(folder, { recursive: true }))
  const file = join(folder, "config.json")
  await assert.rejects(readRelay(folder))
  await assert.rejects(readFile(file))
  for (const content of ["", '{"relay":', "[]", '"text"', '{"relay":{"code":"relay_half"}}']) {
    await writeFile(file, content)
    await assert.rejects(readRelay(folder), content)
    assert.equal(await readFile(file, "utf8"), content)
  }
  await writeFile(file, JSON.stringify({ relay: { code: CODE } }))
  assert.deepEqual(await readRelay(folder), { code: CODE, url: RELAY_URL })
  await writeFile(file, "{}")
  assert.equal(await readRelay(folder), null)
})

test("the demo uploads only to a relay on this computer", () => {
  const upload = (url: string, demo: boolean) => canUpload(parseConfig({ token: newToken(), relay: { code: CODE, url } }).relay!, demo)
  for (const url of [RELAY_URL, "http://192.168.1.20:8787", "https://localhost.example.com"]) {
    assert.equal(upload(url, true), false, url)
    assert.equal(upload(url, false), true, url)
  }
  for (const url of ["http://localhost:8787", "http://127.0.0.1:8787", "http://[::1]:8787"]) assert.equal(upload(url, true), true, url)
})

test("only the relay's link names its mode, whatever the token looks like", () => {
  // Released apps read this one.
  assert.equal(setupLink("http://192.168.1.20:8377", CODE), `aiglances://server?url=http%3A%2F%2F192.168.1.20%3A8377&token=${CODE}`)
  assert.equal(setupLink(RELAY_URL, CODE, "relay"), `aiglances://server?url=${encodeURIComponent(RELAY_URL)}&token=${CODE}&mode=relay`)
})

test("the relay is off unless set, and needs HTTPS outside private networks", async (t) => {
  const token = newToken()
  assert.equal(parseConfig({ token }).relay, null)
  assert.deepEqual(parseConfig({ token, relay: { code: CODE } }).relay, { code: CODE, url: RELAY_URL })
  assert.equal(parseConfig({ token, relay: { code: CODE, url: "http://127.0.0.1:8787/" } }).relay?.url, "http://127.0.0.1:8787")
  for (const relay of [{ code: "relay_short" }, { code: CODE, url: "http://example.com" }, { code: CODE, url: "http://127.example.com" }, { code: CODE, extra: 1 }, "on"]) {
    assert.throws(() => parseConfig({ token, relay }), ConfigError)
  }
  const folder = await mkdtemp(join(tmpdir(), "relay-"))
  t.after(() => rm(folder, { recursive: true }))
  const before = await loadConfig(folder, {})
  await saveRelay(folder, { code: CODE })
  assert.equal((await loadConfig(folder, {})).relay?.code, CODE)
  await saveRelay(folder, null)
  assert.deepEqual(await loadConfig(folder, {}), before)
})
