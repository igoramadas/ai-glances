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
  const name = host.replace(/^\[|\]$/g, "")
  return name === "localhost" || name === "::1" || name.startsWith("127.")
}

/** This computer's private addresses that others can reach. */
export const localAddresses = (): string[] =>
  Object.values(networkInterfaces()).flat()
    .filter((address) => address && !address.internal && address.family === "IPv4" && isPrivate(address.address))
    .map((address) => address!.address)

export const httpUrl = (host: string, port: number): string => `http://${isIP(host) === 6 ? `[${host}]` : host}:${port}`
