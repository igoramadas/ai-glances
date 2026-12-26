import assert from "node:assert/strict"
import { test } from "node:test"
import { limit } from "../src/json.ts"
import type { ApiReader } from "../src/providers/index.ts"
import { readCapy } from "../src/providers/capy.ts"
import { readCommandCode } from "../src/providers/command-code.ts"
import { readCopilotApi } from "../src/providers/copilot.ts"
import { readDeepSeek } from "../src/providers/deepseek.ts"
import { readDevin } from "../src/providers/devin.ts"
import { readOpenCodeGo } from "../src/providers/opencode-go.ts"
import { readOpenRouter } from "../src/providers/openrouter.ts"
import { readZai } from "../src/providers/zai.ts"
import { UsageError, type ErrorCode } from "../src/types.ts"
import { failsWith, fakeFetch, used } from "./helpers.ts"

// The shapes are the ones the Android app's own tests use, from the providers' docs and recorded answers.

const NOW = new Date("2026-12-23T12:00:00Z")
const read = (reader: ApiReader, answers: Record<string, unknown>, monthlyAllowance: number | null = null, status = 200) =>
  reader(fakeFetch(answers, status).fetch, { key: "secret", monthlyAllowance }, NOW)

const openRouter = (data: object, status = 200) => read(readOpenRouter, { "/api/v1/key": { data } }, null, status)
const budget = (reset_interval: string, limit_usd: number, spend_usd: number, resets_at?: string) =>
  ({ reset_interval, limit_usd, spend_usd, remaining_usd: limit_usd - spend_usd, resets_at })
const usd = (value: number, kind: "used" | "left" = "used") => ({ value, unit: "USD", kind })

test("openrouter keeps the tightest recurring budget per window", async () => {
  const reset = "2026-12-24T00:00:00.000Z"
  const budgets = [
    budget("weekly", 50, 10), budget("daily", 20, 10), budget("daily", 10, 5, reset),
    budget("monthly", 100, 75), budget("weekly", 10, 3), budget("weekly", 0, 0), budget("never", 5, 5),
  ]
  assert.deepEqual(await openRouter({ budgets }), [
    limit("daily", { usedPercent: 50, amount: usd(5), resetsAt: reset }),
    limit("weekly", { usedPercent: 100, amount: usd(0) }),
    limit("monthly", { usedPercent: 75, amount: usd(75) }),
  ])
})

test("openrouter falls back to the effective budget, key limit, balance or monthly spend", async () => {
  assert.deepEqual(await openRouter({ budgets: [], effective_budget: budget("weekly", 20, 5) }),
    [limit("weekly", { usedPercent: 25, amount: usd(5) })])
  assert.deepEqual(await openRouter({ limit: 20, limit_remaining: 15, limit_reset: "daily", usage_daily: 9 }),
    [limit("daily", { usedPercent: 25, amount: usd(5) })])
  assert.deepEqual(await openRouter({ limit: 20, limit_remaining: 15, limit_reset: null }),
    [limit("balance", { amount: usd(15, "left") })])
  assert.deepEqual(await openRouter({ limit: null, usage_monthly: 0 }), [limit("monthly", { amount: usd(0) })])
  await assert.rejects(openRouter({ budgets: [budget("daily", -1, 0)] }), failsWith("unreadable"))
  await assert.rejects(openRouter({}, 401), failsWith("sign_in"))
})

test("openrouter reports the tightest lifetime balance only without a recurring budget", async () => {
  const effective_budget = { reset_interval: null, limit_usd: 10, remaining_usd: 3 }
  const balance = (value: number) => [limit("balance", { amount: usd(value, "left") })]
  assert.deepEqual(await openRouter({ effective_budget, usage_monthly: 42 }), balance(3))
  const budgets = [{ reset_interval: null, limit_usd: 5, remaining_usd: -2 }, { limit_usd: 5, remaining_usd: -9 }]
  assert.deepEqual(await openRouter({ budgets, effective_budget, usage_monthly: 42 }), balance(-2))
  assert.deepEqual(await openRouter({ limit: 5, limit_remaining: -2, limit_reset: null }), balance(-2))
  assert.deepEqual(await openRouter({ budgets: [...budgets, budget("weekly", 10, 3)], effective_budget }),
    [limit("weekly", { usedPercent: 30, amount: usd(3) })])
})

