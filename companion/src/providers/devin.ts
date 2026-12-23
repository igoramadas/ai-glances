import { isSendable, keyRejected, postJson } from "../http.ts"
import { limit, number, object, seconds, unreadable } from "../json.ts"
import { UsageError, type Limit } from "../types.ts"
import type { ApiReader } from "./index.ts"

const URL = "https://server.codeium.com/exa.seat_management_pb.SeatManagementService/GetUserStatus"
/** The request needs a client name and version. This says who really asks. */
const CLIENT = { ideName: "ai-glances", ideVersion: "1.0.0", extensionName: "ai-glances", extensionVersion: "1.0.0", locale: "en" }
const QUOTA = "BILLING_STRATEGY_QUOTA"

/**
 * Unofficial: the key is a documented personal access token, but this address is only used by Devin's own CLI and
 * desktop app and is not in its docs. The documented consumption API is for Enterprise plans only. The answer's shape
 * was observed in tokscale and ai-usagebar, December 2026. Reading it starts no session and uses no quota.
 */
export const readDevin: ApiReader = async (fetch, { key }) => {
  if (!isSendable(key)) throw keyRejected()
  const root = await postJson(fetch, URL, { metadata: { apiKey: key, ...CLIENT } })
  const status = object(object(root.userStatus)?.planStatus) ?? unreadable()
  const plan = object(status.planInfo)
  const limits: Limit[] = []
  if ((plan?.billingStrategy ?? QUOTA) === QUOTA) {
    // Max has no daily limit, although the answer still has a figure for it.
    if (plan?.hideDailyQuota !== true) limits.push(...quota("daily", status.dailyQuotaRemainingPercent, status.dailyQuotaResetAtUnix))
    limits.push(...quota("weekly", status.weeklyQuotaRemainingPercent, status.weeklyQuotaResetAtUnix))
  }
  const micros = number(status.overageBalanceMicros)
  // Paid for on top of the plan, for use past the quota. Teams plans have only this.
  if (micros !== null) limits.push(limit("balance", { amount: { value: micros / 1e6, unit: "USD", kind: "left" } }))
  if (limits.length > 0) return limits
  throw new UsageError("no_access", "Devin reports no daily or weekly quota for this plan.")
}

/** The format leaves out a figure that is zero, so a reset time without one means that nothing remains. */
function quota(window: Limit["window"], remaining: unknown, reset: unknown): Limit[] {
  const resetsAt = seconds(reset)
  if (remaining === undefined && !resetsAt) return []
  const percent = remaining === undefined ? 0 : (number(remaining) ?? unreadable())
  return [limit(window, { usedPercent: Math.max(0, 100 - percent), resetsAt })]
}
