# Your own Cloudflare Worker and bypassing blocks

[ English | [Русский](dpi-ru.md) ]

## Your own Worker

1. Sign up at Cloudflare → **Compute → Workers & Pages → Create → Start with Hello World → Deploy**.
2. **Edit code**: paste the code from the app (Settings → Own Cloudflare Worker → "Copy worker code") → **Deploy**.
3. Copy the address that looks like `name.user.workers.dev` and paste it into "Own Cloudflare Worker". You can enter several addresses separated by commas.
4. If your provider blocks `*.workers.dev`, attach your own domain to the worker: **Settings → Domains & Routes → Add → Custom domain**. Then enter that domain in the app.

The worker code is compatible with the original tg-ws-proxy, but it only lets connections through to Telegram addresses. So strangers can't use your worker as an open proxy.

The free plan gives 100,000 requests a day. When the limit runs out (the worker answers 429), it is skipped until midnight UTC and the proxy moves on to the next way to connect.

## Bypassing blocks (DPI)

This works for your own workers and for CF proxy domains. Modes:

- **Auto** (default). Methods are tried three at a time. The first one that works is remembered for the domain and kept between launches, separately for Wi-Fi, mobile data and VPN. When the phone switches networks, the app reconnects with the method remembered for the new one (Android 7.0+; on older versions the network is detected when the proxy starts). If a method stops working (another Wi-Fi, new rules at the provider), the search starts again.
- **Manual**. The chosen method is always used.
- **Off**. Connect the same way as the original.

Methods:

| Method | What it does |
|---|---|
| HTTP 80, like the original | A plain connection without TLS. Tried first: on many mobile networks TLS to Cloudflare freezes after the first ~16 KB, so messages go through but photos and videos don't |
| TCP split at SNI | The ClientHello goes out as two TCP segments, split in the middle of the site name |
| TLS records at SNI | The ClientHello is split into two TLS records |
| TLS records + TCP split | Both of the above |
| TLS records, cut inside the second + pause | The ClientHello is split into TLS records at SNI, but the first TCP segment ends 10 bytes into the second record, followed by a 50 ms pause. Helps where DPI glues together records that arrive in one segment |
| TCP split after 1 byte / 1-byte TLS record | For DPI that looks at the start of TLS |
| Fine-grained SNI slicing | The site name is cut into 3-byte pieces, each in its own record and its own segment |
| Mixed-case SNI | `WoRkErS.dEv`: Cloudflare accepts it, simple exact-match filters don't |
| Ports 8443 / 2053 / 2083 / 2096 | Cloudflare's alternative HTTPS ports (DPI often watches only 443) |
| Clean Cloudflare IP | Connects to another Cloudflare IP, bypassing DNS. Addresses of big sites on Cloudflare (cdnjs, npm, unpkg and so on) go first, because providers usually leave their ranges alone. Each IP is checked with a split ClientHello and more than 16 KB of data, and the one that works is remembered |
| HTTP 80 / 8080 / 8880 | No TLS, the Host header in mixed case and split |

**Checking by volume.** With some providers a connection to `*.workers.dev` gets through the handshake and then freezes after the first ~16–20 KB: messages go out, but photos and chat updates hang. That's why a method is checked with more than a handshake. A real Telegram request (`req_pq_multi`) goes through the worker to a DC, then about 96 KB is sent both ways over the same connection as ping frames with data (Cloudflare answers them itself), and at the end the Telegram answer is checked once more. You don't need to redeploy the worker: the worker from the PC version works too. The check runs when the proxy starts and after every connection that froze.

**Check worker** in Settings works like the "Test" button in the PC version: it opens `/apiws?dst=IP&dc=N` for DC 1–5 and 203, and after the `101` answer it also runs the volume check. For each DC you see how many KB got through and where the data froze. If no method gets through, attach your own domain to the worker.

**Test all methods** runs every method against the first worker you entered (or your own CF domain) and shows which ones passed and how many milliseconds they took. The fastest one is remembered for Auto mode. **Forget learned methods** clears what was remembered.

Without root, Android can't send "fake" packets with a low TTL the way zapret or GoodbyeDPI do. So only tricks that work from an ordinary socket are used. Domain fronting (the SNI of one site and the Host of another) isn't included: Cloudflare answers such requests with a 403 error.
