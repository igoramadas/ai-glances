import { getJson } from "../http.ts"
import { limit, number, objects, text, time, unreadable, type Json } from "../json.ts"
import { UsageError, type Limit } from "../types.ts"
import type { ApiReader } from "./index.ts"

/** The included allowances this version knows, by "feature". */
const INCLUDED: Record<string, string> = { machine_minutes: "Machine time", review_credits: "Reviews" }

/**
 * Official: https://docs.capy.ai/api-reference/usage/get-usage-balance, with an API key that can reach the whole
 * organization. Credits are one balance in dollars, from the plan and from purchases. The answer doesn't tell the two
 * apart, so the percentage is of both.
 */
export const readCapy: ApiReader = async (fetch, { key }) => {
  const root = await getJson(fetch, "https://api.capy.ai/api/v1/usage/balance", key)
  const included = objects(root.included) ?? unreadable()
  if (root.unlimited !== true && root.remainingDollars === undefined) unreadable()
  const limits = [...credits(root), ...included.flatMap(toLimit)]
  const left = number(root.remainingDollars)
  if (left !== null) limits.push(limit("balance", { amount: { value: left, unit: text(root.currency) ?? "USD", kind: "left" } }))
  if (limits.length > 0) return limits
  throw new UsageError("no_access", "This Capy organization has no limits or credits to show.")
}

/** Credits that never reset are only a balance, so there is no window for them. */
function credits(root: Json): Limit[] {
  const [granted, used, resetsAt] = [number(root.grantedDollars), number(root.usedDollars), time(root.resetsAt)]
  if (granted === null || granted <= 0 || used === null || !resetsAt) return []
  return [limit("monthly", { usedPercent: (used / granted) * 100, resetsAt, scope: "Credits" })]
}

/** Capy says new kinds can appear. They are left out rather than mislabelled. */
function toLimit(row: Json): Limit[] {
  const scope = INCLUDED[text(row.feature) ?? ""]
  if (!scope) return []
  const granted = number(row.granted) ?? unreadable()
  if (granted <= 0) return []
  return [limit("monthly", { usedPercent: ((number(row.used) ?? unreadable()) / granted) * 100, resetsAt: time(row.resetsAt), scope })]
}
