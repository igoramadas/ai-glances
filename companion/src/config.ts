import { randomBytes } from "node:crypto"
import { chmod, mkdir, readFile, stat, writeFile } from "node:fs/promises"
import { homedir } from "node:os"
import { isAbsolute, join } from "node:path"
import { isObject, type Json } from "./json.ts"
import { PROVIDERS } from "./providers/index.ts"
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
  cacheMinutes: number
  providers: Record<ProviderId, ProviderSettings>
}

/** Shown without a stack trace. */
export class ConfigError extends Error {}

type Env = Record<string, string | undefined>

export const configFolder = (env: Env = process.env): string =>
  env.AIGLANCES_CONFIG_DIR || join(env.XDG_CONFIG_HOME || join(homedir(), ".config"), "ai-glances")

/** Reads config.json in [folder]. The first time, writes one with a new token. */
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
    content = JSON.stringify({ host: "127.0.0.1", port: 8377, token: newToken(), providers }, null, 2) + "\n"
    await mkdir(folder, { recursive: true, mode: 0o700 })
    await writeFile(file, content, { mode: 0o600, flag: "wx" })
  }
  try {
    return parseConfig(JSON.parse(content), env)
  } catch (error) {
    // A parser's own message can quote the file, and with it a key.
    throw new ConfigError(`${file}: ${error instanceof ConfigError ? error.message : "this is not valid JSON"}`)
  }
}

export const newToken = () => randomBytes(32).toString("base64url")

/** Environment variables win over the file. */
export function parseConfig(root: unknown, env: Env = {}): Config {
  if (!isObject(root)) throw new ConfigError("expected an object")
  onlyKnown(root, ["host", "port", "url", "token", "cacheMinutes", "providers"], "")
  const token = env.AIGLANCES_TOKEN || root.token
  if (typeof token !== "string" || !/^[A-Za-z0-9_-]{32,}$/.test(token)) {
    throw new ConfigError('"token" needs at least 32 random letters, digits, "-" or "_"')
  }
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
    cacheMinutes: wholeNumber(root.cacheMinutes ?? 5, "cacheMinutes", 1, 1440),
    providers: Object.fromEntries(PROVIDER_IDS.map((id) => [id, parseProvider(id, providers[id], env)])) as Config["providers"],
  }
}

/** `{ "key": "…" }` or `{ "command": "/path" }`. False turns a provider off. */
function parseProvider(id: ProviderId, value: unknown, env: Env): ProviderSettings {
  const settings = typeof value === "boolean" ? {} : (value ?? {})
  if (!isObject(settings)) throw new ConfigError(`"providers.${id}" must be an object, true or false`)
  const { command } = PROVIDERS[id]
  const known = command ? ["command"] : id === "copilot" ? ["key", "monthlyAllowance"] : ["key"]
  onlyKnown(settings, known, `providers.${id}.`)
  if (settings.command != null && (typeof settings.command !== "string" || !isAbsolute(settings.command))) {
    throw new ConfigError(`"providers.${id}.command" must be an absolute path`)
  }
  const key = (!command && env[`AIGLANCES_KEY_${id.toUpperCase().replaceAll("-", "_")}`]) || settings.key
  if (key != null && typeof key !== "string") throw new ConfigError(`"providers.${id}.key" must be a text`)
  return {
    enabled: value !== false,
    key: key?.trim() || null,
    command: settings.command ?? null,
    monthlyAllowance:
      settings.monthlyAllowance == null ? null : wholeNumber(settings.monthlyAllowance, `providers.${id}.monthlyAllowance`, 1, 1e9),
  }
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