test("openrouter reports zero-dollar caps as exhausted", async () => {
  assert.deepEqual(await openRouter({ effective_budget: budget("daily", 0, 4) }),
    [limit("daily", { usedPercent: 100, amount: usd(4) })])
  assert.deepEqual(await openRouter({ budgets: [{ reset_interval: "monthly", limit_usd: 0 }] }),
    [limit("monthly", { usedPercent: 100, amount: usd(0) })])
  assert.deepEqual(await openRouter({ limit: 0, limit_reset: "daily" }),
    [limit("daily", { usedPercent: 100, amount: usd(0) })])
  const balance = [limit("balance", { amount: usd(0, "left") })]
  assert.deepEqual(await openRouter({ budgets: [{ reset_interval: null, limit_usd: 0, remaining_usd: -3 }] }), balance)
  assert.deepEqual(await openRouter({ limit: 0, limit_reset: null, limit_remaining: 10 }), balance)
  await assert.rejects(openRouter({ limit: -1, limit_reset: null, limit_remaining: 0 }), failsWith("unreadable"))
})

test("openrouter reports the reset window's spend against a zero-dollar key limit", async () => {
  const usage = { usage_daily: 1, usage_weekly: 2, usage_monthly: 3, usage: 9 }
  const byok = { byok_usage_daily: 10, byok_usage_weekly: 20, byok_usage_monthly: 30 }
  for (const [window, spend, byokSpend] of [["daily", 1, 10], ["weekly", 2, 20], ["monthly", 3, 30]] as const) {
    const exhausted = (value: number) => [limit(window, { usedPercent: 100, amount: usd(value) })]
    const key = { limit: 0, limit_reset: window }
    assert.deepEqual(await openRouter({ ...key, limit_remaining: 0, ...usage, ...byok }), exhausted(spend))
    assert.deepEqual(await openRouter({ ...key, ...usage }), exhausted(spend))
    assert.deepEqual(await openRouter({ ...key, limit_remaining: 0, include_byok_in_limit: true, ...usage, ...byok }),
      exhausted(spend + byokSpend))
    assert.deepEqual(await openRouter({ ...key, limit_remaining: -4, ...usage }), exhausted(4))
    assert.deepEqual(await openRouter({ ...key, limit_remaining: 0 }), exhausted(0))
  }
})

test("opencode go reports the windows it got", async () => {
  const usage = {
    rolling: { status: "ok", percent: 30, resetsAt: "2026-11-21T15:00:00.000Z" },
    weekly: { status: "rate-limited", percent: 100, resetsAt: "soon" },
  }
  assert.deepEqual(await read(readOpenCodeGo, { "/inference/go/v1/usage": { usage } }), [used("5h", 30, "2026-11-21T15:00:00.000Z"), used("weekly", 100)])
})

test("an answer without usable figures is unreadable, never zero", async () => {
  for (const body of ['{"usage":{}}', '{"usage":{"weekly":{"status":"ok"}}}', "{}", "[]", "<html>", ""]) {
    await assert.rejects(read(readOpenCodeGo, { usage: body }), failsWith("unreadable"), body)
  }
})

test("http statuses become error codes", async () => {
  const expected: [number, ErrorCode][] = [
    [401, "sign_in"], [403, "no_access"], [404, "no_access"], [429, "rate_limited"], [302, "unavailable"], [503, "unavailable"],
  ]
  for (const [status, code] of expected) await assert.rejects(read(readOpenCodeGo, { usage: "{}" }, null, status), failsWith(code))
  const { fetch } = fakeFetch({ usage: {} }, 429, { "retry-after": "90" })
  await assert.rejects(readOpenCodeGo(fetch, { key: "secret", monthlyAllowance: null }, NOW), (error) => (error as UsageError).retryAfterMs === 90_000)
  const offline = async () => { throw new TypeError("fetch failed: secret") }
  await assert.rejects(readOpenCodeGo(offline, { key: "secret", monthlyAllowance: null }, NOW), (error) => {
    assert.doesNotMatch((error as Error).message, /secret/)
    return failsWith("unavailable")(error)
  })
})

test("a key that can't be a header is rejected without a request", async () => {
  for (const reader of [readOpenCodeGo, readDevin]) {
    for (const key of ["", "sk-a\nb", "sk-…", "Bearer sk"]) {
      const { fetch, urls } = fakeFetch({})
      await assert.rejects(reader(fetch, { key, monthlyAllowance: null }, NOW), failsWith("sign_in"))
      assert.equal(urls.length, 0)
    }
  }
})

test("deepseek leads with the currency that has money", async () => {
  const balance_infos = [{ currency: "CNY", total_balance: "0.00" }, { currency: "USD", total_balance: "4.20" }]
  assert.deepEqual((await read(readDeepSeek, { "/user/balance": { balance_infos } })).map((limit) => limit.amount), [
    { value: 4.2, unit: "USD", kind: "left" }, { value: 0, unit: "CNY", kind: "left" },
  ])
})

