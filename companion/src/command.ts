import { spawn } from "node:child_process"
import { constants } from "node:fs"
import { access, stat } from "node:fs/promises"
import { homedir } from "node:os"
import { delimiter, isAbsolute, join } from "node:path"
import { UsageError } from "./types.ts"

const TIMEOUT_MS = 20_000
const MAX_OUTPUT = 1_000_000

export interface CommandResult {
  code: number | null
  stdout: string
  stderr: string
}

export interface RunOptions {
  /** Written to the command's input, which is then closed unless [until] is set. */
  input?: string
  /** Ends the command once this says its output is complete, for one that would wait for more input. */
  until?: (stdout: string) => boolean
}

export type Run = (file: string, args: readonly string[], options?: RunOptions) => Promise<CommandResult>

/**
 * Runs commands in [cwd], a folder only this user can write to, so that no project settings are picked up. There is no
 * shell in between. The server's own settings, which can hold keys, are left out of the environment.
 */
export const createRun = (cwd: string, timeoutMs = TIMEOUT_MS): Run => (file, args, { input = "", until } = {}) =>
  new Promise((resolve, reject) => {
    const env = Object.fromEntries(Object.entries(process.env).filter(([name]) => !name.startsWith("AIGLANCES_")))
    // Its own process group, so that whatever the command started ends with it.
    const child = spawn(file, args, { cwd, env: { ...env, NO_COLOR: "1" }, detached: true, stdio: "pipe" })
    let stdout = ""
    let stderr = ""
    let failure: UsageError | null = null
    // The answer is complete, so nothing that happens until the command has ended can fail it.
    let done = false

    const kill = () => {
      try {
        if (child.pid) process.kill(-child.pid, "SIGKILL")
      } catch {
        // Already gone.
      }
    }
    const fail = (message: string) => {
      if (done) return
      failure ??= new UsageError("unavailable", message)
      kill()
    }
    const timer = setTimeout(() => fail("The command on the server didn't finish in time."), timeoutMs)

    child.stdout.setEncoding("utf8").on("data", (chunk: string) => {
      if (done || failure) return
      stdout += chunk
      if (stdout.length > MAX_OUTPUT) {
        fail("The command on the server printed too much.")
      } else if (until) {
        try {
          if (until(stdout)) {
            done = true
            clearTimeout(timer)
            kill()
          }
        } catch (error) {
          failure ??= error instanceof UsageError ? error : new UsageError("unavailable", "The command on the server couldn't be read.")
          kill()
        }
      }
    })
    child.stderr.setEncoding("utf8").on("data", (chunk: string) => {
      if (stderr.length < MAX_OUTPUT) stderr += chunk
    })
    // It may exit without reading its input.
    child.stdin.on("error", () => {})
    if (until) child.stdin.write(input)
    else child.stdin.end(input)

    child.on("error", () => {
      clearTimeout(timer)
      reject(new UsageError("unavailable", "The command on the server didn't start."))
    })
    child.on("close", (code) => {
      clearTimeout(timer)
      if (failure) reject(failure)
      else resolve({ code, stdout, stderr })
    })
  })

/** Services start with a short PATH, so the usual places for command line tools are searched too. */
export async function findCommand(name: string, path = process.env.PATH ?? ""): Promise<string | null> {
  const folders = isAbsolute(name)
    ? [""]
    : [...path.split(delimiter).filter(isAbsolute), join(homedir(), ".local/bin"), "/usr/local/bin", "/opt/homebrew/bin"]
  for (const folder of folders) {
    const file = folder ? join(folder, name) : name
    try {
      await access(file, constants.X_OK)
      if ((await stat(file)).isFile()) return file
    } catch {
      // Try the next one.
    }
  }
  return null
}

const supported = new Set<string>()

/**
 * Checks that the command knows [subcommand] before it is used. Some of these tools take an unknown word as a prompt for
 * the model, which would spend quota.
 */
export async function requireSubcommand(run: Run, file: string, subcommand: string, product: string): Promise<void> {
  const id = `${file} ${subcommand}`
  if (supported.has(id)) return
  const { stdout, stderr } = await run(file, ["--help"])
  // Antigravity prints its help as an error output.
  if (!new RegExp(`^\\s+${subcommand}\\b`, "m").test(stdout + stderr)) throw outdated(product)
  supported.add(id)
}

export const outdated = (product: string) =>
  new UsageError("outdated", `${product} on the server is too old to report usage. Update it.`)
export const signedOut = (product: string) =>
  new UsageError("sign_in", `${product} is signed out on the server. Sign in there.`)
