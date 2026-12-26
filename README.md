# AI Glances

Home screen widgets that show how much of your AI subscriptions you have used, for Android ([`android/`](android)) and for iPhone and iPad ([`ios/`](ios/README.md)).

This page describes the Android app. The iOS app does the same; [its README](ios/README.md) says where iOS works differently.

- **Square:** one provider, as a number or a pie.
- **Bar:** one provider as a bar. Make it taller to see all of its limits.
- **List:** several providers, one bar each, in the order you choose. On Android, drag them when editing the widget. Default shows the provider name and usage above the bar. Compact puts the provider logo, bar, limit and time to reset on one line.

Each widget has its own theme (Material or Glass), background color, transparency, limit to show and refresh interval. The app is one screen where you connect your providers and add or edit widgets.

Widget bars can change from green to yellow, orange and red as usage rises, or use one fixed color per provider. On Android, pick provider colors when editing the widget.
Provider logos are monochrome by default, with a colored option for each widget.

The landing page at `aiglances.ramadas.net` is centralised with the other landing pages in [`ramadasnet/www`](https://github.com/ramadasnet/www), which deploys it to Cloudflare Workers.

## Connect your providers

The [companion server](companion/README.md) is the default way: a small program on the computer where you use your AI tools. It reads the usage of all thirteen providers, and the app gets everything with one request.

```bash
cd companion
npm install
npm start
```

No domain or VPN? Run `npm run relay` and choose "AI Glances relay" in the app. The computer encrypts the figures and uploads them to a [relay](relay/README.md) that can't read them. Uploading is off unless you turn it on. Every push to master that changes `relay/` deploys the relay to Cloudflare Workers.

Without a computer that is always on, you can give the app an API key for eight of the providers instead. A provider with a key in the app uses that key, also when a server is connected.

AI Glances shows only what a provider reports. It never estimates a percentage.

To try the app without a server or an account, tap "Set up the server" and type `demo` as the address. The app and its widgets then show made-up figures that change with every refresh, without using the network. "Leave demo" in the app removes them. A server you had connected comes back, and providers with your own key keep their real figures.

The server also shows the figures on a password-protected [homepage](companion/README.md#homepage) for your browser.

| Provider | Companion server | API key in the app | What it shows |
|---|---|---|---|
| Claude | Yes, through Claude Code | No: Anthropic doesn't let other apps use a Claude sign-in, and no API key can read plan limits. | 5-hour and weekly limits |
| ChatGPT | Yes, through Codex | No: OpenAI's sign-in for other apps doesn't include plan limits. | The limits of your plan, like 5-hour and weekly |
| Antigravity | Yes, through its CLI | No: Google's terms don't allow its sign-in in other apps, and there is no API key for the quota. | 5-hour and weekly limits for each group of models |
| Meta Muse Code | Yes, through its CLI | No: Meta's terms limit the subscription key to Muse Code itself. | 5-hour and weekly limits |
| GitHub Copilot | Yes, through the Copilot CLI or with a token | Yes, [official API](https://docs.github.com/en/rest/billing/usage). A token with "Plan: read". | Monthly limit and AI credits used. With a token, only for plans you pay for yourself, and a percentage once you enter your plan's allowance, which that API doesn't report. |
| OpenCode Go | Yes | Yes, [official API](https://opencode.ai/docs/go/) | 5-hour, weekly and monthly limits |
| DeepSeek | Yes | Yes, [official API](https://api-docs.deepseek.com/api/get-user-balance) | Balance. DeepSeek is pay as you go and has no limits to show. |
| Command Code | Yes | Yes, unofficial: the address its own command line app uses | 5-hour, weekly and monthly limits |
| Z.ai | Yes | Yes, unofficial: the address its own usage plugin uses | 5-hour and weekly limits, and others when your plan has them |
| Devin | Yes | Yes, unofficial: the address its own command line and desktop apps use. The [official API](https://docs.devin.ai/api-reference/v3/consumption/organizations-consumption-daily) is for Enterprise plans only. | Daily and weekly limits, and the balance of on-demand credits. Max has no daily limit, and Teams only has credits. |
| Capy | Yes | Yes, [official API](https://docs.capy.ai/api-reference/usage/get-usage-balance) | Credits, machine time and reviews used this month, and the balance. Figures are for the whole organization. |
| Grok Build | Yes, through the Grok Build CLI | No: no API key can read the plan's limits. | Weekly usage and spending against the monthly pay-as-you-go limit. |
| OpenRouter | Yes | Yes, [official API](https://openrouter.ai/docs/api/api-reference/api-keys/get-current-key) | Usage against daily, weekly, and monthly budgets that apply to the key, or monthly key spending when no limit is set. |

The app says the same on each provider's screen. Unofficial addresses can change or stop working at any time. The routes and terms were checked in December 2026.

## Your keys

Keys and the server's token are encrypted with a key that stays in Android's Keystore. They are left out of backups and device transfers, never logged, and sent only to their own provider or to your server. A relay code is never sent. Nothing goes to us unless you choose the relay, which gets only encrypted figures. See the [privacy policy](PRIVACY.md).

The app talks to providers over HTTPS only. For your own server it also accepts plain HTTP, but only at a private address: this device, a home network, or a VPN. Android can't limit plain HTTP to an address that you type in, so it is allowed in the app's network settings and the app itself checks the address before every request. [What plain HTTP means for you](companion/README.md#plain-http).

## Battery

- One background job serves all widgets, at the shortest interval among them (15 minutes to 6 hours). Android runs it together with other apps' work.
- Widgets that show the same provider share one request, and all providers from your server share one.
- The interval doubles while battery saver is on.
- Nothing runs when there are no widgets.
- The refresh button on a widget updates it right away.

## Build

You need JDK 21 and the Android SDK, with its path in `android/local.properties` (`sdk.dir=...`) or in `ANDROID_HOME`. The app runs on Android 12 and later.

```bash
cd android
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest    # unit tests
./gradlew :app:lintDebug
./gradlew :app:assembleRelease      # minified, unsigned
```

### Publish

Every push to master that changes `android/` goes to open testing on Google Play, and gets a tag like `android-v1.26.525-12` (version name and code). To publish to another track, start the "Publish to Google Play" workflow by hand.

Each published version also gets a [GitHub Release](https://github.com/ramadasnet/aiglances/releases) with an APK. It is signed with our upload key, and Google Play signs its version with another key, so uninstall the app before you switch from one to the other.

### Demo mode

The [demo](#connect-your-providers) is in every build. Debug builds can also run on sample accounts with fixed figures, which go through the code for real keys:

```bash
adb shell am start -n net.ramadas.aiglances/.DemoActivity
```

To leave it, clear the app's data.

It can also use a companion server with made-up figures. On an emulator, after `npm start -- --demo`:

```bash
adb shell am start -n net.ramadas.aiglances/.DemoActivity --es url http://10.0.2.2:8377 --es token <token>
```

### Screenshots

`./gradlew :app:connectedDebugAndroidTest` drives the demo on a device or emulator, places every widget on the home screen and saves screenshots. [`android-screenshots.sh`](.github/scripts/android-screenshots.sh) also starts a companion server for it. On GitHub Actions it only runs when you start the "Android screenshots" workflow by hand. Do that once for a pull request with visible changes, when its code is final. Other pull requests don't need it: their checks only compile this test.

## Add a provider

1. Add it to `ProviderId` in `data/Models.kt`.
2. Write a `UsageAdapter` in `providers/` that turns the provider's answer into a `UsageReport`, with tests for its response shapes.
3. Describe it in `providers/ProviderInfo.kt`, with an honest note about where the figures come from.
4. Do the same for [iOS](ios/README.md#add-a-provider).
5. Add it to the [companion server](companion/README.md#development) too.

## License

[AGPL v3](LICENSE)
