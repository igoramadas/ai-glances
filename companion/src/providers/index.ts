import type { Run } from "../command.ts"
import type { Fetch } from "../http.ts"
import type { Limit, ProviderId } from "../types.ts"
import { readAntigravity } from "./antigravity.ts"
import { readCapy } from "./capy.ts"
import { readChatGpt } from "./chatgpt.ts"
import { readClaude } from "./claude.ts"
import { readCommandCode } from "./command-code.ts"
import { readCopilot, readCopilotApi } from "./copilot.ts"
import { readDeepSeek } from "./deepseek.ts"
import { readDevin } from "./devin.ts"
import { readGrok } from "./grok.ts"
import { readMeta } from "./meta.ts"
import { readOpenCodeGo } from "./opencode-go.ts"
import { readOpenRouter } from "./openrouter.ts"
import { readZai } from "./zai.ts"

export interface ApiSettings {
  key: string
  monthlyAllowance: number | null
}

/** Reads usage with the provider's own command line tool at [file], signed in on this computer. */
export type CommandReader = (run: Run, file: string) => Promise<Limit[]>
export type ApiReader = (fetch: Fetch, settings: ApiSettings, now: Date) => Promise<Limit[]>

/** With [readKey], a key in the settings is used instead of the command. */
export type Provider = { name: string } & (
  | { command: string; read: CommandReader; readKey?: ApiReader }
  | { command: null; read: ApiReader }
)

export const PROVIDERS: Record<ProviderId, Provider> = {
  claude: { name: "Claude", command: "claude", read: readClaude },
  chatgpt: { name: "ChatGPT", command: "codex", read: readChatGpt },
  antigravity: { name: "Antigravity", command: "agy", read: readAntigravity },
  meta: { name: "Meta Muse Code", command: "muse", read: readMeta },
  copilot: { name: "GitHub Copilot", command: "copilot", read: readCopilot, readKey: readCopilotApi },
  "opencode-go": { name: "OpenCode Go", command: null, read: readOpenCodeGo },
  "command-code": { name: "Command Code", command: null, read: readCommandCode },
  deepseek: { name: "DeepSeek", command: null, read: readDeepSeek },
  zai: { name: "Z.ai", command: null, read: readZai },
  devin: { name: "Devin", command: null, read: readDevin },
  capy: { name: "Capy", command: null, read: readCapy },
  grok: { name: "Grok Build", command: "grok", read: readGrok },
  openrouter: { name: "OpenRouter", command: null, read: readOpenRouter },
}
