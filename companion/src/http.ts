import { parseObject, type Json } from "./json.ts"
import { UsageError } from "./types.ts"

const TIMEOUT_MS = 15_000

export type Fetch = (url: string, init: RequestInit) => Promise<Response>

/** Gets JSON with [key] as the bearer token. */
export async function getJson(fetch: Fetch, url: string, key: string, headers: Record<string, string> = {}): Promise<Json> {
  // Anything else can't be sent in a header.
  if (!isSendable(key)) throw keyRejected()
  return requestJson(fetch, url, { headers: { authorization: `Bearer ${key}`, ...headers } })
}

/** Posts [body], for a provider that reads the key from there. */
export const postJson = (fetch: Fetch, url: string, body: Json): Promise<Json> =>
  requestJson(fetch, url, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) })

/** Whether [key] has only characters a key can have. */
export const isSendable = (key: string): boolean => /^[\x21-\x7e]+$/.test(key)

/** Redirects are refused, so a key can't end up at another host. */
async function requestJson(fetch: Fetch, url: string, init: RequestInit & { headers: Record<string, string> }): Promise<Json> {
  let status: number
  let retryAfter: number
  let body: string
  try {
    const response = await fetch(url, {
      ...init,
      headers: { accept: "application/json", "user-agent": "AIGlances-companion", ...init.headers },
      redirect: "manual",
      signal: AbortSignal.timeout(TIMEOUT_MS),
    })
    status = response.status
    retryAfter = Number(response.headers.get("retry-after"))
    body = await response.text()
  } catch {
    throw new UsageError("unavailable", "The provider didn't answer.")
  }
  if (status === 401) throw keyRejected()
  if (status === 403 || status === 404) {
    throw new UsageError("no_access", "The key can't read usage. The plan may have ended, or the key lacks a permission.")
  }
  if (status === 429) throw rateLimited(retryAfter > 0 ? retryAfter * 1000 : null)
  if (status < 200 || status > 299) throw new UsageError("unavailable", "The provider answered with an error.")
  return parseObject(body)
}

export const keyRejected = () => new UsageError("sign_in", "The key was rejected. Set a new one on the server.")
export const rateLimited = (retryAfterMs: number | null = null) =>
  new UsageError("rate_limited", "The provider asked for a pause. The server tries again later.", retryAfterMs)
