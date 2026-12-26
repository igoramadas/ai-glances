import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http"
import type { Config } from "./config.ts"
import { DEVICE_DAYS, Login, sameSecret, SESSION_DAYS } from "./login.ts"
import { isHttps, isSameOrigin, readClient } from "./network.ts"
import { CONTENT_SECURITY_POLICY, FILES, homePage, loginPage } from "./page.ts"
import type { Usage } from "./usage.ts"

/** The page rather shows the last figures at once than waits for a slow provider. It loads again when that is done. */
const PAGE_WAIT = 1_500
const MAX_FORM = 4_096

const METHODS: Record<string, string> = { "/health": "GET", "/v1/usage": "GET" }
const PAGE_METHODS: Record<string, string> = {
  "/": "GET", "/login": "GET, POST", "/logout": "GET, POST",
  ...Object.fromEntries(Object.keys(FILES).map((path) => [path, "GET"])),
}

const PAGE_HEADERS = {
  "content-type": "text/html; charset=utf-8",
  // A proxy like Cloudflare could otherwise add its own scripts.
  "cache-control": "no-store, no-transform",
  "content-security-policy": CONTENT_SECURITY_POLICY,
  "cross-origin-opener-policy": "same-origin",
  "cross-origin-resource-policy": "same-origin",
  // With "no-referrer", browsers don't say where a form came from.
  "referrer-policy": "same-origin",
  "x-content-type-options": "nosniff",
  "x-frame-options": "DENY",
  "x-robots-tag": "noindex, nofollow",
}

type ServerConfig = Pick<Config, "token" | "password" | "url" | "cacheMinutes">

/**
 * `/health` for anyone, `/v1/usage` for whoever has the token, and the homepage for whoever has the password. Neither
 * secret opens what the other is for.
 */
export function createUsageServer(config: ServerConfig, usage: Usage, now: () => number = Date.now): Server {
  const { token, password, url, cacheMinutes } = config
  const login = password === null ? null : new Login(password, token, now)
  const methods = login ? { ...METHODS, ...PAGE_METHODS } : METHODS

  /** The homepage and its login. They work without scripts, so every answer is a page or leads to one. */
  async function answerPage(path: string, request: IncomingMessage, response: ServerResponse, login: Login): Promise<void> {
    const https = isHttps(request, url)
    // The browser itself keeps a "__Host-" cookie from being set by another server under the same domain.
    const names = https ? ["__Host-session", "__Host-device"] as const : ["ai-glances-session", "ai-glances-device"] as const
    const [session, device] = names.map((name) => readCookie(request, name))
    const cookie = (name: string, value: string, days: number) =>
      `${name}=${value}; Path=/; Max-Age=${days * 86_400}; HttpOnly; SameSite=Strict${https ? "; Secure" : ""}`
    const page = (status: number, body: string, headers: Record<string, string> = {}) =>
      response.writeHead(status, { ...PAGE_HEADERS, ...headers }).end(body)
    const goHome = (cookies: string[] = []) =>
      response.writeHead(303, { ...PAGE_HEADERS, location: "./", ...(cookies.length > 0 && { "set-cookie": cookies }) }).end()

    const file = FILES[path]
    if (file) {
      request.resume()
      response.writeHead(200, { "content-type": file.type, "cache-control": "public, max-age=86400", "x-content-type-options": "nosniff" })
      return void response.end(file.body)
    }
    if (path === "/") {
      request.resume()
      if (!login.isSignedIn(session)) return void page(200, loginPage())
      const figures = await usage.get(PAGE_WAIT)
      return void page(200, homePage(figures, cacheMinutes, usage.reading))
    }
    if (request.method === "GET") {
      request.resume()
      return void goHome()
    }
    if (!isSameOrigin(request, url)) {
      request.resume()
      return void page(403, loginPage("This came from another address. Open this page again, or set the server's \"url\" to the address you use."))
    }
    const form = await readForm(request)
    if (path === "/logout") {
      login.signOut(session)
      return void goHome([cookie(names[0], "", 0)])
    }
    const result = login.signIn(form.get("password") ?? "", { ...readClient(request), device })
    if (!("error" in result)) {
      return void goHome([cookie(names[0], result.session, SESSION_DAYS), cookie(names[1], result.device, DEVICE_DAYS)])
    }
    if (result.error === "wrong") return void page(403, loginPage("That password is wrong."))
    const minutes = Math.ceil(result.ms / 60_000)
    page(429, loginPage(`Too many wrong passwords. Try again in ${minutes === 1 ? "a minute" : `${minutes} minutes`}.`), {
      "retry-after": String(Math.ceil(result.ms / 1000)),
    })
  }

  const server = createServer(async (request, response) => {
    const send = (status: number, body: object, headers: Record<string, string> = {}) => {
      request.resume()
      response.writeHead(status, { "content-type": "application/json", "cache-control": "no-store", ...headers })
      response.end(JSON.stringify(body))
    }
    const target = request.url ?? ""
    const queryAt = target.indexOf("?")
    const path = queryAt < 0 ? target : target.slice(0, queryAt)
    const allow = Object.hasOwn(methods, path) ? methods[path] : undefined
    if (!allow) return send(404, { error: "not_found" })
    if (!allow.split(", ").includes(request.method ?? "")) return send(405, { error: "method_not_allowed" }, { allow })
    if (path === "/health") return send(200, { status: "ok" })
    try {
      if (login && path !== "/v1/usage") return await answerPage(path, request, response, login)
      if (!sameSecret(request.headers.authorization ?? "", `Bearer ${token}`)) {
        return send(401, { error: "unauthorized" }, { "www-authenticate": "Bearer" })
      }
      const refresh = queryAt < 0 ? null : new URLSearchParams(target.slice(queryAt + 1)).get("refresh")
      send(200, refresh === "1" || refresh === "true" ? await usage.get(undefined, true) : await usage.get(0))
    } catch (error) {
      // The browser left before it had sent everything.
      if (!request.complete) return void response.destroy()
      console.error(`${path}: unexpected ${error instanceof Error ? error.name : typeof error}`)
      if (response.headersSent) response.destroy()
      else send(500, { error: "internal" })
    }
  })
  server.requestTimeout = 10_000
  server.headersTimeout = 10_000
  // A stranger who keeps connections to the login open must not leave none for the phone.
  server.maxConnections = 1_000
  return server
}

function readCookie({ headers }: IncomingMessage, name: string): string | undefined {
  const start = `${name}=`
  return headers.cookie?.split(";").map((part) => part.trim()).find((part) => part.startsWith(start))?.slice(start.length)
}

/** Reads a form to its end, but keeps no more than a login needs. */
async function readForm(request: IncomingMessage): Promise<URLSearchParams> {
  let body = ""
  for await (const chunk of request.setEncoding("utf8")) if (body.length < MAX_FORM) body += chunk
  return new URLSearchParams(body.slice(0, MAX_FORM))
}
