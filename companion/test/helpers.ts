import assert from "node:assert/strict"
import type { CommandResult, Run, RunOptions } from "../src/command.ts"
import type { Fetch } from "../src/http.ts"
import { limit } from "../src/json.ts"
import { UsageError, type ErrorCode, type Limit } from "../src/types.ts"

export const used = (window: Limit["window"], usedPercent: number, resetsAt: string | null = null, scope: string | null = null) =>
  limit(window, { usedPercent, resetsAt, scope })

/** Checks for a [UsageError] with [code]. */
export const failsWith = (code: ErrorCode) => (error: unknown) => {
  assert.ok(error instanceof UsageError, String(error))
  assert.equal(error.code, code)
  return true
}

/** Answers commands by the start of their arguments, and records what was run. */
export function fakeRun(answers: Record<string, Partial<CommandResult>>) {
  const calls: { args: readonly string[]; options: RunOptions | undefined }[] = []
  const run: Run = async (_file, args, options) => {
    calls.push({ args, options })
    const answer = Object.entries(answers).find(([start]) => args.join(" ").startsWith(start))?.[1]
    return { code: 0, stdout: "", stderr: "", ...answer }
  }
  return { run, calls }
}

/** Answers requests by a part of their address. */
export function fakeFetch(answers: Record<string, unknown>, status = 200, headers: Record<string, string> = {}) {
  const urls: string[] = []
  const fetch: Fetch = async (url, init) => {
    urls.push(url)
    assert.equal(new Headers(init.headers).get("authorization"), "Bearer secret")
    assert.equal(init.redirect, "manual")
    const answer = Object.entries(answers).find(([part]) => url.includes(part))
    if (!answer) return new Response("", { status: 500 })
    return new Response(typeof answer[1] === "string" ? answer[1] : JSON.stringify(answer[1]), { status, headers })
  }
  return { fetch, urls }
}
