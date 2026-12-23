import { getJson, keyRejected, rateLimited } from "../http.ts"
import { limit, number, object, objects, time, unreadable, type Json } from "../json.ts"
import { UsageError, type Limit } from "../types.ts"
import type { ApiReader } from "./index.ts"

const ORDER: Limit["window"][] = ["5h", "daily", "weekly", "monthly"]
/** "unit" and "number" of the limits this version knows. */
const WINDOWS: Record<string, Limit["window"]> = { "3x5": "5h", "1x1": "daily", "6x1": "weekly", "5x1": "monthly" }

/**
 * Unofficial: the endpoint isn't in z.ai's API docs, but z.ai's own glm-plan-usage plugin for Claude Code calls it with
 * the same key (github.com/zai-org/zai-coding-plugins). It reads the quota without using any of it.
 */
export const readZai: ApiReader = async (fetch, { key }) => {
  const root = await getJson(fetch, "https://api.z.ai/api/monitor/usage/quota/limit", key)
  if (root.success !== true) throw failure(number(root.code))
  const rows = objects(object(root.data)?.limits) ?? unreadable()
  if (rows.length === 0) throw noPlan()
  const limits = rows.flatMap(toLimit).sort((a, b) => ORDER.indexOf(a.window) - ORDER.indexOf(b.window))
  return limits.length > 0 ? limits : unreadable()
}

const noPlan = () => new UsageError("no_access", "This Z.ai key has no coding plan.")

/** Failures come inside an HTTP 200. Codes: https://docs.z.ai/api-reference/api-code */
function failure(code: number | null): UsageError {
  if (code === 401 || (code !== null && code >= 1000 && code <= 1005)) return keyRejected()
  if (code === 1302 || code === 1305) return rateLimited()
  if (code === 403 || code === 1220 || code === 1309) return noPlan()
  return new UsageError("unavailable", "The provider answered with an error.")
}

/** Limits of a kind or length this version doesn't know are left out rather than mislabelled. */
function toLimit(row: Json): Limit[] {
  const window = WINDOWS[`${number(row.unit)}x${number(row.number)}`]
  const toolsOnly = row.type === "TIME_LIMIT"
  if (!window || !(toolsOnly || row.type === "TOKENS_LIMIT" || row.type === "CREDIT_LIMIT")) return []
  return [limit(window, { usedPercent: number(row.percentage) ?? unreadable(), resetsAt: time(row.nextResetTime), toolsOnly })]
}
