import assert from "node:assert/strict"
import { test } from "node:test"
import type { ApiReader } from "../src/providers/index.ts"
import { readCommandCode } from "../src/providers/command-code.ts"
import { readCopilot } from "../src/providers/copilot.ts"
import { readDeepSeek } from "../src/providers/deepseek.ts"
import { readOpenCodeGo } from "../src/providers/opencode-go.ts"
import { readZai } from "../src/providers/zai.ts"
import { UsageError, type ErrorCode } from "../src/types.ts"
import { failsWith, fakeFetch, used } from "./helpers.ts"

// The shapes are the ones the Android app's own tests use, from the providers' docs and recorded answers.

const NOW = new Date("2026-12-23T12:00:00Z")
const read = (reader: ApiReader, answers: Record<string, unknown>, monthlyAllowance: number | null = null, status = 200) =>
  reader(fakeFetch(answers, status).fetch, { key: "secret", monthlyAllowance }, NOW)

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
  for (const key of ["", "sk-a\nb", "sk-…", "Bearer sk"]) {
    const { fetch, urls } = fakeFetch({})
    await assert.rejects(readOpenCodeGo(fetch, { key, monthlyAllowance: null }, NOW), failsWith("sign_in"))
    assert.equal(urls.length, 0)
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
  const [limit] = await readCopilot(fetch, { key: "secret", monthlyAllowance: null }, NOW)
  assert.equal(urls[1], "https://api.github.com/users/monalisa/settings/billing/ai_credit/usage?year=2026&month=12")
  assert.deepEqual([limit?.usedPercent, limit?.amount?.value, limit?.resetsAt], [null, 120.5, "2027-01-01T00:00:00.000Z"])
  const [withAllowance] = await read(readCopilot, { "/usage": { usageItems }, "/user": { login: "monalisa" } }, 482)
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
