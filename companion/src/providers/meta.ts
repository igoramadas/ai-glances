import { requireSubcommand, signedOut } from "../command.ts"
import { limit, number, object, parseObject, time, unreadable } from "../json.ts"
import { UsageError, type Limit } from "../types.ts"
import type { CommandReader } from "./index.ts"

/**
 * `muse usage` works without a model turn: https://dev.meta.ai/docs/muse-code/subscriptions. Its `--json` isn't in the
 * docs; the shape comes from CodexBar's tests, December 2026.
 */
export const readMeta: CommandReader = async (run, file) => {
  await requireSubcommand(run, file, "usage", "Muse Code")
  const { code, stdout, stderr } = await run(file, ["usage", "--json"])
  if (code === 0) return parseMeta(stdout)
  if (/not logged in/i.test(stderr)) throw signedOut("Muse Code")
  throw new UsageError("unavailable", "Muse Code couldn't load the plan's usage.")
}

export function parseMeta(stdout: string): Limit[] {
  const root = parseObject(stdout)
  if (root.schemaVersion !== 1) unreadable()
  const allowance = object(root.allowance)
  if (!allowance) {
    if (root.reason === "not_logged_in") throw signedOut("Muse Code")
    throw new UsageError("no_access", "Muse Code reports no plan usage for the account on the server.")
  }
  const limits = ([["5h", allowance.window], ["weekly", allowance.weekly]] as const).flatMap(([window, value]) => {
    const period = object(value)
    if (!period) return []
    return limit(window, { usedPercent: number(period.usedPercent) ?? unreadable(), resetsAt: time(period.resetsAtMs) })
  })
  return limits.length > 0 ? limits : unreadable()
}
