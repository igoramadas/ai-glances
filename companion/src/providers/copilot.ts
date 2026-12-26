import { outdated, signedOut } from "../command.ts"
import { getJson } from "../http.ts"
import { limit, number, object, objects, parseObject, text, time, unreadable, type Json } from "../json.ts"
import { UsageError, type Limit } from "../types.ts"
import type { ApiReader, CommandReader } from "./index.ts"

/**
 * The interface GitHub's Copilot SDK uses, without the SDK. No session is made and no model is asked. Versions before
 * 1.0.100 stop at an option they don't know.
 */
const ARGS = [
  "--headless", "--stdio", "--no-auto-update", "--disable-client-telemetry",
  // Every run would leave a log file behind, in the folder with the logs of the user's own sessions.
  "--log-level", "none", "--log-dir", "/dev/null",
]
const AUTH = 1
const QUOTA = 2
const REQUESTS = [
  { id: AUTH, method: "account.getCurrentAuth" },
  { id: QUOTA, method: "account.getQuota" },
].map((request) => {
  const body = JSON.stringify({ jsonrpc: "2.0", ...request, params: {} })
  return `Content-Length: ${Buffer.byteLength(body)}\r\n\r\n${body}`
}).join("")

/** The quotas this version knows, by GitHub's names. The first one is the plan's own and has no scope. */
const SCOPES: Record<string, string | null> = { premium_interactions: null, chat: "Chat", completions: "Completions" }

/**
 * `account.getQuota`, documented for showing people what is left of their plan, but marked experimental:
 * https://docs.github.com/en/copilot/how-tos/copilot-sdk/features/usage-and-billing
 * It covers the account that `copilot` itself uses, also with a seat from an organisation. The command answers what it
 * was asked and then ends, because its input is closed.
 */
export const readCopilot: CommandReader = async (run, file) => {
  const { stdout, stderr } = await run(file, ARGS, { input: REQUESTS })
  if (/(unknown option|unexpected argument)/i.test(stderr)) throw outdated("GitHub Copilot CLI")
  return parseCopilot(stdout)
}

export function parseCopilot(stdout: string): Limit[] {
  // A header with its line breaks can't be part of a message: JSON escapes those.
  const messages = stdout.split(/Content-Length: *\d+\r\n(?:.+\r\n)*\r\n/i).filter(Boolean).map(parseObject)
  const answer = (id: number) => messages.find((message) => message.id === id)
  const quota = answer(QUOTA)
  if (!quota) throw new UsageError("unavailable", "GitHub Copilot CLI on the server gave no answer.")
  const error = object(quota.error)
  if (error) {
    if (error.code === -32601) throw outdated("GitHub Copilot CLI")
    // It also says this when GitHub can't be reached. The other answer then has a reason that isn't a refused sign-in.
    const reasons = object(answer(AUTH)?.result)?.authErrors
    const refused = !Array.isArray(reasons) || reasons.every((reason) => /\b401\b/.test(text(reason) ?? ""))
    if (/not authenticated/i.test(text(error.message) ?? "") && refused) throw signedOut("GitHub Copilot CLI")
    throw new UsageError("unavailable", "GitHub Copilot CLI couldn't load the plan's usage.")
  }
  const snapshots = object(object(quota.result)?.quotaSnapshots) ?? unreadable()
  const known = Object.entries(SCOPES).flatMap(([name, scope]) => {
    const snapshot = object(snapshots[name])
    return snapshot ? [{ snapshot, scope }] : []
  })
  if (known.length === 0 && Object.keys(snapshots).length > 0) unreadable()
  const limits = known.flatMap(({ snapshot, scope }) => quotaLimits(snapshot, scope))
  if (limits.length > 0) return limits
  throw new UsageError("no_access", "This GitHub account has no Copilot limits to show.")
}

/** One quota, and apart from it what was used on top. GitHub resets all of them monthly. */
function quotaLimits(snapshot: Json, scope: string | null): Limit[] {
  if (snapshot.isUnlimitedEntitlement === true) return []
  const [entitlement, used, left, extra, budget] = [
    snapshot.entitlementRequests, snapshot.usedRequests, snapshot.remainingPercentage, snapshot.overage, snapshot.overageEntitlement,
  ].map(number)
  if (entitlement == null || used == null || left == null) return unreadable()
  // Chat and completions are counted in messages and older plans in requests, for which the apps have no unit.
  const amount = (value: number): Limit["amount"] =>
    scope === null && snapshot.tokenBasedBilling === true ? { value, unit: "credits", kind: "used" } : null
  const resetsAt = time(snapshot.resetDate)
  return [
    // Without an allowance there is nothing to have a percentage of.
    ...(entitlement > 0 ? [limit("monthly", { usedPercent: 100 - left, amount: amount(used), resetsAt, scope })] : []),
    ...(extra && amount(extra)
      ? [limit("monthly", { usedPercent: budget ? (extra / budget) * 100 : null, amount: amount(extra), resetsAt, scope: "Additional usage" })]
      : []),
  ]
}

const BASE = "https://api.github.com"
const HEADERS = { "x-github-api-version": "2026-03-10" }

/**
 * Official: https://docs.github.com/en/rest/billing/usage, with a fine-grained token that has the "Plan" read
 * permission. GitHub reports the credits used but not the plan's allowance, so there is a percentage only with
 * [monthlyAllowance]. Seats paid by an organisation are not included.
 */
export const readCopilotApi: ApiReader = async (fetch, { key, monthlyAllowance }, now) => {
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