test("copilot adds up this month's credits", async () => {
  const usageItems = [
    { unitType: "ai-credits", grossQuantity: 100 }, { unitType: "AI-Credits", grossQuantity: 20.5 }, { unitType: "requests", grossQuantity: 9 },
  ]
  const { fetch, urls } = fakeFetch({ "/usage": { usageItems }, "/user": { login: "monalisa" } })
  const [limit] = await readCopilotApi(fetch, { key: "secret", monthlyAllowance: null }, NOW)
  assert.equal(urls[1], "https://api.github.com/users/monalisa/settings/billing/ai_credit/usage?year=2026&month=12")
  assert.deepEqual([limit?.usedPercent, limit?.amount?.value, limit?.resetsAt], [null, 120.5, "2027-01-01T00:00:00.000Z"])
  const [withAllowance] = await read(readCopilotApi, { "/usage": { usageItems }, "/user": { login: "monalisa" } }, 482)
  assert.equal(withAllowance?.usedPercent, 25)
})

const windowLimits = { fiveHour: { used: 3.5, cap: 14, resetAt: 1_798_000_000_000 }, weekly: { used: 7, cap: 35, resetAt: 0 } }

test("command code turns dollars into percentages", async () => {
  const answers = {
    "/whoami": { org: { id: "org 1" } },
    "/billing/credits": { credits: { monthlyCredits: 52.5, monthlyCreditsGranted: 70 }, windowLimits },
    "/billing/subscriptions": { data: { currentPeriodEnd: "2027-01-11T00:00:00Z" } },
  }
  const { fetch, urls } = fakeFetch(answers)
  assert.deepEqual(await readCommandCode(fetch, { key: "secret", monthlyAllowance: null }, NOW), [
    used("5h", 25, "2026-12-23T04:26:40.000Z"), used("weekly", 20), used("monthly", 25, "2027-01-11T00:00:00.000Z"),
  ])
  assert.ok(urls[1]?.endsWith("/billing/credits?orgId=org%201"))
})

test("command code without a grant shows what is left, and no reset when that fails", async () => {
  const limits = await read(readCommandCode, { "/whoami": { org: null }, "/billing/credits": { credits: { monthlyCredits: 12 } } })
  assert.deepEqual(limits.map(({ usedPercent, amount, resetsAt }) => [usedPercent, amount, resetsAt]), [
    [null, { value: 12, unit: "USD", kind: "left" }, null],
  ])
})

test("z.ai sorts its limits and marks the one for tools", async () => {
  const limits = [
    { type: "TIME_LIMIT", unit: 5, number: 1, percentage: 9 },
    { type: "TOKENS_LIMIT", unit: 6, number: 1, percentage: 34 },
    { type: "CREDIT_LIMIT", unit: 3, number: 5, percentage: 87, nextResetTime: 1_798_000_000_000 },
    { type: "NEW_LIMIT", unit: 3, number: 5, percentage: 1 },
    { type: "TOKENS_LIMIT", unit: 3, number: 7, percentage: 1 },
  ]
  assert.deepEqual(await read(readZai, { "/quota/limit": { success: true, data: { limits } } }), [
    used("5h", 87, "2026-12-23T04:26:40.000Z"), used("weekly", 34), { ...used("monthly", 9), toolsOnly: true },
  ])
})

test("z.ai reports failures inside a 200", async () => {
  for (const [code, error] of [[1001, "sign_in"], [1302, "rate_limited"], [1309, "no_access"], [500, "unavailable"]] as const) {
    await assert.rejects(read(readZai, { limit: { success: false, code } }), failsWith(error))
  }
  await assert.rejects(read(readZai, { limit: { success: true, data: { limits: [] } } }), failsWith("no_access"))
})

const devin = (planStatus: object, status?: number) => read(readDevin, { GetUserStatus: { userStatus: { planStatus } } }, null, status)
const pro = { planName: "Pro", billingStrategy: "BILLING_STRATEGY_QUOTA" }
const resets = { dailyQuotaResetAtUnix: "1798012800", weeklyQuotaResetAtUnix: "1798358400" }
const [daily, weekly] = ["2026-12-23T08:00:00.000Z", "2026-12-27T08:00:00.000Z"]
const money = (value: number) => ({ value, unit: "USD", kind: "left" })

