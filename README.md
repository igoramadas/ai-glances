# AI Glances

Home screen widgets that show how much of your AI subscriptions you have used. Android comes first, in [`android/`](android). iOS will follow.

- **Square:** one provider, as a number or a pie.
- **Bar:** one provider as a bar. Make it taller to see all of its limits.
- **List:** several providers, one bar each.

Each widget has its own theme (Material or Glass), background color, transparency, limit to show and refresh interval. The app is one screen where you connect providers and add or edit widgets.

## Providers

AI Glances shows only what a provider reports. It never estimates a percentage.

| Provider | How it connects | What it shows |
|---|---|---|
| GitHub Copilot | GitHub token with "Plan: read", [official API](https://docs.github.com/en/rest/billing/usage) | AI credits used this month. A percentage once you enter your plan's allowance, which GitHub doesn't report. Only for plans you pay for yourself. |
| OpenCode Go | API key, [official API](https://opencode.ai/docs/go/) | 5-hour, weekly and monthly limits |
| DeepSeek | API key, [official API](https://api-docs.deepseek.com/api/get-user-balance) | Balance. DeepSeek is pay as you go and has no limits to show. |
| Command Code | API key, unofficial: the address its own command line app uses | 5-hour, weekly and monthly limits |
| Z.ai | API key, unofficial: the address its own usage plugin uses | 5-hour and weekly limits, and others when your plan has them |
| Claude | Not possible yet | Anthropic doesn't let other apps use a Claude sign-in, and no API key can read plan limits. |
| ChatGPT | Not possible yet | OpenAI's sign-in for other apps doesn't include plan limits. |
| Antigravity | Not possible yet | Google's terms don't allow its sign-in in other apps, and there is no API key for the quota. |
| Meta Muse Code | Not possible yet | Meta's terms limit the subscription key to Muse Code itself. |

The app says the same on each provider's screen. Unofficial addresses can change or stop working at any time. The routes and terms were checked in December 2026.

## Your keys

Keys are encrypted with a key that stays in Android's Keystore. They are left out of backups and device transfers, never logged, and sent only to their own provider. There is no AI Glances server.

## Battery

- One background job serves all widgets, at the shortest interval among them (15 minutes to 6 hours). Android runs it together with other apps' work.
- Widgets that show the same provider share one request.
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

### Demo mode

Debug builds can run on sample accounts, without real keys or network access:

```bash
adb shell am start -n net.ramadas.aiglances/.DemoActivity
```

To leave it, clear the app's data.

### Screenshots

`./gradlew :app:connectedDebugAndroidTest` drives the demo on a device or emulator, places every widget on the home screen and saves screenshots. On GitHub Actions it runs when this test changes, or when you start the "Android screenshots" workflow by hand.

## Add a provider

1. Add it to `ProviderId` in `data/Models.kt`.
2. Write a `UsageAdapter` in `providers/` that turns the provider's answer into a `UsageReport`, with tests for its response shapes.
3. Describe it in `providers/ProviderInfo.kt`, with an honest note about where the figures come from.

## License

[AGPL v3](LICENSE)
