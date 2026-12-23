# AI Glances companion server

A small HTTP server for the computer where you use your AI tools. It reads the usage of all your providers and hands it to the [AI Glances app](../README.md) in one answer.

It needs [Node.js](https://nodejs.org) 22.18 or later, on Linux, macOS or WSL.

## Start it

```bash
cd companion
npm install
npm start
```

The first start writes `~/.config/ai-glances/config.json` with a random token. It listens on `127.0.0.1`, which only this computer can reach, so choose how your phone gets there:

- **Tailscale or another HTTPS proxy (recommended).** Works everywhere and is encrypted. Keep `host` as it is, run `tailscale serve --bg 8377`, and set `url` to the `https://…ts.net` address it prints.
- **Home network or VPN.** Set `host` to this computer's own address there, like `192.168.1.20`. See [Plain HTTP](#plain-http) first.

Then connect the phone:

```bash
npm run check   # reads every provider once and shows the result
npm run link    # shows the address, the token and a QR code
```

Scan the code with the phone's camera. If the camera only shows text, copy it and paste it into the app's Address field. You can also type the address and token.

## Providers

| Provider | How it is read | What you need |
|---|---|---|
| Claude | `claude -p "/usage"`, [documented](https://code.claude.com/docs/en/agent-sdk/typescript#sdkusagereport) | Claude Code 2.1.273 or later, signed in with a Claude plan |
| ChatGPT | `codex app-server`, [documented](https://learn.chatgpt.com/docs/app-server) | Codex, signed in with ChatGPT |
| Antigravity | `agy usage --json`, [documented](https://antigravity.google/docs/cli/commands/usage/) | Antigravity CLI 1.5.22 or later, signed in with Google |
| Meta Muse Code | `muse usage --json`, [documented](https://dev.meta.ai/docs/muse-code/subscriptions) without `--json` | Muse Code 1.4.13 or later, signed in |
| GitHub Copilot | [Official API](https://docs.github.com/en/rest/billing/usage) | A fine-grained token with "Plan: read" |
| OpenCode Go | [Official API](https://opencode.ai/docs/go/) | An API key |
| DeepSeek | [Official API](https://api-docs.deepseek.com/api/get-user-balance) | An API key |
| Command Code | Unofficial: the address its own command line app uses | An API key |
| Z.ai | Unofficial: the address its own usage plugin uses | An API key |
| Devin | Unofficial: the address its own command line and desktop apps use | A [personal access token](https://docs.devin.ai/api-reference/personal-access-tokens) from Settings > Devin API. It can do everything you can in Devin, so give it an expiration date. |
| Capy | [Official API](https://docs.capy.ai/api-reference/usage/get-usage-balance) | An [API key](https://capy.ai/settings/api). Best for a service user with the `read_only` role and access to all projects. |

- The first four appear by themselves when their command is installed for the user that runs the server. The server only runs the command. It never opens the tools' sign-in files.
- None of these requests uses a model, so checking your usage doesn't use any of it. A tool that is too old to have the command is not asked, because it could take the word as a prompt.
- Nothing is read until the app asks, and then at most every 5 minutes.

## Settings

`~/.config/ai-glances/config.json`. Restart the server after a change.

```json
{
  "host": "127.0.0.1",
  "port": 8377,
  "url": "https://my-computer.my-tailnet.ts.net",
  "token": "…",
  "cacheMinutes": 5,
  "providers": {
    "claude": { "command": "/opt/tools/claude" },
    "meta": false,
    "copilot": { "key": "…", "monthlyAllowance": 7000 },
    "opencode-go": { "key": "…" },
    "command-code": { "key": "…" },
    "deepseek": { "key": "…" },
    "zai": { "key": "…" },
    "devin": { "key": "…" },
    "capy": { "key": "…" }
  }
}
```

- `url`: the address the phone uses, when it isn't `http://host:port`.
- `command`: where a command is, when it isn't on the `PATH`, in `~/.local/bin`, `/usr/local/bin` or `/opt/homebrew/bin`.
- `false` turns a provider off.
- `monthlyAllowance`: your Copilot plan's AI credits. GitHub doesn't report them, and without them you see credits instead of a percentage.

Environment variables win over the file: `AIGLANCES_HOST`, `AIGLANCES_PORT`, `AIGLANCES_URL`, `AIGLANCES_TOKEN`, and a key for each provider, like `AIGLANCES_KEY_OPENCODE_GO`. `AIGLANCES_CONFIG_DIR` moves the folder.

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

## Security

- Every request needs the token. To replace it, change `token` in the config file and connect the app again.
- The config file is readable only by you. Keys and the token are never logged, and a provider's key is sent only to that provider.
- The server can't change anything: it answers two `GET` addresses and reads no input besides the token.
- Don't open its port to the internet.

### Plain HTTP

Plain HTTP isn't encrypted. Anyone who can watch the network can read the token and your usage figures. The token opens nothing else, so this is usually fine on a home network or VPN that you trust.

One case is easy to miss: on another Wi-Fi network, the phone still asks for the same address, like `192.168.1.20`. A device that has that address there receives the token. HTTPS avoids that, and so does a VPN address.

The app uses plain HTTP only for private addresses. For HTTPS the certificate has to be one Android trusts, like the ones from Tailscale or Let's Encrypt. A self-signed one doesn't work.

## API

`GET /v1/usage` with `Authorization: Bearer <token>`:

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

- All eleven providers are always there, in the same order. New ones are added at the end, and an app that doesn't know one leaves it out. One that fails doesn't affect the others.
- `window`: `5h`, `daily`, `weekly`, `monthly` or `balance`.
- `usedPercent`: from 0, or `null` when the provider reports no limit. `amount` then has what it does report, in a currency or `credits`, `used` or `left`.
- `scope`: what the limit covers when that isn't the whole plan, like a group of models.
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

Node.js runs the TypeScript files directly, so there is no build step. To add a provider, write a reader in `src/providers/`, add it to `src/providers/index.ts` and `PROVIDER_IDS`, and to `CompanionServer.kt` in the app.
