import { getJson } from "../http.ts"
import { limit, number, object, objects, time, unreadable, type Json } from "../json.ts"
import type { Limit } from "../types.ts"
import type { ApiReader } from "./index.ts"

const windows = ["daily", "weekly", "monthly"] as const
const period = (value: unknown) => windows.find((window) => window === value)
const usd = (value: number, kind: "used" | "left" = "used"): NonNullable<Limit["amount"]> => ({ value, unit: "USD", kind })

/** Turns a recurring budget into a usage meter and retains its remaining dollars for tie-breaking. */
function budget(raw: Json) {
  const window = period(raw.reset_interval)
  const cap = number(raw.limit_usd)
  const spend = number(raw.spend_usd) ?? (cap === 0 ? 0 : null)
  if (!window || cap === null || cap < 0 || spend === null) return null
  const percent = cap === 0 ? 100 : spend / cap * 100
  if (!Number.isFinite(percent)) return null
  return { window, percent, remaining: number(raw.remaining_usd) ?? cap - spend, spend, resetsAt: time(raw.resets_at) }
}

/** Reads the reported balance for a budget that never resets. */
function lifetimeRemaining(raw: Json): number | null {
  const cap = number(raw.limit_usd)
  if (raw.reset_interval !== null || cap === null || cap < 0) return null
  return cap === 0 ? 0 : number(raw.remaining_usd)
}

/** Spend against a $0 key limit. The documented limit_remaining stops at 0, so it comes from the reset window's usage. */
function zeroCapSpend(data: Json): number {
  const remaining = number(data.limit_remaining) ?? 0
  if (remaining < 0) return -remaining
  const byok = data.include_byok_in_limit === true ? number(data[`byok_usage_${data.limit_reset}`]) : null
  return (number(data[`usage_${data.limit_reset}`]) ?? 0) + (byok ?? 0)
}

/** Official: https://openrouter.ai/docs/api/api-reference/api-keys/get-current-key. */
export const readOpenRouter: ApiReader = async (fetch, { key }) => {
  const data = object((await getJson(fetch, "https://openrouter.ai/api/v1/key", key)).data) ?? unreadable()
  const rawBudgets = objects(data.budgets) ?? []
  const budgets = rawBudgets.map(budget).filter((entry) => entry !== null)
  const effective = object(data.effective_budget)
  const fallback = budgets.length === 0 && effective ? budget(effective) : null
  const meters = windows.flatMap((window) => {
    const tightest = (fallback ? [fallback] : budgets).filter((entry) => entry.window === window)
      .sort((a, b) => b.percent - a.percent || a.remaining - b.remaining)[0]
    return tightest ? [limit(window, {
      usedPercent: tightest.percent, amount: usd(tightest.spend), resetsAt: tightest.resetsAt,
    })] : []
  })
  if (meters.length) return meters

  const lifetime = (effective ? [...rawBudgets, effective] : rawBudgets).map(lifetimeRemaining)
    .filter((remaining) => remaining !== null).sort((a, b) => a - b)[0]
  if (lifetime !== undefined) return [limit("balance", { amount: usd(lifetime, "left") })]

  const cap = number(data.limit)
  const remaining = cap === 0 ? 0 : number(data.limit_remaining)
  if (cap !== null && cap >= 0 && remaining !== null) {
    if (data.limit_reset === null) return [limit("balance", { amount: usd(remaining, "left") })]
    const window = period(data.limit_reset)
    const spend = cap === 0 ? zeroCapSpend(data) : cap - remaining
    const percent = cap === 0 ? 100 : spend / cap * 100
    if (window && Number.isFinite(percent)) return [limit(window, { usedPercent: percent, amount: usd(spend) })]
  }
  const monthly = number(data.usage_monthly)
  return monthly === null ? unreadable() : [limit("monthly", { amount: usd(monthly) })]
}
