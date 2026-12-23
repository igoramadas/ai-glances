import { getJson } from "../http.ts"
import { limit, number, objects, text, unreadable } from "../json.ts"
import type { ApiReader } from "./index.ts"

/** Official: https://api-docs.deepseek.com/api/get-user-balance. DeepSeek is pay as you go, so there is only a balance. */
export const readDeepSeek: ApiReader = async (fetch, { key }) => {
  const balances = objects((await getJson(fetch, "https://api.deepseek.com/user/balance", key)).balance_infos) ?? unreadable()
  if (balances.length === 0) unreadable()
  return balances
    .map((balance) => ({
      value: number(balance.total_balance) ?? unreadable(),
      unit: text(balance.currency) ?? unreadable(),
      kind: "left" as const,
    }))
    // An account can hold two currencies; the one with money in it comes first.
    .sort((a, b) => Number(b.value > 0) - Number(a.value > 0))
    .map((amount) => limit("balance", { amount }))
}
