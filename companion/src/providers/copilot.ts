import { getJson } from "../http.ts"
import { limit, number, objects, text, unreadable } from "../json.ts"
import type { ApiReader } from "./index.ts"

const BASE = "https://api.github.com"
const HEADERS = { "x-github-api-version": "2026-03-10" }

/**
 * Official: https://docs.github.com/en/rest/billing/usage, with a fine-grained token that has the "Plan" read
 * permission. GitHub reports the credits used but not the plan's allowance, so there is a percentage only with
 * [monthlyAllowance]. Seats paid by an organisation are not included.
 */
export const readCopilot: ApiReader = async (fetch, { key, monthlyAllowance }, now) => {
  const login = text((await getJson(fetch, `${BASE}/user`, key, HEADERS)).login) ?? unreadable()
  // GitHub counts in UTC months. Asking for the month explicitly keeps the figure and its reset in step.
  const [year, month] = [now.getUTCFullYear(), now.getUTCMonth()]
  const url = `${BASE}/users/${encodeURIComponent(login)}/settings/billing/ai_credit/usage?year=${year}&month=${month + 1}`
  const items = objects((await getJson(fetch, url, key, HEADERS)).usageItems) ?? unreadable()
  const used = items
    .filter((item) => text(item.unitType)?.toLowerCase() === "ai-credits")
    .reduce((sum, item) => sum + (number(item.grossQuantity) ?? unreadable()), 0)
  return [
    limit("monthly", {
      usedPercent: monthlyAllowance ? (used / monthlyAllowance) * 100 : null,
      amount: { value: used, unit: "credits", kind: "used" },
      resetsAt: new Date(Date.UTC(year, month + 1)).toISOString(),
    }),
  ]
}
