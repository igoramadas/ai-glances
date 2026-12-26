/**
 * Keeps the last upload of every companion server until its app asks for it. Uploads are encrypted with a key the relay
 * never gets. There are no accounts: each token has its own channel, found by the token's hash.
 */

/** An upload that isn't replaced within this time is deleted. */
const TTL_MS = 24 * 60 * 60_000
const MAX_UPLOAD = 32_768

interface Storage {
  get<T>(key: string): Promise<T | undefined>
  put(key: string, value: unknown): Promise<void>
  getAlarm(): Promise<number | null>
  setAlarm(time: number): Promise<void>
  deleteAlarm(): Promise<void>
  deleteAll(): Promise<void>
}

export interface Env {
  CHANNELS: {
    idFromName(name: string): unknown
    get(id: unknown): { fetch(request: Request): Promise<Response> }
  }
  LIMIT?: { limit(options: { key: string }): Promise<{ success: boolean }> }
}

interface Upload {
  data: string
  storedAt: number
}

const answer = (status: number, body: object | null = null, headers: Record<string, string> = {}) =>
  new Response(body && JSON.stringify(body), {
    status,
    headers: { ...(body && { "content-type": "application/json" }), "cache-control": "no-store", "x-content-type-options": "nosniff", ...headers },
  })

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const { pathname } = new URL(request.url)
    if (pathname === "/health") return answer(200, { status: "ok" })
    if (pathname !== "/v1/usage") return answer(404, { error: "not_found" })
    const { method } = request
    if (!["GET", "PUT", "DELETE"].includes(method)) return answer(405, { error: "method_not_allowed" }, { allow: "GET, PUT, DELETE" })

    const client = request.headers.get("cf-connecting-ip") ?? ""
    if (env.LIMIT && !(await env.LIMIT.limit({ key: client })).success) return answer(429, { error: "rate_limited" }, { "retry-after": "60" })

    const token = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(request.headers.get("authorization") ?? "")?.[1]
    if (!token) return answer(401, { error: "unauthorized" }, { "www-authenticate": "Bearer" })

    let body: string | null = null
    if (method === "PUT") {
      if (Number(request.headers.get("content-length")) > MAX_UPLOAD) return answer(413, { error: "too_large" })
      body = await readText(request, MAX_UPLOAD)
      if (body === null) return answer(413, { error: "too_large" })
      if (!/^[A-Za-z0-9_-]+$/.test(body)) return answer(400, { error: "invalid" })
    }

    const hash = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(token))
    const channel = env.CHANNELS.get(env.CHANNELS.idFromName([...new Uint8Array(hash)].map((byte) => byte.toString(16).padStart(2, "0")).join("")))
    // The channel gets neither the token nor anything about who asked.
    return channel.fetch(new Request("https://channel/", { method, body }))
  },
}

/** The body as text, or null when it is longer than [max]. It stops reading there. */
async function readText(request: Request, max: number): Promise<string | null> {
  const decoder = new TextDecoder()
  let text = ""
  let size = 0
  for await (const chunk of request.body ?? []) {
    size += chunk.byteLength
    if (size > max) return null
    text += decoder.decode(chunk, { stream: true })
  }
  return text + decoder.decode()
}

/** A Durable Object with the last upload of one token. */
export class Channel {
  private readonly storage: Storage

  constructor(state: { storage: Storage }) {
    this.storage = state.storage
  }

  async fetch(request: Request): Promise<Response> {
    if (request.method === "PUT") {
      await this.storage.put("upload", { data: await request.text(), storedAt: Date.now() } satisfies Upload)
      if ((await this.storage.getAlarm()) === null) await this.storage.setAlarm(Date.now() + TTL_MS)
      return answer(204)
    }
    if (request.method === "DELETE") {
      await this.storage.deleteAlarm()
      await this.storage.deleteAll()
      return answer(204)
    }
    const upload = await this.storage.get<Upload>("upload")
    if (!upload || Date.now() - upload.storedAt >= TTL_MS) return answer(404, { error: "no_data" })
    // The age in seconds, so the app needs no clock that agrees with anyone else's.
    return answer(200, { version: 1, age: Math.max(0, Math.round((Date.now() - upload.storedAt) / 1000)), data: upload.data })
  }

  /** Set once per lifetime of an upload, and moved on while new ones arrive, to write as little as possible. */
  async alarm(): Promise<void> {
    const upload = await this.storage.get<Upload>("upload")
    if (upload && Date.now() < upload.storedAt + TTL_MS) await this.storage.setAlarm(upload.storedAt + TTL_MS)
    else await this.storage.deleteAll()
  }
}
