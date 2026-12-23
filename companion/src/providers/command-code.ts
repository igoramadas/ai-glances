import { getJson, type Fetch } from "../http.ts"
import { limit, number, object, text, time, unreadable, type Json } from "../json.ts"
import { UsageError, type Limit } from "../types.ts"
import type { ApiReader } from "./index.ts"

const BASE = "https://api.commandcode.ai/alpha"

/**
 * Unofficial: the key is the documented API key, but these billing routes are only used by Command Code's own CLI and
 * are not in its docs. Observed in CodexBar and ai-usagebar, December 2026.
 */
export const readCommandCode: ApiReader = async (fetch, { key }) => {
  // Team members' figures are scoped to an organisation; a personal account has none.
  const org = text(object((await getJson(fetch, `${BASE}/whoami`, key)).org)?.id)
  const query = org ? `?orgId=${encodeURIComponent(org)}` : ""

  const root = await getJson(fetch, `${BASE}/billing/credits${query}`, key)
  const credits = object(root.credits)
  const windows = object(root.windowLimits) ?? object(credits?.windowLimits)
  const limits: Limit[] = []
  for (const [name, window] of [["fiveHour", "5h"], ["weekly", "weekly"]] as const) {
    const spend = object(windows?.[name])
    if (spend) limits.push(spendLimit(window, spend))
  }
  const left = number(credits?.monthlyCredits)
  if (left !== null) {
    const granted = number(credits?.monthlyCreditsGranted)
    const resetsAt = await periodEnd(fetch, key, query)
    limits.push(
      granted !== null && granted > 0
        ? limit("monthly", { usedPercent: Math.max(0, ((granted - left) / granted) * 100), resetsAt })
        // Without the size of the grant there is no honest percentage, only what is left.
        : limit("monthly", { amount: { value: left, unit: "USD", kind: "left" }, resetsAt }),
    )
  }
  return limits.length > 0 ? limits : unreadable()
}

/** The limits are in dollars: used out of a cap. */
function spendLimit(window: Limit["window"], spend: Json): Limit {
  const used = number(spend.used) ?? unreadable()
  const cap = number(spend.cap) ?? unreadable()
  if (cap <= 0) unreadable()
  return limit(window, { usedPercent: (used / cap) * 100, resetsAt: time(spend.resetAt) })
}

/** Only adds the reset time, so a failure here doesn't spoil the reading. */
async function periodEnd(fetch: Fetch, key: string, query: string): Promise<string | null> {
  try {
    return time(object((await getJson(fetch, `${BASE}/billing/subscriptions${query}`, key)).data)?.currentPeriodEnd)
  } catch (error) {
    if (error instanceof UsageError && error.code !== "sign_in") return null
    throw error
  }
}
