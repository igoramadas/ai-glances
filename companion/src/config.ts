import { randomBytes, randomInt } from "node:crypto"
import { chmod, mkdir, readFile, realpath, rename, rm, stat, writeFile } from "node:fs/promises"
import { homedir } from "node:os"
import { isAbsolute, join } from "node:path"
import { isObject, type Json } from "./json.ts"
import { isLoopback, isPrivate } from "./network.ts"
import { PROVIDERS } from "./providers/index.ts"
import { RELAY_CODE, RELAY_URL, type RelaySettings } from "./relay.ts"
import { PROVIDER_IDS, type ProviderId } from "./types.ts"

export interface ProviderSettings {
  enabled: boolean
  key: string | null
  /** Absolute path of the command, when it isn't where the server looks. */
  command: string | null
  monthlyAllowance: number | null
}

export interface Config {
  host: string
  port: number
  /** The address the phone uses, when it isn't http://host:port. */
  url: string | null
  token: string
  /** For the homepage, which is off without one. */
  password: string | null
  cacheMinutes: number
  providers: Record<ProviderId, ProviderSettings>
  /** Where encrypted figures are uploaded for the app, or null to upload nothing. */
  relay: RelaySettings | null
}

/** Shown without a stack trace. */
export class ConfigError extends Error {}

type Env = Record<string, string | undefined>

export const configFolder = (env: Env = process.env): string =>
  env.AIGLANCES_CONFIG_DIR || join(env.XDG_CONFIG_HOME || join(homedir(), ".config"), "ai-glances")

/** Reads config.json in [folder]. The first time, writes one with a new token and password. */
export async function loadConfig(folder: string, env: Env = process.env): Promise<Config> {
  const file = join(folder, "config.json")
  let content: string
  try {
    content = await readFile(file, "utf8")
    // It holds the token and keys, so other users of this computer must not read it.
    if (((await stat(file)).mode & 0o077) !== 0) await chmod(file, 0o600)
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code !== "ENOENT") throw new ConfigError(`Can't read ${file}`)
    const providers = Object.fromEntries(PROVIDER_IDS.filter((id) => !PROVIDERS[id].command).map((id) => [id, { key: "" }]))
    content = JSON.stringify({ host: "127.0.0.1", port: 8377, token: newToken(), password: newPassword(), providers }, null, 2) + "\n"
    await mkdir(folder, { recursive: true, mode: 0o700 })
    await writeFile(file, content, { mode: 0o600, flag: "wx" })
  }
  let config: Config
  let root: Json
  try {
    root = JSON.parse(content) as Json
    config = parseConfig(root, env)
  } catch (error) {
    // A parser's own message can quote the file, and with it a key.
    throw new ConfigError(`${file}: ${error instanceof ConfigError ? error.message : "this is not valid JSON"}`)
  }
  if (config.password === null) {
    // From before there was a homepage, or emptied to get a new password.
    const password = newPassword()
    if (await replaceFile(file, JSON.stringify({ ...root, password }, null, 2) + "\n")) config.password = password
  }
  return config
}

/** Writes a copy first, so that the keys in the file can't get lost halfway. False when the file can't be changed. */
async function replaceFile(file: string, content: string): Promise<boolean> {
  const target = await realpath(file)
  const copy = `${target}.${process.pid}.tmp`
  try {
    await writeFile(copy, content, { mode: 0o600 })
    await rename(copy, target)
    return true
  } catch {
    await rm(copy, { force: true }).catch(() => {})
    return false
  }
}

export const newToken = () => randomBytes(32).toString("base64url")

/** Four groups of five letters and digits that are hard to mix up, for typing it on a phone. About 99 bits. */
export const newPassword = () =>
  Array.from({ length: 4 }, () => Array.from({ length: 5 }, () => "abcdefghjkmnpqrstuvwxyz23456789"[randomInt(31)]).join("")).join("-")

/** Environment variables win over the file. */
export function parseConfig(root: unknown, env: Env = {}): Config {
  if (!isObject(root)) throw new ConfigError("expected an object")
  onlyKnown(root, ["host", "port", "url", "token", "password", "cacheMinutes", "providers", "relay"], "")
  const token = env.AIGLANCES_TOKEN || root.token
  if (typeof token !== "string" || !/^[A-Za-z0-9_-]{32,}$/.test(token)) {
    throw new ConfigError('"token" needs at least 32 random letters, digits, "-" or "_"')
  }
  const password = env.AIGLANCES_PASSWORD || (root.password ?? "")
  if (typeof password !== "string" || (password !== "" && (password.length < 12 || password.length > 200))) {
    throw new ConfigError('"password" needs 12 to 200 characters. Leave it empty to get a new random one')
  }
  if (password === token) throw new ConfigError('"password" and "token" must be different')
  const host = env.AIGLANCES_HOST || (root.host ?? "127.0.0.1")
  if (typeof host !== "string" || host === "") throw new ConfigError('"host" must be an address')
  const providers = root.providers ?? {}
  if (!isObject(providers)) throw new ConfigError('"providers" must be an object')
  onlyKnown(providers, PROVIDER_IDS, "providers.")
  return {
    host,
    port: wholeNumber(env.AIGLANCES_PORT || (root.port ?? 8377), "port", 1, 65_535),
    url: parseUrl(env.AIGLANCES_URL || root.url),
    token,
    password: password || null,
    cacheMinutes: wholeNumber(root.cacheMinutes ?? 5, "cacheMinutes", 1, 1440),
    providers: Object.fromEntries(PROVIDER_IDS.map((id) => [id, parseProvider(id, providers[id], env)])) as Config["providers"],
    relay: parseRelay(root.relay),
  }
}

