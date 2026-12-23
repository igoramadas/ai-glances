import { requireSubcommand, signedOut } from "../command.ts"
import { isObject, limit, number, object, parseObject, seconds, text, unreadable, type Json } from "../json.ts"
import { UsageError, type Limit } from "../types.ts"
import type { CommandReader } from "./index.ts"

const MINUTES_PER_DAY = 1440

/** Codex's documented interface for other programs: https://learn.chatgpt.com/docs/app-server */
const REQUESTS = [
  { method: "initialize", id: 0, params: { clientInfo: { name: "ai_glances", title: "AI Glances", version: "1.0.0" } } },
  { method: "initialized", params: {} },
  { method: "account/rateLimits/read", id: 1 },
].map((message) => JSON.stringify(message) + "\n").join("")

export const readChatGpt: CommandReader = async (run, file) => {
  await requireSubcommand(run, file, "app-server", "Codex")
  const { stdout } = await run(file, ["app-server"], { input: REQUESTS, until: (output) => answer(output) !== null })
  return parseChatGpt(stdout)
}

/** The answer to the second request, among other messages. Only whole lines count. */
function answer(stdout: string): Json | null {
  const lines = stdout.split("\n").slice(0, -1).filter((line) => line.startsWith("{"))
  return lines.map(parseObject).find((message) => message.id === 1) ?? null
}

export function parseChatGpt(stdout: string): Limit[] {
  const message = answer(stdout)
  if (!message) throw new UsageError("unavailable", "Codex on the server gave no answer.")
  const error = object(message.error)
  if (error) {
    // "codex account authentication required…", or "chatgpt authentication required…" with an API key.
    if (/authentication required/i.test(text(error.message) ?? "")) throw signedOut("Codex")
    throw new UsageError("unavailable", "Codex couldn't load the plan's usage.")
  }
  const result = object(message.result)
  const main = object(result?.rateLimits) ?? unreadable()
  const others = Object.entries(object(result?.rateLimitsByLimitId) ?? {})
    .flatMap(([id, bucket]) => (isObject(bucket) && id !== (main.limitId ?? "codex") ? [bucket] : []))
  const limits = [
    ...windows(main, null),
    ...others.flatMap((bucket) => windows(bucket, text(bucket.limitName) ?? text(bucket.limitId) ?? "Other")),
  ]
  if (limits.length > 0) return limits
  // Plans without windows pay with credits.
  const credits = object(main.credits)
  const balance = number(credits?.balance)
  if (credits?.hasCredits === true && balance !== null) {
    return [limit("balance", { amount: { value: balance, unit: "credits", kind: "left" } })]
  }
  throw new UsageError("no_access", "This ChatGPT plan has no usage limits to show.")
}

function windows(bucket: Json, scope: string | null): Limit[] {
  const rolling = [object(bucket.primary), object(bucket.secondary)].flatMap((window) => {
    const length = window && windowOf(number(window.windowDurationMins))
    // A length this version doesn't know is left out rather than mislabelled.
    if (!length) return []
    return limit(length, { usedPercent: number(window.usedPercent) ?? unreadable(), resetsAt: seconds(window.resetsAt), scope })
  })
  const spend = object(bucket.individualLimit)
  const left = number(spend?.remainingPercent)
  if (!spend || left === null || spend.limit === "unlimited") return rolling
  return [...rolling, limit("monthly", { usedPercent: 100 - left, resetsAt: seconds(spend.resetsAt), scope })]
}

function windowOf(minutes: number | null): Limit["window"] | null {
  if (minutes === 300) return "5h"
  const days = (minutes ?? 0) / MINUTES_PER_DAY
  if (days === 1) return "daily"
  if (days === 7) return "weekly"
  return days >= 28 && days <= 31 ? "monthly" : null
}
