# your own cloudflare worker and bypassing blocks

[ english | [русский](dpi-ru.md) ]

## your own worker

1. sign up at cloudflare → **compute → workers & pages → create → start with hello world → deploy**.
2. **edit code**: paste the code from the app (settings → own cloudflare worker → "copy worker code") → **deploy**.
3. copy the address that looks like `name.user.workers.dev` and paste it into "own cloudflare worker". you can enter several addresses separated by commas.
4. if your provider blocks `*.workers.dev`, attach your own domain to the worker: **settings → domains & routes → add → custom domain**. then enter that domain in the app.

the worker code is compatible with the original tg-ws-proxy, but it only lets connections through to telegram addresses. so randoms can't use your worker as an open proxy.

the free plan gives 100,000 requests a day. when you burn through the limit (the worker answers 429), it is skipped until midnight utc and the proxy moves on to the next way to connect.

## bypassing blocks (dpi)

this works for your own workers and for cf proxy domains. modes:

- **auto** (default). methods are tried three at a time. the first one that works is remembered for the domain and kept between launches, separately for wi-fi, mobile data and vpn. when the phone switches networks, the app reconnects with the method remembered for the new one (android 7.0+; on older versions the network is detected when the proxy starts). if a method stops working (another wi-fi, new rules at the provider), the search starts again.
- **manual**. the chosen method is always used.
- **off**. connect the same way as the original.

methods:

| method | what it does |
|---|---|
| http 80, like the original | a plain connection without tls. tried first: on many mobile networks tls to cloudflare freezes after the first ~16 kb, so messages go through but photos and videos don't |
| tcp split at sni | the clienthello goes out as two tcp segments, split in the middle of the site name |
| tls records at sni | the clienthello is split into two tls records |
| tls records + tcp split | both of the above |
| tls records, cut inside the second + pause | the clienthello is split into tls records at sni, but the first tcp segment ends 10 bytes into the second record, followed by a 50 ms pause. helps where dpi glues together records that arrive in one segment |
| tcp split after 1 byte / 1-byte tls record | for dpi that looks at the start of tls |
| fine-grained sni slicing | the site name is cut into 3-byte pieces, each in its own record and its own segment |
| mixed-case sni | `WoRkErS.dEv`: cloudflare accepts it, simple exact-match filters don't |
| ports 8443 / 2053 / 2083 / 2096 | cloudflare's alternative https ports (dpi often watches only 443) |
| clean cloudflare ip | connects to another cloudflare ip, bypassing dns. addresses of big sites on cloudflare (cdnjs, npm, unpkg and so on) go first, because providers usually leave their ranges alone. each ip is checked with a split clienthello and more than 16 kb of data, and the one that works is remembered |
| http 80 / 8080 / 8880 | no tls, the host header in mixed case and split |

**checking by volume.** with some providers a connection to `*.workers.dev` gets through the handshake and then freezes after the first ~16–20 kb: messages go out, but photos and chat updates hang. that's why a method is checked with more than a handshake. a real telegram request (`req_pq_multi`) goes through the worker to a dc, then about 96 kb is sent both ways over the same connection as ping frames with data (cloudflare answers them itself), and at the end the telegram answer is checked once more. you don't need to redeploy the worker: the worker from the pc version works too. the check runs when the proxy starts and after every connection that froze.

**check worker** in settings works like the "test" button in the pc version: it opens `/apiws?dst=IP&dc=N` for dc 1–5 and 203, and after the `101` answer it also runs the volume check. for each dc you see how many kb got through and where the data froze. if nothing gets through, hook up your own domain to the worker.

**test all methods** runs every method against the first worker you entered (or your own cf domain) and shows which ones passed and how many milliseconds they took. the fastest one is remembered for auto mode. **forget learned methods** clears what was remembered.

without root, android can't send "fake" packets with a low ttl the way zapret or goodbyedpi do. so we only use tricks that work from a regular socket. domain fronting (the sni of one site and the host of another) isn't included: cloudflare answers such requests with a 403 error.
