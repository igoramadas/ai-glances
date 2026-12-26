import { createRun } from "./command.ts"
import { configFolder, ConfigError, loadConfig, readRelay, saveRelay, type Config } from "./config.ts"
import { readDemo } from "./demo.ts"
import { httpUrl, isLoopback, isPrivate, localAddresses } from "./network.ts"
import { canUpload, forget, newRelayCode, RelayPusher } from "./relay.ts"
import { createUsageServer } from "./server.ts"
import type { Limit } from "./types.ts"
import { createRead, Usage } from "./usage.ts"

const HELP = `Usage: node src/main.ts [command]

  (none)    Start the server
  --demo    Start the server with made-up figures
  link      Show the address and token for the app, with a QR code
  relay     Upload your figures, encrypted, to the relay, and show the code for the app
  relay off Stop uploading and remove them from the relay
  password  Show the homepage's password
  check     Read every provider once and show the result
`

const folder = configFolder()
const createUsage = (config: Config) => new Usage(createRead(config, createRun(folder), fetch), config.cacheMinutes)

function serve(config: Config, demo: boolean): void {
  const usage = demo ? new Usage(readDemo, config.cacheMinutes) : createUsage(config)
  const server = createUsageServer(config, usage)
  const relay = config.relay && canUpload(config.relay, demo) ? config.relay : null
  const pusher = relay && new RelayPusher(relay, () => readRelay(folder), usage, fetch)
  server.on("error", (error: NodeJS.ErrnoException) => {
    console.error(`Can't listen on ${httpUrl(config.host, config.port)}: ${error.code}`)
    process.exit(1)
  })
  server.listen(config.port, config.host, () => {
    usage.start()
    pusher?.start()
    console.log(`Listening on ${httpUrl(config.host, config.port)}${demo ? " with made-up figures" : ""}. "npm run link" connects the app.`)
    if (relay) console.log(`Uploading encrypted figures to ${relay.url}. "npm run relay" shows the code.`)
    else if (config.relay) console.log("The demo's figures aren't uploaded: the relay isn't on this computer.")
    if (config.password) console.log('The homepage is there too. "npm run password" shows its password.')
    else console.warn(`The homepage is off: a password can't be saved in ${folder}. Set AIGLANCES_PASSWORD instead.`)
    if (!isLoopback(config.host) && !isPrivate(config.host)) {
      console.warn("Warning: this address may be reachable from the internet, and HTTP is not encrypted. See the README.")
    }
  })
  for (const signal of ["SIGINT", "SIGTERM"] as const) {
    process.once(signal, () => {
      usage.stop()
      pusher?.stop()
      server.close(() => process.exit(0))
      server.closeAllConnections()
    })
  }
}

/** Where others reach the server. */
function address(config: Config): string {
  const everywhere = config.host === "0.0.0.0" || config.host === "::"
  return config.url ?? httpUrl(everywhere ? (localAddresses()[0] ?? config.host) : config.host, config.port)
}

/** The only place that shows the token, because someone at the terminal asked for it. */
async function link(config: Config): Promise<void> {
  const url = address(config)
  await showCode(url, config.token)
  console.log(`\nAddress  ${url}\nToken    ${config.token}\n`)
  console.log("Scan the code with the phone's camera, or type both into AI Glances. Anyone with the token can read your usage.")
  if (isLoopback(new URL(url).hostname)) {
    console.warn(`\nA phone can't reach ${url}. Set "host" or "url" in ${folder}/config.json first, see the README.`)
  }
}

async function showCode(url: string, token: string): Promise<void> {
  const { renderUnicodeCompact } = await import("uqr")
  const code = renderUnicodeCompact(`aiglances://server?${new URLSearchParams({ url, token })}`, { border: 2 })
  // White on black, whatever the terminal's colors: some cameras can't read an inverted code.
  console.log(code.split("\n").map((line) => `\x1b[97;40m${line}\x1b[0m`).join("\n"))
}

/** Turns uploading on, with a new code the first time, and shows what the app needs. */
async function relay(config: Config): Promise<void> {
  let settings = config.relay
  if (!settings) {
    await saveRelay(folder, { code: newRelayCode() })
    settings = (await loadConfig(folder)).relay!
    console.log("The relay is on. Restart the server if it is running.\n")
  }
  await showCode(settings.url, settings.code)
  console.log(`\nRelay       ${settings.url}\nRelay code  ${settings.code}\n`)
  console.log("Scan the code with the phone's camera, or choose the relay in AI Glances and type the code.")
  console.log("Anyone with the code can read your usage.")
}

async function relayOff(config: Config): Promise<void> {
  if (!config.relay) return console.log("The relay is already off.")
  // In this order: a running server that uploads in between sees that the setting is gone and deletes its upload itself.
  await saveRelay(folder, null)
  const forgotten = await forget(config.relay, fetch)
  console.log(`The relay is off. ${forgotten ? "Its copy of your figures is deleted." : "Its copy of your figures expires within a day."}`)
  console.log("A running server stops uploading by itself.")
}

/** The only place that shows the password. */
function password(config: Config): void {
  if (!config.password) throw new ConfigError(`A password can't be saved in ${folder}. Set AIGLANCES_PASSWORD instead.`)
  console.log(`Homepage  ${address(config)}\nPassword  ${config.password}\n`)
  console.log(`To change it, set "password" in ${folder}/config.json and restart the server. That signs out every browser.`)
}

async function check(config: Config): Promise<void> {
  const { providers } = await createUsage(config).get(undefined, true)
  for (const { name, limits, error } of providers) {
    console.log(`${name.padEnd(16)}${error ? `${error.code}: ${error.message}` : limits.map(summary).join(", ")}`)
  }
  // A slow command may still be running.
  process.exit(0)
}

function summary({ window, usedPercent, amount, scope, toolsOnly }: Limit): string {
  const figure = usedPercent !== null ? `${Math.round(usedPercent)}%` : `${amount?.value} ${amount?.unit} ${amount?.kind}`
  return [scope, toolsOnly ? "tools" : null, window, figure].filter(Boolean).join(" ")
}

const [command, ...rest] = process.argv.slice(2)
try {
  const off = command === "relay" && rest.length === 1 && rest[0] === "off"
  if ((rest.length > 0 && !off) || (command && !["--demo", "link", "relay", "password", "check"].includes(command))) {
    console.log(HELP)
    process.exitCode = command === "--help" ? 0 : 1
  } else {
    const config = await loadConfig(folder)
    if (command === "link") await link(config)
    else if (command === "relay") await (off ? relayOff(config) : relay(config))
    else if (command === "password") password(config)
    else if (command === "check") await check(config)
    else serve(config, command === "--demo")
  }
} catch (error) {
  if (!(error instanceof ConfigError)) throw error
  console.error(error.message)
  process.exitCode = 1
}
