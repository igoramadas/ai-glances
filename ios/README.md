# AI Glances for iPhone and iPad

The same three widgets and settings as the [Android app](../README.md), made with SwiftUI and WidgetKit. The app has no third-party dependencies. `swift test` on Linux or Windows downloads Apple's [swift-crypto](https://github.com/apple/swift-crypto) in place of CryptoKit.

It supports the [same providers](../README.md#connect-your-providers), including OpenRouter (by API key or companion server) and Grok Build (by companion server).

It needs iOS or iPadOS 26. That version brought Liquid Glass and the current widget looks, so the app needs no second design for older systems.

## What iOS does differently

| | Android | iPhone and iPad |
|---|---|---|
| Add and edit widgets | In the app | iOS only lets you do this on the Home Screen: touch and hold the widget, then tap Edit Widget. The app shows a preview, the steps, and the widgets you have placed with their settings. |
| Provider bar colors | Set per widget | Set a provider's color in its details in the app. Widgets with Bar Color set to Provider share that color. |
| Provider logos | Monochrome or colored | Monochrome by default. Choose Logo Color in Edit Widget to use provider brand colors. |
| Refresh | At the interval you choose | iOS decides the exact time, often every 15 to 60 minutes. The interval is the shortest time between two refreshes. The refresh button on a widget works right away. |
| Transparency | Shows your wallpaper | iOS never shows the wallpaper behind a widget's own background, so a higher transparency only softens its color. |
| Glass theme | Drawn by the app | Drawn by the app too. When you choose Clear or Tinted for your Home Screen, iOS replaces every widget's background with real Liquid Glass and picks the colors, in both themes. |
| Plain HTTP | Private addresses, also behind any name | Private addresses, short names, and names that end in `.local`, `.lan`, `.home.arpa` or `.internal`. Other names need HTTPS. |

## Your keys

Keys and the server's token are in the Keychain, where only the app and its widgets can read them. They stay on this device: they aren't in backups that you restore on another one, and don't sync with iCloud. They are never logged, and sent only to their own provider or to your server. Your usage figures, without keys, are in a file that the app shares with its widgets.

A new installation deletes keys that an earlier one left in the Keychain.

## Battery

- Widgets that need the same provider share one request, and all providers from your server share one.
- A widget that iOS reloads before its interval has passed uses the saved figures.
- The interval doubles in Low Power Mode.
- Nothing runs when there are no widgets.
- When a refresh fails, the last figures stay and the widget says how old they are.

## Build

You need Xcode 26 and [XcodeGen](https://github.com/yonaskolb/XcodeGen):

```bash
brew install xcodegen
cd ios
xcodegen generate
open AIGlances.xcodeproj
```

To run it on a device, choose your team for both targets. The app and the widgets share the App Group `group.net.ramadas.aiglances`, which is their Keychain group as well.

| Folder | What is in it |
|---|---|
| `AIGlances/Core` | Providers, refresh rules, texts and colors. Plain Swift, without SwiftUI. |
| `AIGlances/Shared` | What the app and the widgets both need: storage, Keychain, widget settings and widget views |
| `AIGlances/App` | The settings app |
| `Widgets` | The widget extension |

### Tests

`Core` and its tests also run on Linux, with Swift 6:

```bash
cd ios
swift test
```

In Xcode the `AIGlances` scheme runs these too, and tests the Keychain, the App Group and the rules for plain HTTP inside the app.

To test against a real companion server, start one with `npm start -- --demo` and set `AIGLANCES_TEST_URL` and `AIGLANCES_TEST_TOKEN` for `swift test`.

### Demo mode

The demo that starts when you type `demo` as the server's address is in every build. Debug builds can also start with its figures fixed, for screenshots, as if they came from a real server. Add launch arguments to the scheme, or start the app in a simulator with them:

```bash
xcrun simctl launch booted net.ramadas.aiglances -AIGlancesDemo                               # connected
xcrun simctl launch booted net.ramadas.aiglances -AIGlancesDemo empty                         # nothing connected
xcrun simctl launch booted net.ramadas.aiglances -AIGlancesDemo -AIGlancesDemoTheme glass     # all widgets in one theme
```

The next start without them leaves the demo and clears its figures.

### Screenshots

The `AIGlancesScreenshots` scheme opens the demo, places every widget on the Home Screen and saves screenshots, in both themes and in the Clear and Tinted looks. Dark mode and large text are settings of the simulator: `xcrun simctl ui booted appearance dark`.

On GitHub Actions it only runs when you start the "iOS screenshots" workflow by hand, with the same rule as for [Android](../README.md#screenshots): once for a pull request with visible changes, when its code is final.

## Add a provider

1. Add it to `ProviderId` in `Models.swift`.
2. Write its adapter in `Adapters.swift`, with tests for its response shapes.
3. Describe it in `ProviderInfo.swift`.
4. Add its name on the companion server to `CompanionServer.swift`.
