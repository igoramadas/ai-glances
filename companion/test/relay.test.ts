import assert from "node:assert/strict"
import { createDecipheriv } from "node:crypto"
import { mkdtemp, rm } from "node:fs/promises"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { test } from "node:test"
import { ConfigError, loadConfig, newToken, parseConfig, saveRelay } from "../src/config.ts"
import type { Fetch } from "../src/http.ts"
import { HEARTBEAT, newRelayCode, RELAY_URL, relayKeys, RelayPusher, seal } from "../src/relay.ts"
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
  const pusher = new RelayPusher({ code: CODE, url: RELAY_URL }, usage, fetch, () => time)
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
