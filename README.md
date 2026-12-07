# tg ws proxy android

<img src="docs/icon.png" width="96" align="right" alt="tg ws proxy icon">

[ english | [русский](README-RU.md) ]

tg ws proxy is a local mtproto proxy for telegram on android. it sends
telegram traffic over websocket, either straight to telegram's servers or
through cloudflare, and figures out by itself how to get past your
provider's blocks. pics, videos and voice messages just load. no root, and
it doesn't take up the vpn slot.

[![release](https://img.shields.io/github/v/release/fucksynth/tg-ws-proxy-android?label=release)](https://github.com/fucksynth/tg-ws-proxy-android/releases/latest)
![android](https://img.shields.io/badge/android-5.0%2B-3DDC84?logo=android&logoColor=white)

it's a fork of [tg-ws-proxy-android](https://github.com/amurcanov/tg-ws-proxy-android)
by amurcanov, which is a port of [tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy)
by flowseal.

<p align="center">
  <img src="docs/screenshots/en/connection.png" width="200" alt="launch">
  <img src="docs/screenshots/en/settings.png" width="200" alt="settings">
  <img src="docs/screenshots/en/logs.png" width="200" alt="event log">
  <img src="docs/screenshots/en/info.png" width="200" alt="info">
</p>

## download

grab the apk from [releases](https://github.com/fucksynth/tg-ws-proxy-android/releases/latest):

- `arm64` for pretty much any phone from the last few years (android 7.0+);
- `armv7` for old 32-bit ones;
- `universal` if you have no idea which one you need.

you only install it by hand once. after that the app checks github for new
versions, downloads the update and opens the installer, you just tap
"install". don't want that? turn it off in settings → app.

coming from 2.1.0? it can't update to 2.1.1 by itself, because the package
name and the key are new. install 2.1.1 by hand and enter your settings
again.

## getting started

1. open the app and tap the round icon. you'll get a notification that the
   proxy is running in the background.
2. tap "apply in telegram" and confirm the proxy in your client. works with
   the official app, ayugram, plus messenger, nekogram and the like.
3. pics or voice messages hang? set up your own cloudflare worker
   (see [docs/dpi.md](docs/dpi.md)) and let the app pick a bypass method.

## what's inside

- **your own cloudflare worker.** add one or several. you copy the worker
  code right from the app, the how-to is there too. the worker only talks to
  telegram, so randoms can't use it as an open proxy.
- **bypassing blocks.** if your provider messes with cloudflare, the app goes
  through different ways to connect: split clienthello, tls records,
  mixed-case sni, other cloudflare ports, clean cloudflare ips, plain http.
  what works is remembered separately for wi-fi, mobile data and vpn. if it
  dies, the app looks for another one. the nerdy part is in
  [docs/dpi.md](docs/dpi.md).
- **checks with real traffic.** some providers let the handshake through and
  then freeze the connection after the first 16–20 kb. so every method and
  the worker itself are checked with real data, not just a handshake.
  "check worker" and "test all methods" in settings show what works for you
  right now.
- **share logs.** one tap packs the full log, all the checks, settings and
  phone info into a zip and opens the usual "share" menu. worker addresses,
  your domain and the secret are hidden.
- **updates from github** right in the app.
- **material 3.** light and dark themes, dynamic colors on android 12+,
  built-in palettes for older phones. english and russian.

## how it works

```text
telegram → local mtproto proxy (127.0.0.1:1443) → websocket → telegram dc
                                                   └ or via cloudflare / your worker
```

the core is written in rust. it reads the dc number from the first packet,
opens a websocket to that data center (directly or through cloudflare) and
keeps a bunch of ready connections around, so chats open without lag.

## something's broken

tap "share logs" (in info or in the event log) and drop the zip into an
[issue](https://github.com/fucksynth/tg-ws-proxy-android/issues). tell us
your provider and what exactly hangs.

## support

if the app saved your day, you can throw a coin on
[donatepay](https://new.donatepay.ru/donate/fucksynth).

## building

- [how to build it](docs/building.md)
- [how we ship a release](docs/releasing.md)

## license

gpl-3.0, see [LICENSE](LICENSE). the original tg-ws-proxy by flowseal is
under mit.

## thanks

- [amurcanov](https://github.com/amurcanov) for the android app this fork
  grew from
- [flowseal](https://github.com/Flowseal) for tg-ws-proxy and the worker
- everyone in the tg-ws-proxy discussions who tested bypass methods on their
  own providers