test("devin turns what remains into what is used, and says who asks", async () => {
  const planStatus = { planInfo: pro, dailyQuotaRemainingPercent: 72, weeklyQuotaRemainingPercent: 86, ...resets, overageBalanceMicros: "12500000" }
  const { fetch, bodies } = fakeFetch({ GetUserStatus: { userStatus: { email: "someone@example.com", planStatus } } })
  const limits = await readDevin(fetch, { key: "secret", monthlyAllowance: null }, NOW)
  assert.deepEqual(limits.slice(0, 2), [used("daily", 28, daily), used("weekly", 14, weekly)])
  assert.deepEqual([limits.length, limits[2]?.window, limits[2]?.amount], [3, "balance", money(12.5)])
  const { metadata } = bodies[0] as { metadata: Record<string, string> }
  assert.deepEqual([metadata.apiKey, metadata.ideName], ["secret", "ai-glances"])
})

test("devin leaves out a zero, so a reset without a figure is a used up quota", async () => {
  assert.deepEqual(await devin({ planInfo: pro, weeklyQuotaRemainingPercent: 50, ...resets }), [used("daily", 100, daily), used("weekly", 50, weekly)])
})

test("devin plans without a daily limit, or with only credits", async () => {
  const max = { ...pro, hideDailyQuota: true }
  assert.deepEqual(await devin({ planInfo: max, dailyQuotaRemainingPercent: 100, weeklyQuotaRemainingPercent: 85, ...resets }), [used("weekly", 15, weekly)])
  const teams = await devin({ planInfo: { billingStrategy: "BILLING_STRATEGY_OTHER" }, ...resets, overageBalanceMicros: "80000000" })
  assert.deepEqual(teams.map(({ window, amount }) => [window, amount]), [["balance", money(80)]])
})

test("devin without usable figures is never zero", async () => {
  await assert.rejects(devin({ planInfo: { planName: "Enterprise" } }), failsWith("no_access"))
  await assert.rejects(devin({ dailyQuotaRemainingPercent: "NaN" }), failsWith("unreadable"))
  await assert.rejects(read(readDevin, { GetUserStatus: {} }), failsWith("unreadable"))
  await assert.rejects(devin({}, 401), failsWith("sign_in"))
})

// From https://docs.capy.ai/api-reference/usage/get-usage-balance
const RESET = "2027-01-03T00:00:00.000Z"
const included = [
  { feature: "machine_minutes", unit: "minutes", granted: 6000, used: 1500, remaining: 4500, resetsAt: RESET },
  { feature: "review_credits", unit: "credits", granted: 250, used: 25, remaining: 225, resetsAt: null },
  { feature: "something_new", unit: "things", granted: 1, used: 1, remaining: 0, resetsAt: null },
]
const balance = { currency: "USD", grantedDollars: 200, usedDollars: 50, remainingDollars: 150, unlimited: false, resetsAt: RESET, included }
const none = { grantedDollars: null, usedDollars: null, remainingDollars: null, resetsAt: null }

test("capy reports credits, what the plan includes and the balance", async () => {
  const limits = await read(readCapy, { "/api/v1/usage/balance": balance })
  assert.deepEqual(limits.slice(0, 3), [used("monthly", 25, RESET, "Credits"), used("monthly", 25, RESET, "Machine time"), used("monthly", 10, null, "Reviews")])
  assert.deepEqual([limits.length, limits[3]?.window, limits[3]?.amount], [4, "balance", money(150)])
})

test("capy has a percentage of credits only when they reset", async () => {
  const bought = await read(readCapy, { balance: { ...balance, resetsAt: null, remainingDollars: -2.5, included: [] } })
  assert.deepEqual(bought.map(({ window, usedPercent, amount }) => [window, usedPercent, amount]), [["balance", null, money(-2.5)]])
  // The free plan has no credits, only reviews.
  assert.deepEqual(await read(readCapy, { balance: { ...balance, ...none, included: [included[1]] } }), [used("monthly", 10, null, "Reviews")])
})

test("capy without usable figures is never zero", async () => {
  await assert.rejects(read(readCapy, { balance: { ...balance, ...none, unlimited: true, included: [] } }), failsWith("no_access"))
  await assert.rejects(read(readCapy, { balance: { ...balance, included: [{ ...included[0], used: "NaN" }] } }), failsWith("unreadable"))
  await assert.rejects(read(readCapy, { balance: { unlimited: false, included: [] } }), failsWith("unreadable"))
  await assert.rejects(read(readCapy, { balance: { _tag: "capy/Forbidden" } }, null, 403), failsWith("no_access"))
})
