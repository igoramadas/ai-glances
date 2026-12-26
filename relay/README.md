# AI Glances relay

A Cloudflare Worker that passes usage figures from the [companion server](../companion/README.md) to the app, for people without a domain or VPN. It runs at `relay.aiglances.ramadas.net`.

It only ever has ciphertext. The computer and the phone share a relay code, and each derives two values from it with HKDF-SHA256: a token that the relay sees, and an AES-256-GCM key that it never gets. The relay stores the latest upload in a Durable Object named after the token's hash. It has no accounts, logs or database, and deletes an upload a day after the last one.

## API

All `/v1/usage` requests need `Authorization: Bearer <token>`, where the token is 43 base64url characters.

| Request | Answer |
|---|---|
| `PUT /v1/usage` with base64url text, at most 32 KB | `204` |
| `GET /v1/usage` | `{"version":1,"age":<seconds since upload>,"data":"…"}`, or `404` |
| `DELETE /v1/usage` | `204` |
| `GET /health` | `{"status":"ok"}` |

`data` is base64url of a 12 byte nonce, the ciphertext and the 16 byte tag, with `ai-glances-relay-v1` as additional data. Inside is the JSON of the companion server's `/v1/usage`. Each address can make 120 requests a minute.

## Deploy

Every push to master that changes `relay/` deploys it to Cloudflare Workers. To deploy the current master by hand, start the "Deploy Relay" workflow.

The `ramadas.net` zone has to be on the same Cloudflare account. The free plan is enough to start: it includes 100,000 requests a day, and a computer makes about 100 to 300 uploads a day, plus what the phone asks. After that, the paid plan starts at $5 a month.

```bash
cd relay
npm install
npx wrangler login
npm run deploy
```

## Development

```bash
npm test
npm run typecheck
npm run dev          # http://localhost:8787
```

To try it with made-up figures, set `relay.url` to `http://localhost:8787` in the companion's config, after `npm run relay`, then `npm start -- --demo`. The demo uploads only to a relay on the same computer (`localhost`, `127.0.0.1` or `[::1]`).
