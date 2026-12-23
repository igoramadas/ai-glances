import { outdated, signedOut } from "../command.ts"
import { limit, object, objects, number, parseObject, text, time, unreadable } from "../json.ts"
import { UsageError, type Limit } from "../types.ts"
import type { CommandReader } from "./index.ts"

/** The first version with a structured report: Agent SDK 0.3.273, which shares its last number with Claude Code. */
const MIN_VERSION = [2, 1, 273]

/**
 * `/usage` as the prompt of print mode. Claude Code answers it by itself, without a model turn:
 * https://code.claude.com/docs/en/agent-sdk/typescript#sdkusagereport
 */
const ARGS = [
  "-p", "/usage", "--output-format", "stream-json", "--verbose",
  // Without the user's hooks, plugins, MCP servers and tools, and without leaving a session behind.
  "--safe-mode", "--strict-mcp-config", "--tools", "", "--no-session-persistence", "--max-turns", "1",
]

export const readClaude: CommandReader = async (run, file) => {
  // An older version could take "/usage" as a question for the model.
  const version = (await run(file, ["--version"])).stdout.match(/^(\d+)\.(\d+)\.(\d+)/)?.slice(1).map(Number)
  if (!version || isOlder(version, MIN_VERSION)) throw outdated("Claude Code")
  return parseClaude((await run(file, ARGS)).stdout)
}

const isOlder = (version: number[], minimum: number[]): boolean => {
  const index = version.findIndex((part, i) => part !== minimum[i])
  return index >= 0 && version[index]! < minimum[index]!
}

export function parseClaude(stdout: string): Limit[] {
  const lines = stdout.split("\n").filter((line) => line.startsWith("{")).map(parseObject)
  const report = lines.map((line) => object(line.usage_report)).find((found) => found !== null)
  if (!report) {
    // Without a claude.ai sign-in there is only a text about the session.
    if (lines.some((line) => line.type === "result")) throw signedOut("Claude Code")
    return unreadable()
  }
  const rows = objects(object(report.rate_limits)?.limits)
  if (!rows) throw new UsageError("unavailable", "Claude Code couldn't load the plan's usage.")
  if (rows.length === 0) throw new UsageError("no_access", "This Claude plan has no usage limits to show.")
  const limits = rows.flatMap((row) => {
    const window = row.group === "session" ? "5h" : row.group === "weekly" ? "weekly" : null
    if (!window) return []
    const scope = object(row.scope)
    return limit(window, {
      usedPercent: number(row.percent) ?? unreadable(),
      resetsAt: time(row.resets_at),
      scope: text(object(scope?.model)?.display_name) ?? text(object(scope?.surface)?.display_name),
    })
  })
  return limits.length > 0 ? limits : unreadable()
}
