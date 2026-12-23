import { createHash } from "node:crypto"
import { readFileSync } from "node:fs"
import type { Limit, ProviderId, ProviderUsage, UsageResponse } from "./types.ts"

const MINUTE = 60_000
/** The same levels as in the app. */
const HIGH = 80
const CRITICAL = 95

const read = (name: string) => readFileSync(new URL(`../web/${name}`, import.meta.url))
const style = read("style.css").toString()

/** Files anyone may read, because the login page needs them. */
export const FILES: Record<string, { type: string; body: Buffer }> = {
  "/favicon.svg": { type: "image/svg+xml", body: read("favicon.svg") },
  "/planet.png": { type: "image/png", body: read("planet.png") },
  "/stars.png": { type: "image/png", body: read("stars.png") },
  "/fonts/geist.woff2": { type: "font/woff2", body: read("fonts/geist.woff2") },
  "/fonts/geist-mono.woff2": { type: "font/woff2", body: read("fonts/geist-mono.woff2") },
}

/** No scripts, nothing from elsewhere, and no style but ours. */
export const CONTENT_SECURITY_POLICY = [
  "default-src 'none'",
  `style-src 'sha256-${createHash("sha256").update(style).digest("base64")}'`,
  "font-src 'self'",
  "img-src 'self'",
  "form-action 'self'",
  "base-uri 'none'",
  "frame-ancestors 'none'",
].join("; ")

class Html {
  readonly text: string
  constructor(text: string) {
    this.text = text
  }
}
type Content = Html | Html[] | string | number | null

/** Escapes everything that isn't HTML from this function itself, so no provider's text can become markup. */
function html(parts: TemplateStringsArray, ...values: Content[]): Html {
  return new Html(parts.reduce((text, part, index) => text + render(values[index - 1] ?? null) + part))
}

