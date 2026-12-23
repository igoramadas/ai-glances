import { UsageError, type Limit } from "./types.ts"

export type Json = Record<string, unknown>

export const isObject = (value: unknown): value is Json =>
  typeof value === "object" && value !== null && !Array.isArray(value)

export const object = (value: unknown): Json | null => (isObject(value) ? value : null)
export const objects = (value: unknown): Json[] | null => (Array.isArray(value) ? value.filter(isObject) : null)
export const text = (value: unknown): string | null => (typeof value === "string" ? value : null)

/** A finite number, also when it was sent as a string. */
export function number(value: unknown): number | null {
  if (typeof value !== "number" && (typeof value !== "string" || value.trim() === "")) return null
  const result = Number(value)
  return Number.isFinite(result) ? result : null
}

/** ISO 8601 text or epoch milliseconds, as ISO 8601. Zero means "no reset scheduled". */
export function time(value: unknown): string | null {
  const millis = number(value) ?? (typeof value === "string" ? Date.parse(value) : 0)
  // The upper bound is where Date stops.
  return millis > 0 && millis <= 8.64e15 ? new Date(millis).toISOString() : null
}

export const seconds = (value: unknown): string | null => time((number(value) ?? 0) * 1000)

export function parseObject(body: string): Json {
  try {
    const value: unknown = JSON.parse(body)
    if (isObject(value)) return value
  } catch {
    // Same answer as for JSON of another kind.
  }
  return unreadable()
}

export function unreadable(): never {
  throw new UsageError("unreadable", "The answer changed, and this version of the server can't read it.")
}

export const limit = (window: Limit["window"], values: Partial<Limit>): Limit => ({
  window, usedPercent: null, amount: null, resetsAt: null, scope: null, toolsOnly: false, ...values,
})
