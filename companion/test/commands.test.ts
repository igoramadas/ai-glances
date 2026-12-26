import assert from "node:assert/strict"
import { chmod, mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { after, before, test } from "node:test"
import { createRun, findCommand } from "../src/command.ts"
import { limit } from "../src/json.ts"
import { parseAntigravity, readAntigravity } from "../src/providers/antigravity.ts"
import { parseChatGpt, readChatGpt } from "../src/providers/chatgpt.ts"
import { parseClaude, readClaude } from "../src/providers/claude.ts"
import { parseCopilot, readCopilot } from "../src/providers/copilot.ts"
import { parseGrok, readGrok } from "../src/providers/grok.ts"
import { parseMeta, readMeta } from "../src/providers/meta.ts"
import { UsageError } from "../src/types.ts"
import { failsWith, fakeRun, used } from "./helpers.ts"

const lines = (...messages: object[]) => messages.map((message) => JSON.stringify(message) + "\n").join("")

// Claude Code: the shape is from https://code.claude.com/docs/en/agent-sdk/typescript#sdkusagereport

const claudeAnswer = (limits: unknown) =>
  lines(
    { type: "system", subtype: "init" },
    { type: "assistant", usage_report: { session: { total_cost_usd: 0 }, rate_limits: limits === undefined ? null : { limits } } },
    { type: "result", subtype: "success", num_turns: 0 },
  )
const row = (values: object) => ({ kind: "session", group: "session", percent: 0, resets_at: null, severity: "normal", is_active: false, ...values })

test("claude reports its session, weekly and model limits", () => {
  const limits = parseClaude(claudeAnswer([
    row({ percent: 42, resets_at: "2026-12-23T18:00:00.123456+00:00", scope: null }),
    row({ kind: "weekly_all", group: "weekly", percent: 68.5, resets_at: "2026-12-27T01:00:00+01:00" }),
    row({ kind: "weekly_scoped", group: "weekly", percent: 12, scope: { model: { display_name: "Opus" }, surface: null } }),
    row({ kind: "yearly", group: "yearly", percent: 1 }),
  ]))
  assert.deepEqual(limits, [
    used("5h", 42, "2026-12-23T18:00:00.123Z"),
    used("weekly", 68.5, "2026-12-27T00:00:00.000Z"),
    used("weekly", 12, null, "Opus"),
  ])
})

test("claude without a report, plan or figures is an error, never zero", () => {
  assert.throws(() => parseClaude(lines({ type: "assistant" }, { type: "result" })), failsWith("sign_in"))
  assert.throws(() => parseClaude(claudeAnswer(undefined)), failsWith("unavailable"))
  assert.throws(() => parseClaude(claudeAnswer(null)), failsWith("unavailable"))
  assert.throws(() => parseClaude(claudeAnswer([])), failsWith("no_access"))
  assert.throws(() => parseClaude(claudeAnswer([row({ percent: null })])), failsWith("unreadable"))
  assert.throws(() => parseClaude("Welcome\n"), failsWith("unreadable"))
})

test("claude is only asked when its version answers /usage itself", async () => {
  for (const version of ["2.1.272 (Claude Code)", "2.0.999 (Claude Code)", "1.9.300", "", "unknown"]) {
    const { run, calls } = fakeRun({ "--version": { stdout: version } })
    await assert.rejects(readClaude(run, "claude"), failsWith("outdated"))
    assert.equal(calls.length, 1, version)
  }
  for (const version of ["2.1.273 (Claude Code)", "2.2.0", "3.0.0"]) {
    const { run, calls } = fakeRun({ "--version": { stdout: version }, "-p": { stdout: claudeAnswer([row({ percent: 5 })]) } })
    assert.deepEqual(await readClaude(run, "claude"), [used("5h", 5)])
    assert.deepEqual(calls[1]?.args.slice(0, 2), ["-p", "/usage"])
  }
})

// Codex: https://learn.chatgpt.com/docs/app-server and the schema in openai/codex

const bucket = (values: object) => ({ limitId: "codex", limitName: null, primary: null, secondary: null, credits: null, individualLimit: null, ...values })
const window = (usedPercent: number, windowDurationMins: number | null, resetsAt: number | null = 1_798_000_000) => ({ usedPercent, windowDurationMins, resetsAt })
const codexAnswer = (rateLimits: object, rateLimitsByLimitId: object | null = null) =>
  lines({ id: 0, result: { userAgent: "codex" } }, { method: "account/updated", params: {} }, { id: 1, result: { rateLimits, rateLimitsByLimitId } })
const RESET = "2026-12-23T04:26:40.000Z"

test("chatgpt names windows by their length and leaves out unknown ones", () => {
  assert.deepEqual(parseChatGpt(codexAnswer(bucket({ primary: window(25, 300), secondary: window(70, 10_080) }))), [
    used("5h", 25, RESET), used("weekly", 70, RESET),
  ])
  // The free plan has one window of 30 days.
  assert.deepEqual(parseChatGpt(codexAnswer(bucket({ primary: window(9, 43_200, null) }))), [used("monthly", 9)])
  assert.deepEqual(parseChatGpt(codexAnswer(bucket({ primary: window(3, 15), secondary: window(4, 1440) }))), [used("daily", 4, RESET)])
})

test("chatgpt lists other buckets once, with their name", () => {
  const main = bucket({ primary: window(25, 300) })
  const answer = codexAnswer(main, { codex: main, codex_other: bucket({ limitId: "codex_other", limitName: "Spark", primary: window(42, 300) }) })
  assert.deepEqual(parseChatGpt(answer), [used("5h", 25, RESET), used("5h", 42, RESET, "Spark")])
})

test("chatgpt plans without windows show a spend limit or credits", () => {
  const individualLimit = { unit: "credit", limit: "1000", used: "250", remainingPercent: 75, resetsAt: 1_798_000_000 }
  assert.deepEqual(parseChatGpt(codexAnswer(bucket({ individualLimit }))), [used("monthly", 25, RESET)])
  const credits = { hasCredits: true, unlimited: false, balance: "120.5" }
  assert.deepEqual(parseChatGpt(codexAnswer(bucket({ credits })))[0]?.amount, { value: 120.5, unit: "credits", kind: "left" })
  assert.throws(() => parseChatGpt(codexAnswer(bucket({ individualLimit: { ...individualLimit, limit: "unlimited" } }))), failsWith("no_access"))
})

test("chatgpt errors", () => {
  const error = (message: string) => lines({ id: 0, result: {} }, { id: 1, error: { code: -32600, message } })
  assert.throws(() => parseChatGpt(error("codex account authentication required to read rate limits")), failsWith("sign_in"))
  assert.throws(() => parseChatGpt(error("failed to fetch codex rate limits")), failsWith("unavailable"))
  assert.throws(() => parseChatGpt(lines({ id: 0, result: {} })), failsWith("unavailable"))
  assert.throws(() => parseChatGpt(lines({ id: 1, result: {} })), failsWith("unreadable"))
})

test("chatgpt follows the app-server handshake", async () => {
  const { run, calls } = fakeRun({
    "--help": { stdout: "Commands:\n  exec        Run\n  app-server  Run the app server\n" },
    "app-server": { stdout: codexAnswer(bucket({ primary: window(25, 300) })) },
  })
  assert.equal((await readChatGpt(run, "codex")).length, 1)
  const { input = "", until } = calls[1]!.options!
  assert.deepEqual(input.trim().split("\n").map((line) => JSON.parse(line).method), ["initialize", "initialized", "account/rateLimits/read"])
  assert.equal(until?.('{"id":0,"result":{}}\n{"id":1,"resu'), false)
  assert.equal(until?.('{"id":0,"result":{}}\n{"id":1,"result":{}}\n'), true)
})

// Antigravity: the shape is from trackers that recorded it, like adam0307a/freemux

const agyAnswer = (groups: unknown) => JSON.stringify({ status: "SUCCESS", command: { name: "usage", data: { groups } } })

test("antigravity reports what is used, for each group of models", () => {
  const limits = parseAntigravity(agyAnswer([
    { name: "Gemini Models", buckets: [
      { id: "gemini-weekly", window: "weekly", remaining_fraction: 0.25, reset_time: "2026-12-12T21:55:11Z" },
      { id: "gemini-5h", window: "5h", remaining_fraction: 1 }] },
    { name: "Claude and GPT models", buckets: [{ window: "weekly", remaining_fraction: 0 }, { window: "5h" }, { window: "hourly", remaining_fraction: 1 }] },
  ]))
  assert.deepEqual(limits, [
    used("5h", 0, null, "Gemini"), used("weekly", 75, "2026-12-12T21:55:11.000Z", "Gemini"), used("weekly", 100, null, "Claude and GPT"),
  ])
})

test("antigravity errors", async () => {
  assert.throws(() => parseAntigravity(agyAnswer([])), failsWith("no_access"))
  assert.throws(() => parseAntigravity(agyAnswer([{ name: "Gemini Models", buckets: [{ window: "weekly" }] }])), failsWith("unreadable"))
  assert.throws(() => parseAntigravity("{}"), failsWith("unreadable"))
  const help = { stderr: "Available subcommands:\n  usage           Show account quota usage\n" }
  const read = (usage: object, login: number, file: string) => readAntigravity(fakeRun({ "--help": help, usage, login: { code: login } }).run, file)
  const failed = { code: 1, stderr: "Error: no quota summary is available for this account\n" }
  await assert.rejects(read(failed, 0, "agy-1"), failsWith("no_access"))
  await assert.rejects(read(failed, 1, "agy-2"), failsWith("sign_in"))
  await assert.rejects(read({ code: 1, stderr: "Error: timeout" }, 0, "agy-3"), failsWith("unavailable"))
})

// Muse Code: the shape is from CodexBar's tests

test("meta reports its five-hour and weekly allowance", () => {
  const answer = {
    schemaVersion: 1, reason: null, hint: null,
    allowance: { tier: "Example", window: { usedPercent: 17.25, resetsAtMs: 1_798_000_000_000 }, weekly: { usedPercent: 90, resetsAtMs: 0 } },
  }
  assert.deepEqual(parseMeta(JSON.stringify(answer)), [used("5h", 17.25, RESET), used("weekly", 90)])
})

test("meta errors", () => {
  const parse = (value: object) => () => parseMeta(JSON.stringify(value))
  assert.throws(parse({ schemaVersion: 1, allowance: null, reason: "not_logged_in" }), failsWith("sign_in"))
  assert.throws(parse({ schemaVersion: 1, allowance: null, reason: "no_usage" }), failsWith("no_access"))
  assert.throws(parse({ schemaVersion: 2, allowance: { window: { usedPercent: 1 } } }), failsWith("unreadable"))
  assert.throws(parse({ schemaVersion: 1, allowance: {} }), failsWith("unreadable"))
})

// Grok: the shape is from version 2.0.21, with made-up figures

const grokAnswer = (values: object) => JSON.stringify({
  status: "ok", plan: "Premium", period: "weekly", usedPercent: 57.5, resetsAt: "2026-12-27T21:55:11Z",
  payAsYouGo: { mode: "limited", usedCents: 1200, limitCents: 5000 }, partialFailure: null, ...values,
})
const grokWeekly = used("weekly", 57.5, "2026-12-27T21:55:11.000Z")
const paid = (usedPercent: number | null, value: number) =>
  limit("monthly", { usedPercent, amount: { value, unit: "USD", kind: "used" }, scope: "Pay as you go" })

test("grok reports the plan's limit, and apart from it what is paid for on top", () => {
  assert.deepEqual(parseGrok(grokAnswer({})), [grokWeekly, paid(24, 12)])
  assert.deepEqual(parseGrok(grokAnswer({ period: "monthly", resetsAt: null, payAsYouGo: null })), [used("monthly", 57.5)])
  // Turned off, and without a limit.
  assert.deepEqual(parseGrok(grokAnswer({ payAsYouGo: { mode: "disabled", usedCents: 0, limitCents: 0 } })), [grokWeekly])
  assert.deepEqual(parseGrok(grokAnswer({ payAsYouGo: { mode: "unlimited", usedCents: 350, limitCents: null } })), [grokWeekly, paid(null, 3.5)])
  // What could be read counts, also when the rest failed.
  assert.deepEqual(parseGrok(grokAnswer({ payAsYouGo: null, partialFailure: "billing" })), [grokWeekly])
})

test("grok without usable figures is an error, never zero", () => {
  const nothing = { usedPercent: null, payAsYouGo: null }
  assert.throws(() => parseGrok(grokAnswer({ ...nothing })), failsWith("no_access"))
  assert.throws(() => parseGrok(grokAnswer({ ...nothing, partialFailure: "usage" })), failsWith("unavailable"))
  assert.throws(() => parseGrok(grokAnswer({ plan: "Free", period: null, payAsYouGo: null })), failsWith("no_access"))
  assert.throws(() => parseGrok("Usage limits are managed by your team.\n"), failsWith("no_access"))
  assert.throws(() => parseGrok(grokAnswer({ status: "error" })), failsWith("unavailable"))
  assert.throws(() => parseGrok(grokAnswer({ usedPercent: undefined })), failsWith("unreadable"))
  assert.throws(() => parseGrok("Welcome\n"), failsWith("unreadable"))
})

test("grok says why it has no answer", async () => {
  const help = { stdout: "Usage: grok [PROMPT]... [COMMAND]\nCommands:\n  usage          Print your plan's usage limit\n" }
  const read = (usage: object, file: string) => readGrok(fakeRun({ "--help": help, usage }).run, file)
  assert.deepEqual(await read({ stdout: grokAnswer({}) }, "grok-1"), [grokWeekly, paid(24, 12)])
  await assert.rejects(read({ code: 1, stderr: "Error: Not signed in. To authenticate without a browser, run:\n  grok login" }, "grok-2"), failsWith("sign_in"))
  await assert.rejects(read({ code: 1, stderr: "Error: `grok usage` can't show your plan's usage here yet." }, "grok-3"), failsWith("outdated"))
  await assert.rejects(read({ code: 2, stderr: "error: unexpected argument '--json' found" }, "grok-4"), failsWith("outdated"))
  await assert.rejects(read({ code: 1, stderr: "Error: timeout" }, "grok-5"), failsWith("unavailable"))
})

// GitHub Copilot: the shape is from version 1.0.129 and the schema in github/copilot-sdk, with made-up figures

const framed = (...messages: object[]) => messages.map((message) => {
  const body = JSON.stringify({ jsonrpc: "2.0", ...message })
  return `Content-Length: ${Buffer.byteLength(body)}\r\n\r\n${body}`
}).join("")
const quota = (values: object) => ({
  isUnlimitedEntitlement: false, entitlementRequests: 1000, usedRequests: 250, remainingPercentage: 75, overage: 0,
  overageEntitlement: 0, resetDate: "2027-01-01T00:00:00.000Z", tokenBasedBilling: true, ...values,
})
const unlimited = quota({ isUnlimitedEntitlement: true, entitlementRequests: 0, usedRequests: 0, remainingPercentage: 100, resetDate: undefined })
const copilotAnswer = (quotaSnapshots: object) =>
  framed({ id: 1, result: { authInfo: { type: "user", login: "zoë" } } }, { method: "notice", params: {} }, { id: 2, result: { quotaSnapshots } })
const copilotError = (message: string, result: object = {}, code = -32603) => framed({ id: 2, error: { code, message } }, { id: 1, result })
const NEW_YEAR = "2027-01-01T00:00:00.000Z"
const credits = (usedPercent: number | null, value: number, scope: string | null = null) =>
  limit("monthly", { usedPercent, amount: { value, unit: "credits", kind: "used" }, resetsAt: NEW_YEAR, scope })

test("copilot reports the plan's credits, and leaves out what is unlimited or unknown", () => {
  const plan = { chat: unlimited, completions: unlimited, premium_interactions: quota({}), new_quota: quota({ usedRequests: 900 }) }
  assert.deepEqual(parseCopilot(copilotAnswer(plan)), [credits(25, 250)])
  // Used up, with paid use on top, without and with a budget for it.
  const exhausted = { usedRequests: 1000, remainingPercentage: 0, overage: 40 }
  assert.deepEqual(parseCopilot(copilotAnswer({ premium_interactions: quota(exhausted) })), [credits(100, 1000), credits(null, 40, "Additional usage")])
  assert.deepEqual(parseCopilot(copilotAnswer({ premium_interactions: quota({ ...exhausted, overageEntitlement: 200 }) }))[1], credits(20, 40, "Additional usage"))
})

test("copilot shows no credits where another unit is counted", () => {
  const free = { chat: quota({ entitlementRequests: 50, usedRequests: 5, remainingPercentage: 90 }), premium_interactions: quota({ tokenBasedBilling: false }) }
  assert.deepEqual(parseCopilot(copilotAnswer(free)), [used("monthly", 25, NEW_YEAR), used("monthly", 10, NEW_YEAR, "Chat")])
})

test("copilot without usable figures is an error, never zero", () => {
  assert.throws(() => parseCopilot(copilotAnswer({})), failsWith("no_access"))
  assert.throws(() => parseCopilot(copilotAnswer({ chat: unlimited, premium_interactions: unlimited })), failsWith("no_access"))
  assert.throws(() => parseCopilot(copilotAnswer({ premium_interactions: quota({ entitlementRequests: 0, usedRequests: 0 }) })), failsWith("no_access"))
  assert.throws(() => parseCopilot(copilotAnswer({ new_quota: quota({}) })), failsWith("unreadable"))
  assert.throws(() => parseCopilot(copilotAnswer({ premium_interactions: quota({ remainingPercentage: null }) })), failsWith("unreadable"))
  assert.throws(() => parseCopilot(framed({ id: 2, result: {} })), failsWith("unreadable"))
  assert.throws(() => parseCopilot(""), failsWith("unavailable"))
})

test("copilot tells signed out from offline", () => {
  const message = "Request account.getQuota failed with message: Not authenticated. Please authenticate first."
  assert.throws(() => parseCopilot(copilotError(message)), failsWith("sign_in"))
  assert.throws(() => parseCopilot(copilotError(message, { authErrors: ["Failed to fetch OAuth user login (401): Bad credentials"] })), failsWith("sign_in"))
  assert.throws(() => parseCopilot(copilotError(message, { authErrors: ["Failed to fetch OAuth user login: network fetch failed"] })), failsWith("unavailable"))
  assert.throws(() => parseCopilot(copilotError("Internal error")), failsWith("unavailable"))
  assert.throws(() => parseCopilot(copilotError("Unhandled method account.getQuota", {}, -32601)), failsWith("outdated"))
})

test("a tool that doesn't know the command is never given it as a prompt", async () => {
  const { run, calls } = fakeRun({ "--help": { stdout: "Usage: muse [PROMPT]\nCommands:\n  exec  Run\nShows usage of nothing\n" } })
  await assert.rejects(readMeta(run, "old-muse"), failsWith("outdated"))
  assert.deepEqual(calls.map((call) => call.args), [["--help"]])
})

// Real processes

let folder: string
before(async () => { folder = await mkdtemp(join(tmpdir(), "aiglances-")) })
after(() => rm(folder, { recursive: true }))

async function script(name: string, body: string): Promise<string> {
  const file = join(folder, name)
  await writeFile(file, `#!/bin/sh\n${body}\n`)
  await chmod(file, 0o700)
  return file
}

test("copilot is asked once, without a session, and ends by itself", async () => {
  const run = createRun(folder, 5000)
  const answer = join(folder, "copilot-answer")
  await writeFile(answer, copilotAnswer({ premium_interactions: quota({}) }))
  // Like the real one, it goes on until its input is closed.
  const file = await script("copilot", `printf '%s\\n' "$@" > copilot-args; cat > copilot-input; cat "${answer}"`)
  assert.deepEqual(await readCopilot(run, file), [credits(25, 250)])
  const requests = (await readFile(join(folder, "copilot-input"), "utf8")).split(/Content-Length: \d+\r\n\r\n/).slice(1)
  assert.deepEqual(requests.map((request) => JSON.parse(request).method), ["account.getCurrentAuth", "account.getQuota"])
  const args = await readFile(join(folder, "copilot-args"), "utf8")
  for (const arg of ["--headless", "--stdio", "--no-auto-update", "--disable-client-telemetry"]) assert.ok(args.split("\n").includes(arg), arg)

  const old = await script("old-copilot", `echo "error: unknown option '--headless'" >&2; exit 1`)
  await assert.rejects(readCopilot(run, old), failsWith("outdated"))
  await assert.rejects(readCopilot(run, await script("odd-copilot", "echo Welcome")), failsWith("unreadable"))
  await assert.rejects(readCopilot(createRun(folder, 200), await script("slow-copilot", "sleep 30 & wait")), failsWith("unavailable"))
})

test("arguments reach a command as they are, without a shell", async () => {
  const file = await script("args", 'printf "%s|" "$@"; pwd')
  const { stdout } = await createRun(folder)(file, ["$(id)", "; echo no", ""])
  assert.equal(stdout, `$(id)|; echo no||${folder}\n`)
})

test("the server's own settings stay out of a command's environment", async () => {
  process.env.AIGLANCES_KEY_ZAI = "secret"
  try {
    const { stdout } = await createRun(folder)(await script("env", "env"), [])
    assert.match(stdout, /^PATH=/m)
    assert.doesNotMatch(stdout, /AIGLANCES|secret/)
  } finally {
    delete process.env.AIGLANCES_KEY_ZAI
  }
})

test("a command that hangs, floods or doesn't exist fails", async () => {
  // The child process keeps the output open, so it has to end too.
  await assert.rejects(createRun(folder, 200)(await script("hang", "sleep 30 & wait"), []), failsWith("unavailable"))
  await assert.rejects(createRun(folder)(await script("flood", "yes"), []), failsWith("unavailable"))
  await assert.rejects(createRun(folder)(join(folder, "missing"), []), failsWith("unavailable"))
})

test("a command that waits for more input ends once it answered", async () => {
  const file = await script("ask", 'read line; echo "got $line"; read more')
  const { stdout } = await createRun(folder)(file, [], { input: "hello\n", until: (output) => output.includes("\n") })
  assert.equal(stdout, "got hello\n")
  await assert.rejects(
    createRun(folder)(file, [], { input: "hello\n", until: () => { throw new UsageError("unreadable", "Bad output.") } }),
    failsWith("unreadable"),
  )
})

test("a complete answer stands, whatever happens until the command has ended", async () => {
  const flood = await script("answer-flood", "yes")
  let calls = 0
  await createRun(folder)(flood, [], { until: () => {
    if (calls++) throw new UsageError("unreadable", "Bad output.")
    return true
  } })
  assert.equal(calls, 1)
  // The time runs out while the answer is being checked.
  await createRun(folder, 500)(flood, [], { until: () => {
    const end = Date.now() + 700
    while (Date.now() < end);
    return true
  } })
})

test("commands are found on the path or by their full path", async () => {
  const file = await script("tool", "true")
  const dir = join(folder, "dir-tool")
  await mkdir(dir)
  assert.equal(await findCommand("tool", `relative:${folder}`), file)
  assert.equal(await findCommand(file, ""), file)
  assert.equal(await findCommand("dir-tool", folder), null)
  assert.equal(await findCommand(dir, ""), null)
  assert.equal(await findCommand("no-such-tool", folder), null)
})
