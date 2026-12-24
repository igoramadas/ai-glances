import { createHash, createHmac, randomBytes, timingSafeEqual } from "node:crypto"

const MINUTE = 60_000
const DAY = 24 * 60 * MINUTE
export const SESSION_DAYS = 30
export const DEVICE_DAYS = 365

const TRIES_WINDOW = 15 * MINUTE
/** Wrong passwords in a window, from one address or from one browser that has signed in before. */
const MAX_TRIES = 10
/** The same for all new browsers from outside together, so that many addresses don't add up to many more tries. */
const MAX_TRIES_OUTSIDE = 200
const MAX_SESSIONS = 100

const hash = (value: string) => createHash("sha256").update(value).digest()

/** Compares hashes, which have the same length, so it takes the same time whatever was sent. */
export const sameSecret = (given: string, expected: string): boolean => timingSafeEqual(hash(given), hash(expected))

export interface Visitor {
  address: string
  /** Connected straight from this computer, the home network or a VPN, not through a proxy. */
  local: boolean
  /** The cookie of a browser that has signed in before. */
  device: string | undefined
}

export type SignIn = { session: string; device: string } | { error: "wrong" } | { error: "wait"; ms: number }

/**
 * The homepage's password, its sessions and the limit on wrong tries. Sessions are only in memory: a restart, which a new
 * password needs, ends them all.
 *
 * Strangers can use up the tries of their own address and of all new browsers from outside. They can't use up those of a
 * browser that has signed in before, or of one that connects locally, so the owner always has a way in.
 */
export class Login {
  private readonly sessions = new Map<string, number>()
  private readonly tries = new Map<string, { count: number; until: number }>()
  private readonly password: string
  private readonly deviceKey: Buffer
  private readonly now: () => number

  constructor(password: string, token: string, now: () => number = Date.now) {
    this.password = password
    this.deviceKey = createHmac("sha256", token).update("homepage device").digest()
    this.now = now
  }

  signIn(password: string, { address, local, device }: Visitor): SignIn {
    const known = device !== undefined && this.isDevice(device) ? device : null
    // An address comes from a header, so it must not be able to pass for another key.
    const own = known ? `device ${known}` : `address ${address}`
    const limits = new Map([[own, MAX_TRIES]])
    if (!known && !local) limits.set("outside", MAX_TRIES_OUTSIDE)

    const now = this.now()
    for (const [key, { until }] of this.tries) if (until <= now) this.tries.delete(key)
    for (const [key, max] of limits) {
      const entry = this.tries.get(key)
      if (entry && entry.count >= max) return { error: "wait", ms: entry.until - now }
    }
    if (!sameSecret(password, this.password)) {
      for (const key of limits.keys()) {
        const entry = this.tries.get(key)
        if (entry) entry.count++
        else this.tries.set(key, { count: 1, until: now + TRIES_WINDOW })
      }
      return { error: "wrong" }
    }
    this.tries.delete(own)

    for (const [key, until] of this.sessions) if (until <= now) this.sessions.delete(key)
    // The oldest one is first.
    for (const key of this.sessions.keys()) {
      if (this.sessions.size < MAX_SESSIONS) break
      this.sessions.delete(key)
    }
    const session = randomBytes(32).toString("base64url")
    this.sessions.set(session, now + SESSION_DAYS * DAY)
    return { session, device: known ?? this.newDevice() }
  }

  isSignedIn(session: string | undefined): boolean {
    return session !== undefined && (this.sessions.get(session) ?? 0) > this.now()
  }

  signOut(session: string | undefined): void {
    if (session !== undefined) this.sessions.delete(session)
  }

  private newDevice(): string {
    const id = randomBytes(16).toString("base64url")
    return `${id}.${this.sign(id)}`
  }

  private isDevice(device: string): boolean {
    const [id = "", signature = ""] = device.split(".")
    return sameSecret(signature, this.sign(id)) && device === `${id}.${signature}`
  }

  private sign(id: string): string {
    return createHmac("sha256", this.deviceKey).update(id).digest("base64url")
  }
}
