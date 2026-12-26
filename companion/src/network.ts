import type { IncomingMessage } from "node:http"
import { BlockList, isIP } from "node:net"
import { networkInterfaces } from "node:os"

const PRIVATE = new BlockList()
for (const [network, prefix] of [
  ["127.0.0.0", 8], ["10.0.0.0", 8], ["172.16.0.0", 12], ["192.168.0.0", 16], ["169.254.0.0", 16],
  // Shared address space, used by VPNs like Tailscale.
  ["100.64.0.0", 10],
] as const) PRIVATE.addSubnet(network, prefix, "ipv4")
for (const [network, prefix] of [["::1", 128], ["fc00::", 7], ["fe80::", 10]] as const) PRIVATE.addSubnet(network, prefix, "ipv6")

/** The same rule as in the app, which refuses plain HTTP to any other address. */
export const isPrivate = (address: string): boolean => {
  const family = isIP(address)
  return family !== 0 && PRIVATE.check(address, family === 6 ? "ipv6" : "ipv4")
}

export const isLoopback = (host: string): boolean => {
  const name = host.replace(/^\[|\]$/g, "").toLowerCase()
  return name === "localhost" || name === "::1" || (isIP(name) === 4 && name.startsWith("127."))
}

/** This computer's private addresses that others can reach. */
export const localAddresses = (): string[] =>
  Object.values(networkInterfaces()).flat()
    .filter((address) => address && !address.internal && address.family === "IPv4" && isPrivate(address.address))
    .map((address) => address!.address)

export const httpUrl = (host: string, port: number): string => `http://${isIP(host) === 6 ? `[${host}]` : host}:${port}`

/** What the QR codes contain. Without [mode], it is the server's own address and token. */
export const setupLink = (url: string, token: string, mode?: "relay"): string =>
  `aiglances://server?${new URLSearchParams({ url, token, ...(mode && { mode }) })}`

/**
 * Who sent a request. A proxy adds the address it got the request from at the end of X-Forwarded-For, and whatever came
 * before that can be made up, so the last public address counts. If that isn't an address, the proxy's own one does. The
 * header is ignored unless a private address sent it.
 */
export function readClient({ headers, socket }: IncomingMessage): { address: string; local: boolean } {
  const peer = socket.remoteAddress ?? ""
  const forwarded = isPrivate(peer) ? headers["x-forwarded-for"] : undefined
  if (forwarded === undefined) return { address: network(peer), local: isPrivate(peer) }
  const hops = String(forwarded).split(",").map((hop) => hop.trim())
  const client = hops.findLast((hop) => !isPrivate(hop)) ?? hops.at(-1)!
  return { address: network(isIP(client) ? client : peer), local: false }
}

/** An IPv6 connection usually has a whole /64 network to choose addresses from, so that is what counts as one. */
function network(address: string): string {
  const plain = address.toLowerCase().replace(/^::ffff:(?=[\d.]+$)/, "")
  if (isIP(plain) !== 6) return plain.slice(0, 64)
  const [start = "", end] = plain.split("::")
  const groups = start.split(":").filter(Boolean)
  if (end !== undefined) {
    const last = end.split(":").filter(Boolean)
    while (groups.length + last.length < 8) groups.push("0")
    groups.push(...last)
  }
  return groups.slice(0, 4).map((group) => parseInt(group, 16).toString(16)).join(":")
}

/** Whether the browser used HTTPS, which ends at the proxy: the proxy says so, or it is the address in the settings. */
export function isHttps({ headers, socket }: IncomingMessage, url: string | null): boolean {
  if (url?.startsWith("https:") && headers.host === new URL(url).host) return true
  return isPrivate(socket.remoteAddress ?? "") && String(headers["x-forwarded-proto"] ?? "").split(",")[0]?.trim() === "https"
}

/** Whether a form was sent from this server's own page. Browsers always say where a form came from. */
export function isSameOrigin(request: IncomingMessage, url: string | null): boolean {
  const { origin, host } = request.headers
  if (!origin || !URL.canParse(origin)) return false
  const from = new URL(origin)
  // A proxy may pass on its own name for this server, so the address in the settings counts too.
  if (url !== null && from.origin === new URL(url).origin) return true
  // A plain HTTP page can be changed on its way, so it must not send forms to the HTTPS one.
  return from.host === host && (from.protocol === "https:" || (from.protocol === "http:" && !isHttps(request, url)))
}