/** `{ "key": "…" }` or `{ "command": "/path" }`, or both for one that can be read either way. False turns a provider off. */
function parseProvider(id: ProviderId, value: unknown, env: Env): ProviderSettings {
  const settings = typeof value === "boolean" ? {} : (value ?? {})
  if (!isObject(settings)) throw new ConfigError(`"providers.${id}" must be an object, true or false`)
  const provider = PROVIDERS[id]
  const takesKey = provider.command === null || provider.readKey !== undefined
  const known = [
    ...(provider.command !== null ? ["command"] : []), ...(takesKey ? ["key"] : []), ...(id === "copilot" ? ["monthlyAllowance"] : []),
  ]
  onlyKnown(settings, known, `providers.${id}.`)
  if (settings.command != null && (typeof settings.command !== "string" || !isAbsolute(settings.command))) {
    throw new ConfigError(`"providers.${id}.command" must be an absolute path`)
  }
  const key = (takesKey && env[`AIGLANCES_KEY_${id.toUpperCase().replaceAll("-", "_")}`]) || settings.key
  if (key != null && typeof key !== "string") throw new ConfigError(`"providers.${id}.key" must be a text`)
  return {
    enabled: value !== false,
    key: key?.trim() || null,
    command: settings.command ?? null,
    monthlyAllowance:
      settings.monthlyAllowance == null ? null : wholeNumber(settings.monthlyAllowance, `providers.${id}.monthlyAllowance`, 1, 1e9),
  }
}

function parseRelay(value: unknown): RelaySettings | null {
  if (value == null || value === false) return null
  if (!isObject(value)) throw new ConfigError('"relay" must be an object. "npm run relay" writes it')
  onlyKnown(value, ["code", "url"], "relay.")
  if (typeof value.code !== "string" || !RELAY_CODE.test(value.code)) {
    throw new ConfigError('"relay.code" is not a relay code. Remove "relay" and run "npm run relay"')
  }
  const url = parseUrl(value.url) ?? RELAY_URL
  const host = new URL(url).hostname.replace(/^\[|\]$/g, "")
  if (url.startsWith("http:") && !isLoopback(host) && !isPrivate(host)) throw new ConfigError('"relay.url" must start with https://')
  return { code: value.code, url }
}

/** The "relay" setting as it is in the file now. Never writes the file, and throws when it can't be read. */
export async function readRelay(folder: string): Promise<RelaySettings | null> {
  const root: unknown = JSON.parse(await readFile(join(folder, "config.json"), "utf8"))
  if (!isObject(root)) throw new ConfigError("expected an object")
  return parseRelay(root.relay)
}

/** Writes or removes the "relay" setting and keeps the others. */
export async function saveRelay(folder: string, relay: { code: string; url?: string } | null): Promise<void> {
  const file = join(folder, "config.json")
  const root = JSON.parse(await readFile(file, "utf8")) as Json
  if (relay) root.relay = relay
  else delete root.relay
  if (!(await replaceFile(file, JSON.stringify(root, null, 2) + "\n"))) throw new ConfigError(`Can't write ${file}`)
}

/** A typing mistake must not silently turn a setting off. */
function onlyKnown(value: Json, names: readonly string[], prefix: string): void {
  const unknown = Object.keys(value).find((name) => !names.includes(name))
  if (unknown !== undefined) throw new ConfigError(`unknown setting "${prefix}${unknown}"`)
}

function wholeNumber(value: unknown, name: string, min: number, max: number): number {
  const result = typeof value === "string" ? Number(value) : value
  if (typeof result !== "number" || !Number.isInteger(result) || result < min || result > max) {
    throw new ConfigError(`"${name}" must be a whole number from ${min} to ${max}`)
  }
  return result
}

function parseUrl(value: unknown): string | null {
  if (value == null || value === "") return null
  const url = typeof value === "string" && URL.canParse(value) ? new URL(value) : null
  if (!url || !/^https?:$/.test(url.protocol) || url.username || url.search || url.hash) {
    throw new ConfigError('"url" must be the http:// or https:// address the phone uses')
  }
  return url.href.replace(/\/$/, "")
}
