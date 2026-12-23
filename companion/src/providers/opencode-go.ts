import { getJson } from "../http.ts"
import { limit, number, object, time, unreadable } from "../json.ts"
import type { ApiReader } from "./index.ts"

const WINDOWS = [["rolling", "5h"], ["weekly", "weekly"], ["monthly", "monthly"]] as const

/** Official: the "Usage" section of https://opencode.ai/docs/go/ documents this endpoint for use in other clients. */
export const readOpenCodeGo: ApiReader = async (fetch, { key }) => {
  const usage = object((await getJson(fetch, "https://opencode.ai/inference/go/v1/usage", key)).usage) ?? unreadable()
  const limits = WINDOWS.flatMap(([name, window]) => {
    const value = object(usage[name])
    if (!value) return []
    return limit(window, { usedPercent: number(value.percent) ?? unreadable(), resetsAt: time(value.resetsAt) })
  })
  return limits.length > 0 ? limits : unreadable()
}
