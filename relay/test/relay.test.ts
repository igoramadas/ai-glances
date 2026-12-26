import assert from "node:assert/strict"
import { test, type TestContext } from "node:test"
import worker, { Channel, type Env } from "../src/index.ts"

const TOKEN = "a".repeat(43)
const TTL_MS = 24 * 60 * 60_000

function setup() {
  const channels = new Map<string, { channel: Channel; data: Map<string, unknown>; alarm: number | null }>()
  const env: Env = {
    CHANNELS: {
      idFromName: (name) => name,
      get: (id) => {
        const name = id as string
        let entry = channels.get(name)
        if (!entry) {
          const data = new Map<string, unknown>()
          const created = { data, alarm: null as number | null, channel: null as unknown as Channel }
          created.channel = new Channel({
            storage: {
              get: async <T>(key: string) => data.get(key) as T | undefined,
              put: async (key, value) => void data.set(key, value),
              getAlarm: async () => created.alarm,
              setAlarm: async (time) => void (created.alarm = time),
              deleteAlarm: async () => void (created.alarm = null),
              deleteAll: async () => data.clear(),
            },
          })
          channels.set(name, (entry = created))
        }
        return { fetch: (request) => entry.channel.fetch(request) }
      },
    },
  }
  const ask = (method: string, token: string | null = TOKEN, body?: string, path = "/v1/usage") =>
    worker.fetch(
      new Request(`https://relay.test${path}`, { method, body: body ?? null, headers: token ? { authorization: `Bearer ${token}` } : {} }),
      env,
    )
  return { env, channels, ask }
}

test("an upload is answered with its age, only to its own token", async (t: TestContext) => {
  t.mock.timers.enable({ apis: ["Date"] })
  const { ask, channels } = setup()
  assert.equal((await ask("GET")).status, 404)
  assert.equal((await ask("PUT", TOKEN, "c2VhbGVk")).status, 204)
  t.mock.timers.tick(90_000)
  assert.deepEqual(await (await ask("GET")).json(), { version: 1, age: 90, data: "c2VhbGVk" })
  assert.equal((await ask("GET", "b".repeat(43))).status, 404)
  assert.ok([...channels.keys()].every((name) => /^[0-9a-f]{64}$/.test(name)), "the token itself isn't a name")
})

test("an upload expires, unless a newer one arrives", async (t) => {
  t.mock.timers.enable({ apis: ["Date"] })
  const { ask, channels } = setup()
  await ask("PUT", TOKEN, "b25l")
  const [entry] = channels.values()
  t.mock.timers.tick(TTL_MS / 2)
  await ask("PUT", TOKEN, "dHdv")
  assert.equal(entry!.alarm, TTL_MS)
  t.mock.timers.tick(TTL_MS / 2)
  await entry!.channel.alarm()
  assert.equal(entry!.alarm, TTL_MS * 1.5)
  t.mock.timers.tick(TTL_MS / 2)
  assert.equal((await ask("GET")).status, 404)
  await entry!.channel.alarm()
  assert.equal(entry!.data.size, 0)
})

test("delete removes the upload", async () => {
  const { ask } = setup()
  await ask("PUT", TOKEN, "b25l")
  assert.equal((await ask("DELETE")).status, 204)
  assert.equal((await ask("GET")).status, 404)
})

test("what isn't a small upload with a token is refused", async () => {
  const { ask, env, channels } = setup()
  assert.equal((await ask("GET", null)).status, 401)
  assert.equal((await ask("GET", "short")).status, 401)
  assert.equal((await ask("POST")).status, 405)
  assert.equal((await ask("GET", TOKEN, undefined, "/other")).status, 404)
  assert.equal((await ask("GET", null, undefined, "/health")).status, 200)
  assert.equal((await ask("PUT", TOKEN, "a".repeat(32_769))).status, 413)
  assert.equal((await ask("PUT", TOKEN, "not base64!")).status, 400)
  env.LIMIT = { limit: async () => ({ success: false }) }
  assert.equal((await ask("GET")).status, 429)
  assert.equal(channels.size, 0)
})
