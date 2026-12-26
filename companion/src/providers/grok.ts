import { outdated, requireSubcommand, signedOut } from "../command.ts"
import { limit, number, object, parseObject, text, time, unreadable, type Json } from "../json.ts"
import { UsageError, type Limit } from "../types.ts"
import type { CommandReader } from "./index.ts"

const WINDOWS: Record<string, Limit["window"]> = { daily: "daily", weekly: "weekly", monthly: "monthly" }

/**
 * `grok usage --json`, from the Grok Build CLI. The guide that comes with it describes the
 * command (~/.grok/docs/user-guide/17-sessions.md), but not the JSON, which was observed in version 2.0.21. It starts
 * the background service for a moment, without a session or a model turn.
 */
export const readGrok: CommandReader = async (run, file) => {
  await requireSubcommand(run, file, "usage", "Grok Build")
  const { code, stdout, stderr } = await run(file, ["usage", "--json"])
  if (code === 0) return parseGrok(stdout)
  if (/not (signed|logged) in/i.test(stderr)) throw signedOut("Grok Build")
  // Versions from before the shared plans only know the usage of a session, or not "--json".
  if (code === 2 || /can.t (show|report)/i.test(stderr)) throw outdated("Grok Build")
  throw failed()
}

const failed = () => new UsageError("unavailable", "Grok Build couldn't load the plan's usage.")

/** The plan has one limit for everything in it. What is paid for on top has its own, which the user sets. */
export function parseGrok(stdout: string): Limit[] {
  // A sentence instead of figures, as its guide says.
  if (/managed by your team/i.test(stdout)) throw new UsageError("no_access", "Your team manages this Grok Build plan's limits, so there are none to show.")
  const root = parseObject(stdout)
  if (root.status !== "ok") throw failed()
  if (root.usedPercent === undefined) unreadable()
  const usedPercent = number(root.usedPercent)
  // Free plans come without a period. They are left out rather than mislabelled.
  const window = WINDOWS[text(root.period) ?? ""]
  const limits = [
    ...(window && usedPercent !== null ? [limit(window, { usedPercent, resetsAt: time(root.resetsAt) })] : []),
    ...payAsYouGo(object(root.payAsYouGo)),
  ]
  if (limits.length > 0) return limits
  if (root.partialFailure) throw failed()
  throw new UsageError("no_access", "Grok Build reports no weekly or monthly limit for this plan.")
}

/** Models and use that the plan doesn't include, up to a monthly limit. Grok Build doesn't say when that month ends. */
function payAsYouGo(spend: Json | null): Limit[] {
  const [used, cap] = [number(spend?.usedCents), number(spend?.limitCents)]
  if (used === null || (!cap && !used)) return []
  return [limit("monthly", {
    usedPercent: cap ? (used / cap) * 100 : null,
    amount: { value: used / 100, unit: "USD", kind: "used" },
    scope: "Pay as you go",
  })]
}
