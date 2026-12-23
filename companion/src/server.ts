import { createHash, timingSafeEqual } from "node:crypto"
import { createServer, type Server } from "node:http"
import type { UsageResponse } from "./types.ts"

const hash = (value: string) => createHash("sha256").update(value).digest()

/** Two addresses: `/health` for anyone, and `/v1/usage` for whoever has the token. */
export function createUsageServer(token: string, usage: () => Promise<UsageResponse>): Server {
  const expected = hash(`Bearer ${token}`)
  const server = createServer(async (request, response) => {
    const send = (status: number, body: object, headers: Record<string, string> = {}) => {
      response.writeHead(status, { "content-type": "application/json", "cache-control": "no-store", ...headers })
      response.end(JSON.stringify(body))
    }
    // Nothing here reads a body.
    request.resume()
    const path = request.url?.split("?", 1)[0]
    if (path !== "/health" && path !== "/v1/usage") return send(404, { error: "not_found" })
    if (request.method !== "GET") return send(405, { error: "method_not_allowed" }, { allow: "GET" })
    if (path === "/health") return send(200, { status: "ok" })
    // Hashes have the same length, so the comparison takes the same time whatever was sent.
    if (!timingSafeEqual(hash(request.headers.authorization ?? ""), expected)) {
      return send(401, { error: "unauthorized" }, { "www-authenticate": "Bearer" })
    }
    try {
      send(200, await usage())
    } catch {
      send(500, { error: "internal" })
    }
  })
  server.requestTimeout = 10_000
  server.headersTimeout = 10_000
  server.maxConnections = 100
  return server
}
