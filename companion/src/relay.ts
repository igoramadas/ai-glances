import { createCipheriv, createHash, hkdfSync, randomBytes } from "node:crypto"
import type { Fetch } from "./http.ts"
import type { Usage } from "./usage.ts"

export const RELAY_URL = "https://relay.aiglances.ramadas.net"
export const RELAY_CODE = /^relay_[A-Za-z0-9_-]{43}$/

export interface RelaySettings {
  /** The secret shared with the app. It never leaves this computer and the phone. */
  code: string
  url: string
}

export const newRelayCode = () => `relay_${randomBytes(32).toString("base64url")}`

/** The token the relay sees and the key it doesn't, both derived from [code]. The app derives the same. */
export function relayKeys(code: string): { token: string; key: Buffer } {
  const secret = Buffer.from(code.slice("relay_".length), "base64url")
  const derive = (use: string) => Buffer.from(hkdfSync("sha256", secret, "", `ai-glances relay ${use}`, 32))
  return { token: derive("token").toString("base64url"), key: derive("key") }
}

/** AES-256-GCM, as base64url of the nonce, the ciphertext and the tag. */
export function seal(key: Buffer, text: string): string {
  const nonce = randomBytes(12)
  const cipher = createCipheriv("aes-256-gcm", key, nonce).setAAD(Buffer.from("ai-glances-relay-v1"))
  return Buffer.concat([nonce, cipher.update(text, "utf8"), cipher.final(), cipher.getAuthTag()]).toString("base64url")
}

const MINUTE = 60_000
/** How often the figures are looked at. Looking costs nothing; only an upload does. */
const TICK = MINUTE
/** Unchanged figures are uploaded this often, so the app can tell that this computer is still there. */
export const HEARTBEAT = 15 * MINUTE

const request = (fetch: Fetch, { url }: RelaySettings, token: string, method: string, body?: string) =>
  fetch(`${url}/v1/usage`, {
    method,
    headers: { authorization: `Bearer ${token}`, "user-agent": "AIGlances-companion", ...(body && { "content-type": "text/plain" }) },
    ...(body && { body }),
    redirect: "manual",
    signal: AbortSignal.timeout(15_000),
  })

/** Removes what the relay keeps. False when it couldn't be reached, and then it expires by itself. */
export async function forget(relay: RelaySettings, fetch: Fetch): Promise<boolean> {
  try {
    return (await request(fetch, relay, relayKeys(relay.code).token, "DELETE")).ok
  } catch {
    return false
  }
}

/** Uploads the cached figures, encrypted, when they changed or the last upload is getting old. */
export class RelayPusher {
  private readonly relay: RelaySettings
  private readonly usage: Usage
  private readonly fetch: Fetch
  private readonly now: () => number
  private readonly token: string
  private readonly key: Buffer
  private sent = { hash: "", at: 0 }
  private pauseUntil = 0
  private failing = false
  private stopped = true
  private timer: NodeJS.Timeout | undefined

  constructor(relay: RelaySettings, usage: Usage, fetch: Fetch, now: () => number = Date.now) {
    this.relay = relay
    this.usage = usage
    this.fetch = fetch
    this.now = now
    ;({ token: this.token, key: this.key } = relayKeys(relay.code))
  }

  start(): void {
    this.stopped = false
    const tick = async () => {
      await this.push()
      if (!this.stopped) this.timer = setTimeout(tick, TICK).unref()
    }
    void tick()
  }

  stop(): void {
    this.stopped = true
    clearTimeout(this.timer)
  }

  async push(): Promise<void> {
    if (this.now() < this.pauseUntil) return
    const figures = await this.usage.get(0)
    // The times of reading change with every read, also when nothing else does.
    const hash = createHash("sha256").update(JSON.stringify(figures.providers.map(({ readAt: _, ...rest }) => rest))).digest("base64")
    if (hash === this.sent.hash && this.now() - this.sent.at < HEARTBEAT) return
    let problem: string | null = null
    try {
      const response = await request(this.fetch, this.relay, this.token, "PUT", seal(this.key, JSON.stringify(figures)))
      if (response.ok) this.sent = { hash, at: this.now() }
      else {
        problem = `it answered ${response.status}`
        const seconds = Number(response.headers.get("retry-after"))
        if (seconds > 0) this.pauseUntil = this.now() + seconds * 1000
      }
    } catch {
      problem = "it didn't answer"
    }
    // Said once, not every minute.
    if (problem && !this.failing) console.warn(`Can't upload to the relay: ${problem}. Trying again.`)
    if (!problem && this.failing) console.log("Uploading to the relay works again.")
    this.failing = problem !== null
  }
}
