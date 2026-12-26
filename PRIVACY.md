# Privacy Policy for AI Glances

Last updated: 26 December 2026

AI Glances shows how much of your AI subscriptions you have used, in an app and in widgets for Android, iPhone and iPad. **The app doesn't collect information about you.** The app has no account, no ads, no analytics and no tracking. It sends nothing to us, with one exception that you choose: the [relay](#the-relay-optional), which only passes on encrypted figures that we can't read.

## Who is responsible

Igor Ramadas Leite Nogueira, Berlin, Germany  
Email: [info@ramadas.net](mailto:info@ramadas.net)

## What the app stores on your device

- **Keys and tokens** that you enter, for AI providers or for your companion server. They are encrypted with the Android Keystore, or kept in the Keychain on iPhone and iPad.
- **Usage figures** from your providers, such as percentages, reset times, credits and balances, so that widgets can show the last known values.
- **Settings** of the app and its widgets, including your server's address.

On Android, none of this is included in backups or copied to a new device. On iPhone and iPad, keys and tokens stay on the device and don't sync with iCloud. Usage figures and settings can be part of your own device backup, which we can't access.

## What the app sends, and to whom

The app connects only to the services that you set up:

- **AI providers.** If you enter a key for a provider, the app sends that key to the provider to ask for your usage. This always uses an encrypted connection (HTTPS). What the provider does with the request is covered by its own privacy policy.
- **Your companion server.** This is an optional program that you run on your own computer. The app sends it your server's token and receives your usage figures. We have no access to your server. It asks the providers that you set up there in the same way. The connection is encrypted if your server's address uses HTTPS. The app allows unencrypted connections only to private addresses, such as your home network or a VPN.

- **The relay**, only if you choose it instead of your server's address. See below.

As with any internet connection, these services can see your IP address. Requests also contain the name and version of the app.

We don't sell your data. Without the relay, we don't receive any of it.

## This website

The landing page at `aiglances.ramadas.net` is a static site hosted on Cloudflare Workers by Cloudflare, Inc. When you visit it, Cloudflare processes your IP address, the requested page, the time and browser information to deliver the website and protect it against attacks. We don't keep our own access logs.

To understand basic website traffic, the landing page uses a self-hosted instance of Umami at `todeolho.ramadas.net`. It sets no cookies and doesn't track you across websites, but it stores individual event and session records, such as pages viewed, referrer, browser, device type and country, to produce aggregated visit statistics. Umami also processes your IP address and browser information to derive a cookieless visitor identifier. Our legitimate interest is measuring this basic traffic without cookies (Art. 6(1)(f) GDPR).

## The relay (optional)

The relay at `relay.aiglances.ramadas.net` lets your phone get the figures without a domain or VPN. We run it on [Cloudflare](https://www.cloudflare.com/privacypolicy/), which processes the requests for us.

- Your computer encrypts your usage figures (and the server's messages about providers) before it uploads them. The key comes from the relay code, which only your computer and your devices have. Neither we nor Cloudflare can decrypt them. Your provider keys are never uploaded.
- The relay keeps the latest encrypted upload and the time it arrived, filed under a hash of a second value derived from the code. There are no accounts, names or email addresses.
- An upload is deleted a day after the last one arrived, or at once when you run `npm run relay off`.
- Like any web server, it sees the IP address of your computer and your devices, and when and how much they send. It uses the address only to limit the number of requests, and doesn't store or log it.

The legal basis is providing the service you asked for (Art. 6(1)(b) GDPR). Cloudflare can process requests outside the EU, under its data processing addendum.

## Permissions

On Android, the app uses internet access and the network state to read your usage, and runs at startup so that widgets keep refreshing after a restart. On iPhone and iPad, it may ask for access to your local network to reach your companion server. The app doesn't access your location, contacts, photos, camera or microphone.

## App stores

Google Play and Apple's App Store process data about downloads under their own privacy policies. If you allow it in your device's settings, they may give us anonymous statistics and crash reports. These don't contain your keys or usage figures.

## How to delete your data

- Disconnect a provider or your server in the app to delete its key or token, and its usage figures, from your device.
- Uninstall the app to delete everything else it stored. On iPhone and iPad, disconnect first, because iOS can keep keys after an app is removed. If you install the app again, it deletes any keys that were left.
- You can also revoke a key at any time in your account with the provider.

We can't tell which upload on the relay is yours. Run `npm run relay off` to delete it; otherwise it expires within a day. We hold nothing else.

## Children

AI Glances isn't directed at children, and we don't knowingly collect data from them.

## Changes

If this policy changes, the new version will be published on this page with a new date.

## Contact

If you have questions about privacy or your rights, write to [info@ramadas.net](mailto:info@ramadas.net).
