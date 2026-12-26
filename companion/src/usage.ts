import { findCommand, type Run } from "./command.ts"
import type { Config, ProviderSettings } from "./config.ts"
import type { Fetch } from "./http.ts"
import { PROVIDERS, type Provider } from "./providers/index.ts"
import { API_VERSION, PROVIDER_IDS, UsageError, type Limit, type ProviderId, type ProviderUsage, type UsageResponse } from "./types.ts"

const MINUTE = 60_000
/** A failure is tried again sooner, so that a fix shows up soon. */
const RETRY_AFTER_ERROR = MINUTE
const RETRY_AFTER_RATE_LIMIT = 15 * MINUTE
/** The phone waits 15 seconds. A slower provider is left to finish for the next request. */
const MAX_WAIT = 10_000

export type Read = (id: ProviderId) => Promise<Limit[]>

/** Reads a provider the way the config says. */
export const createRead = (config: Config, run: Run, fetch: Fetch): Read => (id) =>
  readProvider(PROVIDERS[id], config.providers[id], run, fetch)

async function readProvider(provider: Provider, settings: ProviderSettings, run: Run, fetch: Fetch): Promise<Limit[]> {
  if (!settings.enabled) throw new UsageError("not_configured", "Turned off on the server.")
  const api = { key: settings.key ?? "", monthlyAllowance: settings.monthlyAllowance }
  if (provider.command !== null) {
    if (api.key && provider.readKey) return provider.readKey(fetch, api, new Date())
    const file = await findCommand(settings.command ?? provider.command)
    if (!file) throw new UsageError("not_configured", `The "${provider.command}" command isn't installed on the server.`)
    return provider.read(run, file)
  }
  if (!api.key) throw new UsageError("not_configured", "There is no key for it on the server.")
  return provider.read(fetch, api, new Date())
}

interface Entry {
  limits: Limit[]
  readAt: number | null
  error: UsageError | null
  nextReadAt: number
  running: Promise<void> | null
}

/**
 * Keeps the last reading of every provider in memory. The server fills the cache in the background; concurrent
 * refreshes share one reading per provider.
 */
export class Usage {
  private readonly entries = new Map<ProviderId, Entry>(
    PROVIDER_IDS.map((id) => [id, { limits: [], readAt: null, error: null, nextReadAt: 0, running: null }]),
  )
  private readonly read: Read
  private readonly cacheMs: number
  private readonly now: () => number
  private readonly maxWait: number
  private started = false
  private timer: NodeJS.Timeout | undefined

  constructor(read: Read, cacheMinutes: number, now: () => number = Date.now, maxWait = MAX_WAIT) {
    this.read = read
    this.cacheMs = cacheMinutes * MINUTE
    this.now = now
    this.maxWait = maxWait
  }

  /** Warms the cache now, then reads each provider when it is due. */
  start(): void {
    if (this.started) return
    this.started = true
    this.refreshDue()
  }

  /** Stops scheduled reads; ones in flight can finish. */
  stop(): void {
    this.started = false
    clearTimeout(this.timer)
    this.timer = undefined
  }

  private refreshDue(): void {
    const now = this.now()
    for (const [id, entry] of this.entries) {
      if (!entry.running && entry.nextReadAt <= now) void this.refresh(id, entry, false)
    }
    this.schedule()
  }

  private schedule(): void {
    if (!this.started) return
    clearTimeout(this.timer)
    this.timer = undefined
    const next = Math.min(...[...this.entries.values()].filter((entry) => !entry.running).map((entry) => entry.nextReadAt))
    if (Number.isFinite(next)) {
      const delay = Math.min(Math.max(0, next - this.now()), 2_147_483_647)
      this.timer = setTimeout(() => this.refreshDue(), delay).unref()
    }
  }

  /** Reads the cache, optionally waiting for the initial figures or asking for fresh ones. */
  async get(maxWait = this.maxWait, force = false): Promise<UsageResponse> {
    const entries = [...this.entries]
    const warming = this.started && !force && maxWait === 0
    const initial = (entry: Entry) => entry.readAt === null && entry.error === null
    const running = force || (!this.started && maxWait > 0)
      ? entries.map(([id, entry]) => this.refresh(id, entry, force))
      : warming || (maxWait > 0 && entries.every(([, entry]) => entry.readAt === null))
        ? entries.flatMap(([, entry]) => entry.running && (!warming || initial(entry)) ? [entry.running] : [])
        : []
    const wait = warming ? this.maxWait : maxWait
    if (wait > 0 && running.length > 0) {
      let timer: NodeJS.Timeout | undefined
      await Promise.race([Promise.all(running), new Promise((resolve) => (timer = setTimeout(resolve, wait)))])
      clearTimeout(timer)
    }
    return {
      version: API_VERSION,
      generatedAt: new Date(this.now()).toISOString(),
      providers: [...this.entries].map(([id, entry]) => describe(id, entry)),
    }
  }

  /** The providers that are being read right now. */
  get reading(): ProviderId[] {
    return [...this.entries].filter(([, { running }]) => running !== null).map(([id]) => id)
  }

  private refresh(id: ProviderId, entry: Entry, force: boolean): Promise<void> {
    if (entry.running) return entry.running
    if ((!force || entry.error?.code === "rate_limited") && this.now() < entry.nextReadAt) return Promise.resolve()
    entry.running = this.update(id, entry).finally(() => {
      entry.running = null
      this.schedule()
    })
    return entry.running
  }

  private async update(id: ProviderId, entry: Entry): Promise<void> {
    try {
      entry.limits = await this.read(id)
      entry.readAt = this.now()
      entry.error = null
      entry.nextReadAt = this.now() + this.cacheMs
    } catch (cause) {
      const error = cause instanceof UsageError ? cause : new UsageError("unavailable", "The server couldn't read it.")
      // The name only: a message could quote an answer or a path.
      if (error !== cause) console.error(`${id}: unexpected ${cause instanceof Error ? cause.name : typeof cause}`)
      if (error.code === "not_configured") [entry.limits, entry.readAt] = [[], null]
      entry.error = error
      entry.nextReadAt = this.now() + (error.code === "rate_limited" ? (error.retryAfterMs ?? RETRY_AFTER_RATE_LIMIT) : RETRY_AFTER_ERROR)
    }
  }
}

function describe(id: ProviderId, { limits, readAt, error }: Entry): ProviderUsage {
  const failure = error ?? (readAt === null ? new UsageError("unavailable", "The server is still reading it. Try again in a moment.") : null)
  return {
    id,
    name: PROVIDERS[id].name,
    readAt: readAt === null ? null : new Date(readAt).toISOString(),
    limits,
    error: failure && { code: failure.code, message: failure.message },
  }
}
