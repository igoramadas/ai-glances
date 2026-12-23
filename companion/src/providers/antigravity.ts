import { requireSubcommand, signedOut } from "../command.ts"
import { limit, number, object, objects, parseObject, text, time, unreadable } from "../json.ts"
import { UsageError, type Limit } from "../types.ts"
import type { CommandReader } from "./index.ts"

/** `agy usage --json`: https://antigravity.google/docs/cli/commands/usage/. The docs don't describe the JSON itself. */
export const readAntigravity: CommandReader = async (run, file) => {
  await requireSubcommand(run, file, "usage", "Antigravity")
  const { code, stdout, stderr } = await run(file, ["usage", "--json"])
  if (code === 0) return parseAntigravity(stdout)
  // The documented way to tell: it exits with 0 when signed in.
  if ((await run(file, ["login", "--status"])).code !== 0) throw signedOut("Antigravity")
  if (/no quota/i.test(stderr)) throw noQuota()
  throw new UsageError("unavailable", "Antigravity couldn't load the quota.")
}

const noQuota = () => new UsageError("no_access", "Antigravity reports no quota for the account on the server.")

/** Each group of models has its own limits, so all of them are passed on with the group's name. */
export function parseAntigravity(stdout: string): Limit[] {
  const groups = objects(object(object(parseObject(stdout).command)?.data)?.groups) ?? unreadable()
  const buckets = groups.flatMap((group) =>
    (objects(group.buckets) ?? [])
      .map((bucket) => ({ bucket, scope: text(group.name)?.replace(/ models$/i, "") ?? null }))
      // The shorter limit first, like the other providers.
      .sort((a, b) => Number(b.bucket.window === "5h") - Number(a.bucket.window === "5h")),
  )
  if (buckets.length === 0) throw noQuota()
  const limits = buckets.flatMap(({ bucket, scope }) => {
    const window = bucket.window === "5h" ? "5h" : bucket.window === "weekly" ? "weekly" : null
    const left = number(bucket.remaining_fraction)
    // The CLI leaves the figure out when it has none.
    if (!window || left === null) return []
    return limit(window, { usedPercent: (1 - left) * 100, resetsAt: time(bucket.reset_time), scope })
  })
  return limits.length > 0 ? limits : unreadable()
}
