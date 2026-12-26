import { limit } from "./json.ts"
import type { Read } from "./usage.ts"
import { UsageError, type Limit, type ProviderId } from "./types.ts"

const inHours = (hours: number) => new Date(Date.now() + hours * 3_600_000).toISOString()
const used = (window: Limit["window"], usedPercent: number, hours: number, scope: string | null = null) =>
  limit(window, { usedPercent, resetsAt: inHours(hours), scope })

/** Made-up figures, to try the app without accounts. No command is run and no provider is asked. */
export const readDemo: Read = async (id) => {
  const samples: Partial<Record<ProviderId, () => Limit[]>> = {
    claude: () => [used("5h", 42, 2.2), used("weekly", 68, 72)],
    chatgpt: () => [used("5h", 87, 1.3), used("weekly", 34, 120)],
    antigravity: () => [
      used("5h", 12, 3.4, "Gemini"), used("weekly", 23, 96, "Gemini"),
      used("5h", 35, 3.4, "Claude and GPT"), used("weekly", 61, 96, "Claude and GPT"),
    ],
    copilot: () => [
      limit("monthly", { usedPercent: 96, amount: { value: 6720, unit: "credits", kind: "used" }, resetsAt: inHours(200) }),
    ],
    "opencode-go": () => [used("5h", 18, 2.8), used("weekly", 51, 60), used("monthly", 44, 290)],
    deepseek: () => [limit("balance", { amount: { value: 12.4, unit: "USD", kind: "left" } })],
    devin: () => [used("daily", 73, 11), used("weekly", 41, 59), limit("balance", { amount: { value: 18.5, unit: "USD", kind: "left" } })],
    capy: () => [
      used("monthly", 36, 250, "Credits"), used("monthly", 58, 250, "Machine time"), used("monthly", 12, 250, "Reviews"),
      limit("balance", { amount: { value: 64, unit: "USD", kind: "left" } }),
    ],
    grok: () => [
      used("weekly", 57, 101),
      limit("monthly", { usedPercent: 24, amount: { value: 12, unit: "USD", kind: "used" }, scope: "Pay as you go" }),
    ],
    openrouter: () => [
      limit("daily", { usedPercent: 40, amount: { value: 2, unit: "USD", kind: "used" }, resetsAt: inHours(14) }),
      limit("weekly", { usedPercent: 54, amount: { value: 13.5, unit: "USD", kind: "used" }, resetsAt: inHours(82) }),
      limit("monthly", { usedPercent: 63, amount: { value: 63, unit: "USD", kind: "used" }, resetsAt: inHours(260) }),
    ],
    zai: () => { throw new UsageError("sign_in", "The key was rejected. Set a new one on the server.") },
  }
  const sample = samples[id]
  if (!sample) throw new UsageError("not_configured", id === "meta" ? 'The "muse" command isn\'t installed on the server.' : "There is no key for it on the server.")
  return sample()
}
