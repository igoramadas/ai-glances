/** The JSON the app reads, described in README.md. Adding a field is fine; changing or removing one needs a new version. */
export const API_VERSION = 1

export const PROVIDER_IDS = [
  "claude", "chatgpt", "antigravity", "meta", "copilot", "opencode-go", "command-code", "deepseek", "zai", "devin", "capy", "grok", "openrouter",
] as const
export type ProviderId = (typeof PROVIDER_IDS)[number]

/** One usage figure as the provider reported it. Nothing here is estimated. */
export interface Limit {
  window: "5h" | "daily" | "weekly" | "monthly" | "balance"
  /** Null when the provider gave no limit to compare with; [amount] then says what it did report. */
  usedPercent: number | null
  amount: { value: number; unit: "USD" | "credits" | (string & {}); kind: "used" | "left" } | null
  /** ISO 8601, or null when unknown or not scheduled. */
  resetsAt: string | null
  /** What the limit covers when that isn't the whole plan, like a group of models. */
  scope: string | null
  /** A separate allowance for tools, not the main plan limit. */
  toolsOnly: boolean
}

export type ErrorCode =
  | "not_configured" // no key, no command, or turned off
  | "sign_in" // signed out, or the key was rejected
  | "no_access" // signed in, but this account or key has no usage to read
  | "outdated" // the installed command is too old to report usage
  | "rate_limited"
  | "unavailable" // no answer, or an error
  | "unreadable" // an answer this version doesn't know

export interface ProviderUsage {
  id: ProviderId
  name: string
  /** When [limits] were read. They stay when a later read fails, and [error] then says why they are old. */
  readAt: string | null
  limits: Limit[]
  error: { code: ErrorCode; message: string } | null
}

export interface UsageResponse {
  version: typeof API_VERSION
  generatedAt: string
  providers: ProviderUsage[]
}

/** An expected failure. The message goes to the phone, so it never quotes what a command or API said. */
export class UsageError extends Error {
  readonly code: ErrorCode
  readonly retryAfterMs: number | null

  constructor(code: ErrorCode, message: string, retryAfterMs: number | null = null) {
    super(message)
    this.code = code
    this.retryAfterMs = retryAfterMs
  }
}