function render(value: Content): string {
  if (value === null) return ""
  if (value instanceof Html) return value.text
  if (Array.isArray(value)) return value.map(({ text }) => text).join("")
  return String(value).replace(/[&<>"']/g, (character) => `&#${character.charCodeAt(0)};`)
}

const MARK = html`<img src="favicon.svg" width="28" height="28" alt="">`

function layout(kind: string, title: string, refreshSeconds: number | null, body: Html): string {
  return html`<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<meta name="color-scheme" content="dark light">
<meta name="theme-color" content="#000000" media="(prefers-color-scheme: dark)">
<meta name="theme-color" content="#f3f7fc" media="(prefers-color-scheme: light)">
<meta name="robots" content="noindex, nofollow">
${refreshSeconds === null ? null : html`<meta http-equiv="refresh" content="${refreshSeconds}">
`}<title>${title}</title>
<link rel="icon" href="favicon.svg" type="image/svg+xml">
<style>${new Html(style)}</style>
</head>
<body class="${kind}">
<div class="sky" aria-hidden="true"><i class="planet"></i><i class="stars"></i></div>
${body}
</body>
</html>
`.text
}

/** Says nothing about what is behind it: anyone can see this page. */
export const loginPage = (error: string | null = null): string =>
  layout("login", "AI Glances", null, html`<main>
<form class="panel" method="post" action="login">
<h1>${MARK}AI Glances</h1>
<input name="username" autocomplete="username" value="AI Glances" readonly hidden>
<label for="password">Password</label>
<input id="password" name="password" type="password" autocomplete="current-password" maxlength="200" required autofocus${error === null ? null : html` aria-invalid="true" aria-describedby="error"`}>
${error === null ? null : html`<p class="error" id="error" role="alert">${error}</p>
`}<button>Sign in</button>
</form>
</main>`)

/** The usage of every provider that is set up. Times are relative, because the server doesn't know the reader's time zone. */
export function homePage({ generatedAt, providers }: UsageResponse, cacheMinutes: number, reading: ProviderId[] = []): string {
  const now = Date.parse(generatedAt)
  const isSetUp = ({ error }: ProviderUsage) => error?.code !== "not_configured"
  const shown = providers.filter(isSetUp)
  const others = providers.filter((provider) => !isSetUp(provider)).map(({ name }) => name)
  return layout("home", "AI usage · AI Glances", reading.length > 0 ? 5 : cacheMinutes * 60, html`<header class="top">
<p class="brand">${MARK}AI Glances</p>
<form method="post" action="logout"><button class="quiet">Sign out</button></form>
</header>
<main>
<div class="intro">
<h1>AI usage</h1>
${headline(shown, now)}
</div>
${shown.length > 0
    ? html`<ul class="providers">${shown.map((provider) => providerRow(provider, now, reading.includes(provider.id)))}</ul>`
    : html`<p class="panel empty">Nothing is set up yet. Sign in to a command line tool on the server, or add an API key to its settings. The README lists both for every provider.</p>`}
</main>
<footer class="bar">
<p class="caption">${reading.length > 0 ? "Reading new figures" : `Updates every ${cacheMinutes === 1 ? "minute" : `${cacheMinutes} minutes`}`}</p>
${others.length > 0 && shown.length > 0 ? html`<p class="others">Not set up: ${others.join(", ")}</p>` : null}
</footer>`)
}

/** The one limit to look at first. Old figures don't count. */
function headline(providers: ProviderUsage[], now: number): Html | null {
  const [top] = providers
    .flatMap(({ name, limits, error }) => (error ? [] : limits.map((limit) => ({ name, limit, used: limit.usedPercent ?? -1 }))))
    .filter(({ limit, used }) => used >= 0 && !limit.toolsOnly)
    .sort((a, b) => b.used - a.used)
  if (!top) return null
  const { window, scope } = top.limit
  const reset = resetText(top.limit, now)
  return html`<p class="lede"><strong>${top.name}</strong> has used the most: ${percent(top.used)} of its <span>${WINDOWS[window].toLowerCase()} limit</span>${scope && ` for ${scope}`}.${reset && ` ${reset}.`}</p>`
}

function providerRow({ name, readAt, limits, error }: ProviderUsage, now: number, reading: boolean): Html {
  // The first reading isn't there yet, which is no failure.
  if (reading && readAt === null) error = null
  const old = error !== null && limits.length > 0
  const worst = Math.max(...limits.map(({ usedPercent }) => usedPercent ?? 0), 0)
  return html`<li class="provider ${error ? "failed" : level(worst)}${old ? " old" : null}">
<div class="who">
<h2>${name}</h2>
${readAt === null ? null : html`<p class="caption">${old ? "Old, read" : "Read"} ${time(readAt, now, "ago")}</p>`}
</div>
<div class="figures">
${error ? html`<p class="error">${error.message}</p>` : null}
${limits.length > 0 ? html`<ul class="limits">${limits.map((limit) => limitItem(limit, now))}</ul>` : null}
${!error && limits.length === 0 ? html`<p class="none">${reading ? "Reading it for the first time" : "No limits reported"}</p>` : null}
</div>
</li>
`
}

function limitItem(limit: Limit, now: number): Html {
  const { usedPercent, amount, resetsAt } = limit
  const status = usedPercent === null ? null : { normal: null, high: "High", critical: usedPercent >= 100 ? "Limit reached" : "Almost used up" }[level(usedPercent)]
  const notes = [
    status && html`<strong>${status}</strong>`,
    usedPercent !== null && amount && html`${money(amount)} ${amount.kind}`,
    resetText(limit, now) && html`<time datetime="${resetsAt}">${resetText(limit, now)}</time>`,
  ].filter((note) => note instanceof Html)
  return html`<li class="limit ${usedPercent === null ? "amount" : level(usedPercent)}">
<p class="figure"><span class="label">${label(limit)}</span> <span class="value">${usedPercent !== null ? percent(usedPercent) : amount ? money(amount) : "Unknown"} <small>${usedPercent !== null ? "used" : (amount?.kind ?? null)}</small></span></p>
${usedPercent === null ? null : html`<progress max="100" value="${Math.min(Math.max(usedPercent, 0), 100)}" aria-hidden="true"></progress>`}
${notes.length > 0 ? html`<p class="notes">${notes.map((note) => html`<span>${note}</span> `)}</p>` : null}
</li>`
}

const level = (used: number) => (used >= CRITICAL ? "critical" : used >= HIGH ? "high" : "normal")
const percent = (used: number) => `${Math.round(used)}%`

const WINDOWS = { "5h": "5-hour", daily: "Daily", weekly: "Weekly", monthly: "Monthly", balance: "Balance" }
const label = ({ window, scope, toolsOnly }: Limit) => [scope, toolsOnly ? "Tools" : null, WINDOWS[window]].filter(Boolean).join(" · ")

/** Units come from providers, and only a known form of them is a currency. */
function money({ value, unit }: NonNullable<Limit["amount"]>): string {
  if (/^[A-Z]{3}$/.test(unit)) return new Intl.NumberFormat("en", { style: "currency", currency: unit }).format(value)
  return `${new Intl.NumberFormat("en", { maximumFractionDigits: 2 }).format(value)} ${unit}`
}

function resetText({ resetsAt }: Limit, now: number): string | null {
  if (resetsAt === null) return null
  const left = Date.parse(resetsAt) - now
  return left > 0 ? `Resets in ${duration(left)}` : "Has reset since"
}

const time = (at: string, now: number, suffix: string) => html`<time datetime="${at}">${now - Date.parse(at) < MINUTE ? "just now" : `${duration(now - Date.parse(at))} ${suffix}`}</time>`

/** The two largest units, like "2 h 5 min". */
function duration(ms: number): string {
  const minutes = Math.max(1, Math.round(ms / MINUTE))
  const [days, hours, rest] = [Math.floor(minutes / 1440), Math.floor(minutes / 60) % 24, minutes % 60]
  const parts = days > 0 ? [[days, "d"], [hours, "h"]] : [[hours, "h"], [rest, "min"]]
  return parts.filter(([count]) => count).map((part) => part.join(" ")).join(" ")
}
