# AI Glances companion server

A small HTTP server for the computer where you use your AI tools. It reads the usage of all your providers and hands it to the [AI Glances app](../README.md) in one answer. It also shows it on a [homepage](#homepage) for your browser.

It needs [Node.js](https://nodejs.org) 22.18 or later, on Linux, macOS or WSL.

## Start it

```bash
cd companion
npm install
npm start
```

The first start writes `~/.config/ai-glances/config.json` with a random token for the app and a random password for the homepage. It listens on `127.0.0.1`, which only this computer can reach, so choose how your phone gets there:

- **Tailscale or another HTTPS proxy (recommended).** Works everywhere and is encrypted. Keep `host` as it is, run `tailscale serve --bg 8377`, and set `url` to the `https://…ts.net` address it prints.
- **Your own domain.** Put a reverse proxy with HTTPS in front, see [Reverse proxy](#reverse-proxy).
- **Home network or VPN.** Set `host` to this computer's own address there, like `192.168.1.20`. See [Plain HTTP](#plain-http) first.
- **The relay.** No domain, VPN or open port, see [Relay](#relay).

Then connect the phone:

```bash
npm run check   # reads every provider once and shows the result
npm run link    # shows the address, the token and a QR code
```

Scan the code with the phone's camera. If the camera only shows text, copy it and paste it into the app's Address field. You can also type the address and token.

## Relay

```bash
npm run relay       # turns uploading on and shows the relay code and a QR code
npm start           # restart it if it was running
npm run relay off   # turns it off and deletes the upload
```

Scan the code with the phone's camera, or choose "AI Glances relay" in the app and type the code. The server keeps working on its own address as before.

- The figures are encrypted on this computer with a key derived from the code. The [relay](../relay/README.md) can't read them. Anyone who has the code can.
- Figures are read as often as `cacheMinutes` says, and uploaded when they changed, or every 15 minutes so the app knows the computer is still there.
- The relay only passes data on. The widget's refresh button gets the latest upload and can't make this computer read the providers again.
- The app treats an upload older than an hour as a server that didn't answer, and keeps its last figures.
- `npm run relay off` also works while the server runs: it stops uploading without a restart.
- To replace the code, run `npm run relay off`, then `npm run relay`, and restart the server.
- `relay.url` in the config file points to a [relay of your own](../relay/README.md), if you run one.

## Homepage

Open the server's address in a browser, like `http://localhost:8377`, to see the same figures as bars. It is plain HTML and CSS, works on phones, and loads itself again every 5 minutes. Opening it doesn't ask the providers more often: it shares what was read for the app.

It asks for a password, which `npm run password` shows. To choose your own, set `password` in the config file to 12 characters or more and restart the server. With an empty `password`, the next start writes a new random one.

- A browser stays signed in for 30 days. "Sign out" or a restart of the server ends that, so a new password signs out every browser.
- After 10 wrong passwords an address has to wait 15 minutes. Browsers that have signed in before are counted on their own, so strangers can't lock you out of those. New browsers from outside also share a limit of 200. If someone uses that up, sign in from your home network, straight at the server.
- The password only opens the homepage, and the token only works for the app.

## Providers

| Provider | How it is read | What you need |
|---|---|---|
| Claude | `claude -p "/usage"`, [documented](https://code.claude.com/docs/en/agent-sdk/typescript#sdkusagereport) | Claude Code 2.1.273 or later, signed in with a Claude plan |
| ChatGPT | `codex app-server`, [documented](https://learn.chatgpt.com/docs/app-server) | Codex, signed in with ChatGPT |
| Antigravity | `agy usage --json`, [documented](https://antigravity.google/docs/cli/commands/usage/) | Antigravity CLI 1.5.22 or later, signed in with Google |
| Meta Muse Code | `muse usage --json`, [documented](https://dev.meta.ai/docs/muse-code/subscriptions) without `--json` | Muse Code 1.4.13 or later, signed in |
| GitHub Copilot | `account.getQuota` of the Copilot CLI, [documented](https://docs.github.com/en/copilot/how-tos/copilot-sdk/features/usage-and-billing) for the Copilot SDK but marked experimental. With a key: the [official API](https://docs.github.com/en/rest/billing/usage). | Copilot CLI 1.0.100 or later, signed in. Or a fine-grained token with "Plan: read". |
| OpenCode Go | [Official API](https://opencode.ai/docs/go/) | An API key |
| DeepSeek | [Official API](https://api-docs.deepseek.com/api/get-user-balance) | An API key |
| Command Code | Unofficial: the address its own command line app uses | An API key |
| Z.ai | Unofficial: the address its own usage plugin uses | An API key |
| Devin | Unofficial: the address its own command line and desktop apps use | A [personal access token](https://docs.devin.ai/api-reference/personal-access-tokens) from Settings > Devin API. It can do everything you can in Devin, so give it an expiration date. |
| Capy | [Official API](https://docs.capy.ai/api-reference/usage/get-usage-balance) | An [API key](https://capy.ai/settings/api). Best for a service user with the `read_only` role and access to all projects. |
| Grok Build | `grok usage --json`, documented in the guide that is installed with it, except for the JSON itself | The [Grok Build CLI](https://docs.grok.com/build/overview), 2.0.21 or later, signed in |
| OpenRouter | [Official API](https://openrouter.ai/docs/api/api-reference/api-keys/get-current-key) | An API key from the account or workspace whose budgets you want to see |

- The ones that are read with a command appear by themselves when it is installed for the user that runs the server. The server only runs the command. It never opens the tools' sign-in files.
- GitHub Copilot is read from the account that `copilot` itself uses, also when an organization pays for it. It looks for a token in `COPILOT_GITHUB_TOKEN`, `GH_TOKEN` and `GITHUB_TOKEN`, then for its own sign-in, then for the one of the GitHub CLI. It reuses its last reading for about 5 minutes, so the figure can be that much older than `readAt`.
- A Copilot `key` in the settings is used instead of the command. That API leaves out plans an organization pays for and doesn't report the allowance, so remove the key to get the percentage from the command.
- None of these requests uses a model, so checking your usage doesn't use any of it. A tool that is too old to have the command is not asked, because it could take the word as a prompt.
- Nothing is read until the app or the homepage asks, and then at most every 5 minutes.

## Settings

`~/.config/ai-glances/config.json`. Restart the server after a change.

```json
{
  "host": "127.0.0.1",
  "port": 8377,
  "url": "https://my-computer.my-tailnet.ts.net",
  "token": "…",
  "password": "…",
  "cacheMinutes": 5,
  "providers": {
    "claude": { "command": "/opt/tools/claude" },
    "meta": false,
    "copilot": { "key": "…", "monthlyAllowance": 7000 },
    "opencode-go": { "key": "…" },
    "command-code": { "key": "…" },
    "deepseek": { "key": "…" },
    "openrouter": { "key": "…" },
    "zai": { "key": "…" },
    "devin": { "key": "…" },
    "capy": { "key": "…" }
  }
}
```

- `relay`: written by `npm run relay`, see [Relay](#relay). Without it, nothing is uploaded.
- `url`: the address the phone and your browser use, when it isn't `http://host:port`.
- `password`: opens the [homepage](#homepage). 12 to 200 characters.
- `command`: where a command is, when it isn't on the `PATH`, in `~/.local/bin`, `/usr/local/bin` or `/opt/homebrew/bin`.
- `false` turns a provider off.
- `monthlyAllowance`: your Copilot plan's AI credits, only for reading it with a `key`. GitHub's API doesn't report them, and without them you see credits instead of a percentage.

Environment variables win over the file: `AIGLANCES_HOST`, `AIGLANCES_PORT`, `AIGLANCES_URL`, `AIGLANCES_TOKEN`, `AIGLANCES_PASSWORD`, and a key for each provider, like `AIGLANCES_KEY_OPENCODE_GO`. `AIGLANCES_CONFIG_DIR` moves the folder.

## Keep it running

On Linux, [`examples/ai-glances.service`](examples/ai-glances.service) is a systemd user service. Check its paths, then:

```bash
mkdir -p ~/.config/systemd/user
cp examples/ai-glances.service ~/.config/systemd/user/
systemctl --user daemon-reload
systemctl --user enable --now ai-glances
loginctl enable-linger   # keeps it running when you are signed out
```

It has to run as the user who is signed in to Claude Code, Codex and the others.

## Reverse proxy

To reach the server at your own domain, a reverse proxy takes care of HTTPS and passes requests on over your home network. Set `host` to this computer's address there and `url` to the public address:

```json
{
  "host": "192.168.1.20",
  "url": "https://usage.example.com"
}
```

With [Caddy](https://caddyserver.com), on this computer or another one:

```
usage.example.com {
    reverse_proxy 192.168.1.20:8377
}
```

- The server believes `X-Forwarded-For` and `X-Forwarded-Proto` only from a private address. Caddy and `tailscale serve` set both by themselves. Another proxy has to add the client's address at the end of `X-Forwarded-For`, or replace it, and pass on the `Host` header or set `X-Forwarded-Proto`.
- With Cloudflare in front of Caddy, all visitors seem to come from a few Cloudflare addresses. Pass on the real one, so that a stranger can only use up their own tries, and let only Cloudflare reach Caddy, because anyone else could make up this header:

  ```
  usage.example.com {
      reverse_proxy 192.168.1.20:8377 {
          header_up X-Forwarded-For {header.CF-Connecting-IP}
      }
  }
  ```

- Let only the proxy reach the server's port, with a firewall. The way from the proxy to the server is [plain HTTP](#plain-http).
- The login page doesn't say which providers you use, and asks search engines not to list it. The app's address, `/v1/usage`, still needs the token. `/health` is open to anyone and only says that the server runs.

## Security

- The app needs the token and the homepage needs the password. To replace the token, change `token` in the config file and connect the app again.
- The config file is readable only by you. Keys, the token and the password are never logged, and a provider's key is sent only to that provider.
- The server can't change anything: it only answers with usage, and signs browsers in and out.
- The homepage has no scripts, and tells browsers not to run any, not to show it inside other pages and not to keep a copy.
- Don't open its port to the internet. Put a proxy with HTTPS in front.

### Plain HTTP

Plain HTTP isn't encrypted. Anyone who can watch the network can read the token, the password and your usage figures. They open nothing else, so this is usually fine on a home network or VPN that you trust.

One case is easy to miss: on another Wi-Fi network, the phone still asks for the same address, like `192.168.1.20`. A device that has that address there receives the token. HTTPS avoids that, and so does a VPN address.

The app uses plain HTTP only for private addresses. For HTTPS the certificate has to be one the phone trusts, like the ones from Tailscale or Let's Encrypt. A self-signed one doesn't work.

## API

The server reads providers at startup, then every `cacheMinutes` (5 by default).
`GET /v1/usage` waits up to 10 seconds for the initial readings. After startup it returns the latest cached figures without waiting for providers.
Use `GET /v1/usage?refresh=1` to ask for a fresh read, as the widget's refresh button does. Providers that asked for a rate-limit pause are left alone until it ends.
Both requests require `Authorization: Bearer <token>` and return the same response shape:

```json
{
  "version": 1,
  "generatedAt": "2026-12-23T12:00:00.000Z",
  "providers": [
    {
      "id": "claude",
      "name": "Claude",
      "readAt": "2026-12-23T11:58:00.000Z",
      "limits": [
        {
          "window": "5h",
          "usedPercent": 42,
          "amount": null,
          "resetsAt": "2026-12-23T14:10:00.000Z",
          "scope": null,
          "toolsOnly": false
        }
      ],
      "error": null
    },
    {
      "id": "deepseek",
      "name": "DeepSeek",
      "readAt": "2026-12-23T11:58:00.000Z",
      "limits": [
        {
          "window": "balance",
          "usedPercent": null,
          "amount": { "value": 12.4, "unit": "USD", "kind": "left" },
          "resetsAt": null,
          "scope": null,
          "toolsOnly": false
        }
      ],
      "error": null
    },
    {
      "id": "zai",
      "name": "Z.ai",
      "readAt": null,
      "limits": [],
      "error": { "code": "sign_in", "message": "The key was rejected. Set a new one on the server." }
    }
  ]
}
```

- All thirteen providers are always there, in the same order. New ones are added at the end, and an app that doesn't know one leaves it out. One that fails doesn't affect the others.
- `window`: `5h`, `daily`, `weekly`, `monthly` or `balance`.
- `usedPercent`: from 0, or `null` when the provider reports no limit. `amount` then has what it does report, in a currency or `credits`, `used` or `left`. Some providers report both.
- `scope`: what the limit covers when that isn't the whole plan, like a group of models or what you pay for on top of it.
- `toolsOnly`: a separate allowance for tools.
- `readAt`: when the limits were read. After a failure the last ones stay, and `error` says why they are old.
- `error.code`: `not_configured`, `sign_in`, `no_access`, `outdated`, `rate_limited`, `unavailable` or `unreadable`.
- New fields can appear in version 1. A change that would break the app gets a new version and address.

A wrong token gets `401`. `GET /health` answers `{"status":"ok"}` without a token.

## Development

```bash
npm test                # fixtures only, no account needed
npm run typecheck
npm start -- --demo     # made-up figures, for trying the app
```

The demo uploads its figures only to a relay on this computer, so they never replace your real ones on a phone.

Node.js runs the TypeScript files directly, so there is no build step. To add a provider, write a reader in `src/providers/`, add it to `src/providers/index.ts` and `PROVIDER_IDS`, and to `CompanionServer.kt` and `CompanionServer.swift` in the apps.
