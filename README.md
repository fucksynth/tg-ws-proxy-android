# TG WS Proxy Android

<img src="docs/icon.png" width="96" align="right" alt="TG WS Proxy icon">

[ English | [Русский](README-RU.md) ]

TG WS Proxy is a local MTProto proxy for Telegram on Android. It sends
Telegram traffic over WebSocket, either straight to Telegram's data centers
or through Cloudflare, and on its own finds a way past the blocks of your
provider, so photos, videos and voice messages load as usual. No root and no
VPN slot needed.

[![Release](https://img.shields.io/github/v/release/fucksynth/tg-ws-proxy-android?label=release)](https://github.com/fucksynth/tg-ws-proxy-android/releases/latest)
![Android](https://img.shields.io/badge/Android-5.0%2B-3DDC84?logo=android&logoColor=white)

This is a fork of [tg-ws-proxy-android](https://github.com/amurcanov/tg-ws-proxy-android)
by amurcanov, which is a port of [tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy)
by Flowseal.

<p align="center">
  <img src="docs/screenshots/en/connection.png" width="200" alt="Launch">
  <img src="docs/screenshots/en/settings.png" width="200" alt="Settings">
  <img src="docs/screenshots/en/logs.png" width="200" alt="Event log">
  <img src="docs/screenshots/en/info.png" width="200" alt="Info">
</p>

## Download

Get the APK from [Releases](https://github.com/fucksynth/tg-ws-proxy-android/releases/latest):

- `arm64` for almost any phone from the last several years;
- `universal` if you're not sure.

Install it once by hand. After that the app checks GitHub for new versions
itself, downloads the update and opens the system installer, so you only
tap "Install". The check can be turned off in Settings → App.

## Getting started

1. Open the app and tap the round icon. A notification shows that the proxy
   is running in the background.
2. Tap "Apply in Telegram" and confirm the proxy in your Telegram client.
   It works with the official app and with AyuGram, Plus Messenger, NekoGram
   and the like.
3. If photos or voice messages hang, set up your own Cloudflare Worker
   (see [docs/dpi.md](docs/dpi.md)) and let the app pick a bypass method.

## What's inside

- **Your own Cloudflare Worker.** Enter the address of one worker or several.
  The worker code is copied right from the app, and the instructions are
  next to it. The worker only lets connections through to Telegram, so
  nobody else can use it as an open proxy.
- **Bypassing blocks.** Where the provider's DPI cuts Cloudflare, the app
  tries ways to connect in turn: split ClientHello, TLS records, mixed-case
  SNI, other Cloudflare ports, clean Cloudflare IPs, plain HTTP. What works
  is remembered separately for Wi-Fi, mobile data and VPN, and picked again
  when it stops working.
  Details are in [docs/dpi.md](docs/dpi.md).
- **Checks by volume.** Some providers let the handshake through and then
  freeze the connection after the first 16–20 KB. So every method and the
  worker itself are checked with real traffic, not just with a handshake.
  "Check worker" and "Test all methods" in Settings show what works on your
  network right now.
- **Share logs.** One tap packs the full log, the results of all checks, the
  settings and device info (worker addresses, your own domain and the secret
  are hidden) into a zip and opens the
  usual "Share" menu: Google Drive, mail, any messenger.
- **Updates from GitHub** right inside the app.
- **Material 3.** Light and dark themes, Dynamic Colors on Android 12+ and
  built-in palettes for older phones. English and Russian.

## How it works

```text
Telegram → local MTProto proxy (127.0.0.1:1443) → WebSocket over TLS → Telegram DC
                                                   └ or via Cloudflare / your worker
```

The proxy core is written in Rust. It reads the DC number from the first
packet, opens a WebSocket connection to that data center (directly or through
Cloudflare) and keeps a pool of ready connections so chats open without
delay.

## Something doesn't work

Tap "Share logs" (in Info or in the Event log) and attach the zip to an
[issue](https://github.com/fucksynth/tg-ws-proxy-android/issues). Write which
provider you're on and what exactly hangs.

## Support

If the app helps you, you can support development on
[DonatePay](https://new.donatepay.ru/donate/fucksynth).

## Building

See [docs/building.md](docs/building.md).

## License

GPL-3.0, see [LICENSE](LICENSE). The original tg-ws-proxy by Flowseal is
under the MIT license.

## Thanks

- [amurcanov](https://github.com/amurcanov) for the Android app this fork is
  based on
- [Flowseal](https://github.com/Flowseal) for tg-ws-proxy and the worker
- Everyone in the tg-ws-proxy discussions who tested bypass methods with
  their own providers
