# MeshUp mesh node

[🇩🇪 Deutsch](README.md) · 🇬🇧 English

Connects MeshUp devices across network boundaries (internet, cellular) when they cannot find each
other directly via Wi-Fi or Bluetooth. The node brokers encrypted tunnels between two devices; the
app's normal end-to-end connection runs inside them. It does not keep contacts or device lists, and
messages only with the [mailbox](#mailbox) – end-to-end encrypted, until they are picked up.

**What it stores:** its own key (`identity.json`) and – only if users turn it on in the app – the
voluntary [directory](#directory-finding-contacts) (`directory.json`): hashes of phone numbers and
email addresses together with the matching MeshUp key, so that others can find their contacts from
the address book. An operator who does not want that starts the node with `--directory off`; it then
stores nothing but its key. `--stats-port` adds the [public statistics](#public-statistics)
(`stats.json`: counters only), `--mailbox on` adds the [mailbox](#mailbox) (`mailbox/`: encrypted
envelopes for recipients that are currently unreachable, for a few days at most).

The app's default node: `mesh-node1.3xd.eu:47480`.

Optionally, the node also accepts [wake-ups via Firebase Cloud Messaging](#fcm-wake-ups) – for
phones without a UnifiedPush distributor (ntfy). For that it needs the service account key of a
Firebase project of your own; without it this endpoint answers 503 and everything else works as usual.

Also optional: a [WebSocket endpoint](#websocket-meshup-in-the-browser) for MeshUp in the browser
(`https://meshup.3xd.eu/web/`), along with [wake-ups on behalf of the browser](#wake-ups-for-the-browser).

## Operation

```bash
node src/index.js --port 47480 --host :: --name mesh-node1 --data ./data --status-port 47481
node src/index.js … --directory off   # without the directory
node src/index.js … --fcm-port 47482  # FCM wake-ups on 127.0.0.1:47482 (see below)
node src/index.js … --ws-port 47483 --fcm-hosts mesh-node1.3xd.eu --wake-hosts 3dns.eu,push-gateway.messenger.3dns.eu,ntfy.sh
                                      # WebSocket for the browser on 127.0.0.1:47483, wake-ups for it
node src/index.js … --stats-port 47484 # public statistics on 127.0.0.1:47484 (/stats, /stats.json)
node src/index.js … --mailbox on      # mailbox (data/mailbox), limits: see "Mailbox"
node src/index.js … --exempt-addresses 127.0.0.1,10.0.0.8   # no per-address limits (see "Tenants") for these
                                      # senders – a gateway with tenants; default: none
node src/index.js … --proxy socks5://127.0.0.1:9050  # outbound through a proxy, see "Proxy"
./deploy/install.sh messenger         # to /opt/meshup_relay (data: /opt/meshup_relay/data), service meshup-relay
curl -s http://127.0.0.1:47481        # {"name":"mesh-node1","clients":…,"tunnels":…,"pending":…,"ws":…,"wake":{…},"mailbox":{…},"directory":…,"fcm":{…}}
```

No dependencies, Node.js ≥ 22. Tests: `npm test` (the comparison of the Argon2id vectors against
OpenSSL runs from Node.js 24.7 on; below that it is skipped).

### Proxy (outbound)

Node and gateway can make their outbound connections through a proxy ([src/proxy.js](src/proxy.js)) –
for example through Tor, a VPN gateway, or a proxy at the operator's site:

```bash
node src/index.js … --proxy socks5://127.0.0.1:9050                # node: wake-ups to push servers, FCM at Google
node src/index.js --gateway run … --proxy http://user:pw@proxy:3128    # gateway: connections to the node, wake-ups
```

- **Syntax:** `socks5://[user[:pass]@]host:port` (SOCKS5 per RFC 1928/1929, `socks5h://` is the same) or
  `http://[user[:pass]@]host:port` (HTTP proxy, everything via `CONNECT`, Basic authentication). User name and
  password are URL-encoded, the port is mandatory; `off` means direct. Instead of `--proxy` you can use
  `MESHUP_RELAY_PROXY` (node) or `MESHUP_GATEWAY_PROXY` (gateway, also in `/etc/meshup-gateway.env`), or
  `MESHUP_PROXY` for both.
- **No DNS leak:** The destination goes to the proxy as a name (SOCKS5 address type 3, `CONNECT host:port`) and is
  only resolved there – so `.onion` addresses for `--node` go through Tor.
- **Fail-closed:** With a proxy there is no fallback to direct connections; if it is gone, the connections fail
  (and are retried as usual). An invalid setting aborts startup.
- **What does not go through it:** inbound connections (devices, WebSocket, Caddy), the gateway's `--listen` (LAN),
  and the local Unix sockets (bridge link, call link, control, provision). The path the bridges take to their
  networks (WhatsApp, Signal …) is set in their own config (`proxy:` in meshup-bridge), not by the gateway.
- **Display:** Startup reports the proxy (password as `***`), `meshup-gateway status` lists it under `proxy`.

MeshUp on the computer uses the same file as a copy (`desktop/src/main/proxy.js`, a test keeps the two identical).

### Operation on messenger

Since 2026-10-11, `mesh-node1` has been running on `messenger` (10.0.0.8), no longer on the router:

- **Code and data:** `/opt/meshup_relay` (root), data in `/opt/meshup_relay/data` (system user `meshup-relay`,
  0700): `identity.json` (the node's key – with it the node stays the same node), `directory.json`, `stats.json`,
  `mailbox/`. Unit: [deploy/meshup-relay.service](deploy/meshup-relay.service), FCM service account in
  `/etc/credstore/meshup-fcm.json` on messenger. Updating: `./deploy/install.sh` (default host messenger).
- **TCP 47480:** The router forwards via DNAT, IPv4 and IPv6 (`/etc/nftables/nat/v4.conf` and `v6.conf`, next to
  "Messenger (UDP)"): `ip daddr $BINDIP_EXTERNv4 tcp dport { 47480 } dnat to 10.0.0.8` and
  `ip6 daddr $BINDIP_EXTERNv6 tcp dport { 47480 } dnat to 2002:dc3::8`. The forward chain lets DNAT through; devices
  on the local network (and the gateway on messenger itself) reach the node at the same address through the router's
  masquerade. To add the rule live without reloading the whole ruleset: `nft add rule ip nat prerouting …`.
- **HTTP:** Caddy stays on the router ([deploy/meshup-fcm.caddy](deploy/meshup-fcm.caddy)) and passes `/fcm`, `/ws`,
  and `/stats` on to `10.0.0.8:47482–47484` (`--fcm-host`, `--ws-host`, `--stats-host 10.0.0.8`). X-Real-IP is only
  honored from the addresses in `--trusted-proxies` – the addresses the router arrives at messenger with
  (`10.0.254.254`, `2002:dc3::254`; check with `ip route get 10.0.0.8` on the router). The status endpoint (47481)
  stays on localhost: `ssh messenger curl -s 127.0.0.1:47481`.
- **Before a restart**, check for open tunnels (status, `tunnels`); a tunnel without traffic is an idle
  connection, not a call.

## Public statistics

With `--stats-port` (default host `127.0.0.1`, otherwise `--stats-host`) the node keeps count and shows a
page for everyone: **https://mesh-node1.3xd.eu/stats** (Caddy, see [deploy/meshup-fcm.caddy](deploy/meshup-fcm.caddy);
`/` redirects there), machine-readable at `/stats.json` (CORS open). The page works without scripts
(charts as SVG, language from `Accept-Language` or `?lang=de|en`, light/dark following the system).

- **Shown:** devices connected right now (and how many of them in the browser) and open tunnels, distinct devices,
  peak, tunnels, and relayed data today; the last 24 hours (peak of connected devices, tunnels set up
  per hour) and 30 days (distinct devices, data per day); totals since counting began
  (sign-ins, tunnels, data, directory lookups, wake-ups, record of simultaneous connections); uptime,
  memory, entries in the directory, and what the node offers. With the mailbox: envelopes in it and space
  used (peak of the quarter hour), deposited and picked up today and in total – aggregate values only, no
  IDs, no sizes of individual mailboxes.
- **Not shown and not stored:** IP addresses, keys, contacts, push addresses, content. The node counts distinct
  devices per day using a short form of the key (HMAC with a random value that is new every day, in memory
  only); only the count ends up in `stats.json`. After a restart it therefore tends to count too few rather than
  too many for the rest of the day.
- **Coarse instead of to the minute:** The public values are produced at most once per quarter hour, "connected
  right now" is the peak of the last full quarter hour, and histories are per hour. That way the page does not
  reveal exactly when a particular device comes or goes.
- **Stored** in `<data>/stats.json` (0600): totals, record, 48 hours, and 90 days – a few kilobytes,
  written every quarter hour and on exit. Without the file, counting starts over.

## Protocol

**Control connection** (TCP): `MSHR` 0x01, then Noise_XX_25519_ChaChaPoly_SHA256 with the prologue
`MeshUp-relay/1` (per message `u16 length | bytes`). Message 2 carries
`{name, version, features}` (`features` e.g. `["dir"]`, missing on older nodes), message 3
`{version}`. The device's static key is its MeshUp key. After that, JSON in
encrypted chunks as in the app (`u16 length | ciphertext`, plaintext
`flag | ≤ 60000 bytes`).

| Device → node | Node → device |
|---|---|
| `{t:"watch", keys:[hex…]}` – contacts whose reachability is of interest | `{t:"online", keys}` – those of them currently connected |
| `{t:"connect", key, ref}` – request a tunnel | `{t:"presence", key, online}` – change |
| `{t:"ping"}` / `{t:"pong"}` | `{t:"ready", ref, token}` / `{t:"incoming", from, token}` / `{t:"unavailable", ref}` |
| `{t:"dir-register", ids:[hex…], ttl?, ref}` – register your own identifiers (replaces the previous ones) | `{t:"dir-registered", ref, ids, taken, expires, full?, limited?, retryAfter?}` |
| `{t:"dir-remove", ids?, ref}` – remove the given identifiers, or all of your own | `{t:"dir-removed", ref, removed}` |
| `{t:"dir-lookup", ids:[hex…], ref}` – look up identifiers | `{t:"dir-result", ref, matches:[{id, key}], limited?, retryAfter?}` |

The node reports reachability only when both devices watch each other (contacts). Any device can
request tunnels (e.g. for a first contact) – limited to 120 requests per minute;
the other side's app decides whether to accept (blocked contacts are not accepted).

**Multiple nodes:** Nodes do not know each other and do not forward anything among themselves. If two
contacts use different nodes, the app connects to the other one's node as a guest when needed –
with the same protocol as to its own node, but there it only watches the keys it came for
and does not register in the directory. Which nodes someone uses is something their
contacts learn from them directly (contact card, profile, group state; see
[docs/so-funktioniert-es.md](../docs/so-funktioniert-es.md#transporte) (German)). A node needs nothing
special for this – every node accepts guests just like other devices.

The app sends the `dir-*` messages only to nodes with `"dir"` in `features`; older nodes
and those with `--directory off` ignore them. Older apps do not know them and notice nothing.

**Data connection**: `MSHR` 0x02 + 16-byte token. If both sides arrive with the same token (within
20 s), the node passes the bytes through. The requester is the Noise initiator of the app connection.

**Wake-ups** (only with `"wake"` in `features`; message 2 then also lists `wake: {hosts: […]}`):
`{t:"wake", push, ref}` → `{t:"woken", ref, status, retryAfter?}`, see
[Wake-ups for the browser](#wake-ups-for-the-browser). Older nodes ignore the message.

**Mailbox** (only with `"mbox"` in `features`; message 2 then lists `mbox: {v, max, days, wake, slots, fan}`):
`mbox-open`, `mbox-close`, `mbox-fetch`, `mbox-ack`, `mbox-put`, and – with `fan` – `mbox-fan`, see [Mailbox](#mailbox).
Older nodes ignore the messages, older apps never send them.

## WebSocket (MeshUp in the browser)

Browsers cannot do TCP. With `--ws-port` the node additionally accepts connections via WebSocket
(RFC 6455, `src/ws.js`, no dependencies); to the node, a browser is thus an ordinary participant:
**binary messages carry exactly the byte stream that would otherwise run over TCP** – `MSHR` 0x01 + Noise for
the control connection, `MSHR` 0x02 + token for a data tunnel. How the bytes are split across messages
does not matter. Tunnels also work between WebSocket and TCP (browser ↔ phone); as always, the node sees
only ciphertext in them (end-to-end Noise between browser and phone, see
[desktop/README.en.md](../desktop/README.en.md#meshup-in-the-browser)).

- The listener only listens on `127.0.0.1` (`--ws-host`); Caddy handles TLS:
  `wss://mesh-node1.3xd.eu/ws` → `127.0.0.1:47483` ([deploy/meshup-fcm.caddy](deploy/meshup-fcm.caddy)).
  Paths `/ws` and `/`; other requests get 404 or 426.
- **Origin:** only pages from `--ws-origins` are allowed (comma-separated list, default
  `https://meshup.3xd.eu`, `http://localhost`, `http://127.0.0.1`, `http://[::1]` – without a port, any
  port matches; `*` allows everything, even without an Origin header). Otherwise 403. This keeps third-party
  websites from using the node through their visitors' browsers; custom programs could use TCP anyway.
- **Limits** as with TCP (the same quotas, timeouts, and keepalives of the protocol), plus:
  at most 64 simultaneous WebSocket connections per sender address (behind Caddy from `X-Real-IP`),
  20,000 in total; frames of at most 4 MiB (they are streamed, not buffered); binary frames only
  (text → close 1003), client frames must be masked (otherwise 1002), no extensions.
- **Keepalive:** After 30 s of silence the node pings (the browser answers with a pong on its own); after
  75 s without any sign of life it disconnects. The tunnels' idle timeout counts only data, not these
  pings – so an abandoned tunnel still expires.
- `curl -s http://127.0.0.1:47481` shows `"ws": <count>`.

## Wake-ups for the browser

When the phone sleeps in push mode, the computer wakes it with a POST to its push address (the way the app
wakes its contacts). A browser cannot do that: under its Content Security Policy the page may only talk to the
mesh node, and push servers rarely answer with CORS. So it asks the node over its
control connection: `{t: "wake", push, ref}`. The node (`src/wake.js`) then sends the same wake-up as the
app – a POST with body `wake`, `TTL: 60`, `Urgency: high`, without following redirects – and answers with
`{t: "woken", ref, status}`:

| status | Meaning |
|---|---|
| `sent` | delivered or handed over to FCM |
| `pending` | the push server does not answer within 5 s, the wake-up continues |
| `gone` | address invalid or unregistered (404/410) – the browser forgets it |
| `limited` | too many wake-ups, with `retryAfter` (s) |
| `not-allowed` | host not allowed |
| `invalid` | not a valid https address (credentials in the address count as invalid) |
| `failed` | other error |

**Not an open relay:** Wake-ups only go to push addresses on the hosts from `--wake-hosts`
(comma-separated list, e.g. `push-gateway.messenger.3dns.eu,ntfy.sh`) and to the node's own FCM addresses
`https://<--fcm-hosts>/fcm/<token>` – those go straight to the FCM gateway in the same process (requires
`--fcm-port`), without a detour through Caddy. Without both flags the node does not offer wake-ups. Limits (in
memory only): 12 wake-ups per participant and 6 per push address per minute, 600 in total; the same address
again within 3 s (second tab) gets the result of the first. In the process the node sees the phone's push
address (just as it sees the token with FCM anyway), but stores and logs none of it.

## Mailbox

Until now, a message to a sleeping or switched-off phone waited in the sender's outbox until both were
reachable at the same time – if the sender went offline first, nothing arrived. With `--mailbox on`, the sender
deposits what it cannot deliver in the **mailbox of the node the recipient is attached to** (the recipient's own
node, otherwise as a guest); the node wakes the recipient, which picks up on connecting and acknowledges, and the
node deletes immediately (`src/mailbox.js`). After that, receipts and read receipts work as usual. What the app
does for this: [Features](../docs/funktionen.md#netz),
[How it works](../docs/so-funktioniert-es.md#postfach-auf-dem-mesh-node).

**Only the app's envelopes are deposited** – text, photos, voice messages, and control messages as they travel
through the mesh anyway (at most 768 KiB, end-to-end encrypted with Noise_X to the recipient key, with the sender
encrypted inside), no status updates. Large files continue to go directly between the devices.

### Protocol

| Device → node | Node → device |
|---|---|
| `{t:"mbox-open", id, key, push?, revoked?, ref}` – set up or renew the mailbox (on every connect) | `{t:"mbox-opened", ref, ok, count, bytes, wake, expires}` or `{ok:false, error:"taken"\|"full"\|"invalid"}` |
| `{t:"mbox-close", ref}` – delete your own mailbox including its contents | `{t:"mbox-closed", ref, removed}` |
| `{t:"mbox-fetch", after?, afterAt?, ref}` – pick up, continuing after the last one delivered | `{t:"mbox-item", ref, id, at, env, blob?}` … `{t:"mbox-fetched", ref, count, more, busy?, retryAfter?}` |
| `{t:"mbox-ack", ids, ref}` – processed, delete immediately | `{t:"mbox-acked", ref, removed}` |
| `{t:"mbox-put", id, label, token, env, wake?, slot?, ref}` – deposit an envelope (Base64) | `{t:"mbox-stored", ref, status, wake?, retryAfter?}` |
| `{t:"mbox-fan", blob?\|blobId?, items:[{id, label, token, env, wake?}], ref}` – bulk deposit (see below) | `{t:"mbox-fanned", ref, blob, status:[…], wake:[…], retryAfter?}` |
| | `{t:"mbox-new", count}` – to the connected owner as soon as something has been deposited |

`status`: `stored`, `duplicate` (the same envelope ID is already there), `denied` (token wrong or revoked), `gone`
(mailbox unknown), `full` (a quota is exhausted), `too-large`, `invalid` (not a valid envelope: version,
size, ID does not match the content, expired), `limited` (too many, with `retryAfter` in s). `wake` tells the sender
whether the node wakes the recipient – otherwise the sender keeps waking it itself. An envelope of up to 768 KiB
fits as Base64 into one message of the control connection (at most 1.25 MiB); pickup happens in rounds of at most
16 envelopes or 1.5 MiB.

**Slots** (`slots: true` in `mbox`): An envelope with `slot` (1–16 lowercase letters) replaces, when deposited, the
previous one of the same sender label with the same slot – for notices of which only the latest counts. The app uses
the slot `seen` for "last online" (on closing, to the contacts of the most recent one-to-one chats, without a
wake-up); that way the notices do not fill up the mailbox. Whatever gets replaced does not count toward the quotas.
An invalid slot yields `invalid`; nodes without `slots` do not get such envelopes from the app.

**Bulk deposit** (`fan: {v, items, blob, env, message}` in `mbox`, [plan](../docs/plan-sender-keys.md) stage 1): When
the same content goes to many devices (an announcement in a community, group state after a join), the app encrypts
it **once** with a key just for this message (the "blob", ChaCha20-Poly1305) and uploads it **once**.
Per recipient device only a small, ordinary envelope comes along (Noise_X as always, ~0.5 KB), containing the key and
hash of the blob – the node can neither read nor swap it. The node checks every entry like `mbox-put` (token,
revocations, quotas, size up to `env` = 16 KiB) and puts it into its mailbox; it delivers the blob right along with
it on pickup (`blob` in `mbox-item`). The blob ID is SHA-256(blob)[0..16) – computed by the node; further requests
for the same message (more entries than fit into one message) only name `blobId` (`missing` if it is no longer there).
`blob` in the response: `stored`, `duplicate` (already there), `unused` (no entry accepted, nothing stored),
`missing`, `too-large`, `invalid`, `full`, `limited`; `status` and `wake` per entry as with `mbox-put`. At most
`items` = 1024 entries and a message of 2 MiB.

- **Storage:** The blob is stored once under `blobs/` and is deleted along with the last entry that references it
  (picked up, expired, mailbox closed). For the address's daily quota and the total storage it counts **once**,
  but for every mailbox (and every sender in it) it does count – the owner downloads it, after all; likewise when
  picking up in rounds (1.5 MiB). For the rate limiter, a bulk deposit counts as one deposit per started 32 entries.
- **What more the node sees:** within one request, which mailboxes (IDs, labels) a message goes to – not
  who they belong to; with individual deposits this could be inferred from time and size just the same. The app uses
  the bulk deposit only with the mailbox turned on and only for devices whose mailbox hint allows it (`shared`).
- **Numbers** (250 KB photo to 255 members): previously 255 deposits, each with the whole photo (~52 MB in the
  mailbox, the daily quota almost used up), now one request of ~0.6 MB, ~0.4 MB in the mailbox
  (`test/mailbox-fan.test.js`).
- **Older nodes** do not list `fan` – there the app deposits individually as before; older apps never see an entry
  with a blob (the app only deposits for devices whose hint lists `shared`).

### Mailbox ID and deposit token

- **ID instead of key:** The recipient signs in with its key (as always) and sets up a mailbox
  with an ID `id` (16 bytes) and a mailbox key `key` (32 bytes). The app derives both from a
  secret of its own and the node's key (HMAC-SHA256, `MeshUp-mailbox-id/1` and `MeshUp-mailbox-key/1`) –
  different for each node, unrelated to its own key. Deposits go to the ID; who the mailbox belongs to is something
  the node remembers only as an HMAC with a secret of its own (`owner`), so that only the owner picks up,
  acknowledges, and closes.
- **Token per contact:** The app gives each contact – only end-to-end encrypted, in the profile and in the node hint
  (`Payload.Nodes`) – the ID, a label (16 bytes, HMAC of the secret, the node, and the contact), and the token
  `HMAC-SHA256(key, "MeshUp-mailbox-token/1" ‖ label)` (16 bytes). The node verifies it with `key` without knowing
  the contacts: on deposit it sees only a label, no name and no key of the sender in the mailbox.
- **Revoking:** If the recipient blocks a contact, the app lists that contact's label in `revoked` the next time it
  sets up the mailbox – from then on `denied`. A new mailbox key (new secret, for instance after a reinstall)
  invalidates all tokens; the contacts get new ones with the next hint. If only the ID of the same owner changes, the
  contents move along with it.
- **Why this way:** Strangers without a token cannot deposit anything (the node only accepts valid tokens), a single
  contact fills at most its own quota, and revoking works per contact without the node learning the contact list, its
  size, or names; the tokens are created in the app without asking the node. Shared test vector:
  `test/mailbox.test.js` and `app/src/test/…/mesh/MailboxKeysTest.kt`.

### Limits (command line, defaults)

| Flag | Default | |
|---|---|---|
| `--mailbox on\|off` | **off** | off in the code, on in the systemd example (see below) |
| `--mailbox-days` | 7 | maximum retention (deleted afterwards; an envelope expires after 14 days anyway) |
| `--mailbox-mb` | 200 | all mailboxes together |
| `--mailbox-box-mb`, `--mailbox-box-items` | 20, 300 | per mailbox |
| `--mailbox-sender-mb`, `--mailbox-sender-items` | 8, 100 | per sender label in a mailbox – one contact cannot fill it alone |
| `--mailbox-envelope-kb` | 768 | one envelope (at most 768) |
| `--mailbox-boxes` | 10,000 | mailboxes |

In addition (in `src/mailbox.js`, in memory only): 60 deposits and 60 pickups per connection per minute, 64 MB
deposited and 200 new mailboxes per address (IPv6 per /64) per day, at most 16 MB picked up at the same time but not
yet handed to the network (4 MB per address, one pickup per connection; it ends if the recipient accepts nothing for
2 minutes); bulk deposits of at most 1024 entries, a blob of up to 768 KiB, an entry in it of up to 16 KiB. With the
bulk deposit the limits do not have to rise: a photo to 255 members takes up ~0.4 MB instead of ~52 MB. If something
is full, the node answers `full` and evicts nothing – the envelope stays with the sender and goes directly as soon
as that is possible. Mailboxes that are not renewed expire after 30 days, including their contents.

**Why off in the code:** With the mailbox, a node keeps messages for the first time (encrypted, until pickup).
Every operator should turn that on deliberately – it belongs in their privacy policy, and the space has to be
available. On `mesh-node1.3xd.eu` it is on (`deploy/meshup-relay.service`).

### Waking

If the owner gives its push address when setting up the mailbox and the node is allowed to wake it there ([Wake-ups
for the browser](#wake-ups-for-the-browser): `--wake-hosts`, own FCM addresses via `--fcm-hosts`), the node wakes it
after a deposit – immediately (at most every 30 s), then after 2, 10, and 30 minutes, 2, 6, and every 12 hours, as
long as something that wakes is waiting and it is not connected; after a pickup the schedule starts over.
Acknowledgments (`wake: false`) never wake. If the owner is currently connected, it gets `mbox-new` instead of a
wake-up. 404/410 from the push service: the address is forgotten until it provides a new one. If the node does not
wake (no allowed address), it tells the sender so (`wake: false`) – the sender then wakes it itself as before.

### What is stored

Under `<data>/mailbox/` (on messenger: `/opt/meshup_relay/data/mailbox`, directories 0700, files 0600, atomic:
temporary file, fsync, rename):

| File | Contents |
|---|---|
| `boxes.json` | per mailbox: ID, `owner` (HMAC of the key), mailbox key and push address sealed (XOR or ChaCha20-Poly1305 with a key derived from the node's private key – the file alone does not reveal them), revoked labels, expiry (rounded to days) |
| `<ID>/<envelope ID>.mbx` | one envelope: `MBX1` ‖ u16 length ‖ header as JSON (`at` deposit, `exp` deletion, `from` = HMAC of the label, 8 bytes, only for the quotas, `wake`, for a bulk deposit `blob` = blob ID) ‖ the envelope as the app sent it |
| `blobs/<blob ID>.blob` | blob of a bulk deposit (end-to-end encrypted), once for all entries that reference it; gone with the last one |

On startup, anything expired, half-written (`.tmp`), or broken, directories without a mailbox, entries without their
blob, and blobs without an entry are removed; an
unreadable `boxes.json` is set aside (its envelopes are then orphaned). Other files in the folder are left
untouched. Disk usage is at most `--mailbox-mb` plus a few kilobytes.

### Privacy – what the node sees

- **Stored:** per envelope its header (envelope ID, recipient tag, receipt hash, times – with the public key, the
  tag can be used to check who it is for), size, time of deposit, and a short form of the
  sender label; per mailbox the ID, the owner as an HMAC, and, if given, the push address. No content,
  no sender keys, no IP addresses. Deletion happens immediately after pickup, otherwise after `--mailbox-days`.
- **In operation (as with tunnels):** which signed-in key deposits and picks up – that is, that two devices are
  writing to each other, which the node sees with tunnels anyway – and the IP addresses of the connections. None of
  that is logged (no IDs, labels, keys, or addresses; only counts at startup and errors without any reference).
- **Statistics and status:** publicly only aggregate values (envelopes in the mailbox, space used,
  deposited/picked up); `curl -s http://127.0.0.1:47481` shows mailboxes, envelopes, bytes, and counters under
  `mailbox`.

### Setup

The unit in the repo starts with `--mailbox on --mailbox-days 7 --mailbox-mb 200`; the node creates `mailbox/` in
the data directory. Before deploying, check that 200 MB are free there (`df -h /opt`). Afterwards the log shows
"Postfach an (… Postfächer, … Umschläge …)" and the status `"mailbox":{…}`. Turning it off: `--mailbox off` – the
folder then stays in place and can be deleted (`rm -r /opt/meshup_relay/data/mailbox`).

## Directory (finding contacts)

Voluntary: In the app you can link your own phone number (prefilled from the SIM) and/or
email address. Anyone who has one of them in their address book finds you that way and can send a
contact request – the other side decides with "Add/Block", as with any request from
strangers.

**Identifiers** are formed by the app, not the node; plaintext never leaves the device:

- Phone number in E.164 format (`+4915123456789`, country code from SIM, network, or language),
  email address without whitespace and in lowercase
- Input `tel:+4915123456789` or `mail:max@example.org` (UTF-8)
- **Argon2id** (v1.3), salt `MeshUp-directory/v1` (fixed, with version), 8 MiB memory,
  2 passes, parallelism 1, 32 bytes → 64 hex characters
- Test vector: `tel:+4915123456789` → `8352cc0250e64575405d96cc0018ed12af3dbb325e8d7cb06d5a6d7faf7780ef`

The cost is chosen so that a phone checks the roughly 500 entries of an address book in a few
seconds (several cores in parallel), while each individual hash still costs memory and time.
Measured in the emulator (4 cores, 2 GB, release build, second app instance running alongside): 603 identifiers
in 5.5–6.3 s with three workers; without debug mode, ART manages about 16 ms per hash and
core there, debug builds are about three times slower.

Per entry, only the following is **stored** (see `src/directory.js`):

| Field | Contents |
|---|---|
| `slot` | HMAC-SHA256(secret, `id` ‖ identifier) |
| `owner` | HMAC-SHA256(secret, `owner` ‖ key), 16 bytes – who the entry belongs to |
| `sealed` | key XOR HMAC-SHA256(secret, `key` ‖ identifier) – readable only with the identifier |
| `expires` | expiry, rounded to whole days (UTC) |

The node derives the secret from its private key. The file alone therefore reveals
neither identifiers nor which devices are registered; it is written atomically (temporary
file, fsync, rename), and expired entries are dropped during cleanup (every minute) and on
loading. The node does not log requests or matches.

**Rules**

- Registration always applies to the key the control connection signed in with –
  nobody can change or remove someone else's entries.
- Whoever registers an identifier first keeps it as long as they renew (the app does that on every
  connection). Validity is at most 30 days; after that – or after removal – another
  key can register it. A registration lists all identifiers of the device (at most 4);
  missing ones are removed (e.g. after a change of number).
- Limits (defaults, `limits` in `src/relay.js`): 20 directory requests per connection
  per minute; 1000 identifiers per request; lookups of 5000 identifiers per key per day and
  10,000 per address per day (IPv6 per /64 – new keys cost nothing, addresses do);
  50 newly claimed identifiers per address per day (renewing does not count); at most 200,000 entries.
  The counters are kept in memory only.

**Limitations – honestly**

- **No verification of the number:** There is no SMS service. The node cannot check whether
  someone really owns the registered number or address. Countermeasures: whoever registers first
  and renews keeps the identifier; the app only suggests matches (nothing happens
  automatically), shows them as unverified, and the other side has to accept the request. The
  safety number remains the way to verify a contact. The app registers a manually
  entered number that does not match the SIM only after a notice (a local check that
  a modified client could bypass).
- **Brute force:** Phone numbers have few possibilities. Whoever operates the node (or
  has its private key and the file) could, with a lot of computing time, run all numbers of a
  country through Argon2id and thus recover registered numbers; the cost slows
  that down but does not prevent it. Roughly: one core manages about 150 hashes per second, so a
  machine with 16 cores about 2,500 – a billion numbers (roughly all mobile numbers of a
  large country) thus takes a few days, less with graphics cards. From the outside, the
  quotas limit lookups.
- **What the node sees in operation:** on registration the key and the hashes, on
  lookup the hashes from the requester's address book. Of that it stores only the
  directory above; a modified node could record more.
- Only those registered with the same node are found. When the feature is turned off, the app unregisters
  immediately at connected nodes and at the remaining registered ones on the next connect; nodes removed
  from the list forget the entry after 30 days at the latest.

## FCM wake-ups

In the background MeshUp sleeps and can be woken by push. The first choice is UnifiedPush (e.g. ntfy);
anyone who has no distributor installed can turn on Firebase Cloud Messaging (FCM) in the app. The
app then reports as its push address

```
https://mesh-node1.3xd.eu/fcm/<FCM-Token>
```

– like every push address, the address only goes to contacts in the encrypted profile. Whoever wakes POSTs
to the address as with UnifiedPush (body irrelevant, `TTL` and `Urgency` headers as with Web Push). Caddy
passes `/fcm/*` on to the node (HTTP only on `127.0.0.1`, `--fcm-port`), which sends, via
[FCM HTTP v1](https://firebase.google.com/docs/reference/fcm/rest/v1/projects.messages/send), a pure
data message `{t: "wake"}` with `android.priority` HIGH (with `Urgency: high` or when unspecified, otherwise
NORMAL), `ttl` = `TTL` (at most 1 h), and `collapse_key` "wake" – without a notification part. Google sees
the token and that a wake-up happens, no content and no senders. The node stores nothing.

**Authentication with Google:** JWT (RS256, `node:crypto`) with the service account key, token endpoint from
the JSON (`token_uri`), scope `firebase.messaging`; the access token (1 h) is reused until 5 minutes before
it expires. No npm dependencies.

| Response | Meaning |
|---|---|
| 200 | handed over to FCM (or one just went out to the same token – not twice within 3 s) |
| 202 | Google does not answer within 4 s; the wake-up continues |
| 404 | token invalid (characters/length, `INVALID_ARGUMENT`, `SENDER_ID_MISMATCH`) – the sender forgets the address |
| 410 | token unregistered (`UNREGISTERED`) – likewise; the node remembers that for an hour |
| 429 | too many wake-ups or FCM quota exhausted, with `Retry-After` |
| 502 | other error at Google |
| 503 | no service account configured |

**Limits** (`limits` in `src/fcm.js`, in memory only): 30 wake-ups per token per minute,
120 requests per sender address per minute (IPv6 per /64; behind Caddy from `X-Real-IP`), 1200 per minute
in total. Tokens: `[A-Za-z0-9_:.-]`, 20–1024 characters.

**Service account** – the node looks in this order:

1. `--fcm-credentials <file>` or `MESHUP_RELAY_FCM_CREDENTIALS`
2. `$CREDENTIALS_DIRECTORY/meshup-fcm.json` (systemd, `ImportCredential=meshup-fcm.json` in
   [deploy/meshup-relay.service](deploy/meshup-relay.service))
3. `<data>/firebase-service-account.json`

If the file is missing, the log reports that once, the endpoint answers 503, and the node keeps running normally;
it picks up a file added later within a minute at the latest (with systemd: restart the service).

### Setup (node on messenger, Caddy on the router)

1. Firebase console → Project settings → Service accounts → "Generate new private key".
2. Store the JSON on messenger as a systemd credential – the service gets it under
   `$CREDENTIALS_DIRECTORY`, the file itself remains reserved for root:
   ```bash
   install -m 600 -o root -g root firebase-service-account.json /etc/credstore/meshup-fcm.json
   ```
3. Update the node (`./deploy/install.sh` – the unit starts with `--fcm-port 47482` and
   `ImportCredential=meshup-fcm.json`); the log then shows "FCM: Dienstkonto für Projekt … geladen".
4. Caddy (on the router): copy [deploy/meshup-fcm.caddy](deploy/meshup-fcm.caddy) to
   `/etc/caddy/conf.d/services/messenger/` (certificate: wildcard `*.3xd.eu`), then
   `caddy validate --config /etc/caddy/Caddyfile && systemctl reload caddy`. The file also contains the
   `/ws` route for the WebSocket endpoint (`stream_close_delay` requires Caddy ≥ 2.6 – with an older one, leave
   out the line).
5. Check: `curl -si -X POST https://mesh-node1.3xd.eu/fcm/ungueltig` → 404;
   `ssh messenger curl -s http://127.0.0.1:47481` shows `"fcm":{"ready":true,…}`.
6. Check the WebSocket (the unit starts with `--ws-port 47483`):
   `curl -si https://mesh-node1.3xd.eu/ws` → 426; with a foreign origin
   `curl -si -H 'Connection: Upgrade' -H 'Upgrade: websocket' -H 'Sec-WebSocket-Version: 13' -H 'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==' -H 'Origin: https://evil.example' https://mesh-node1.3xd.eu/ws`
   → 403, with `Origin: https://meshup.3xd.eu` → 101. No firewall rule is needed (localhost only).


## Gateway (optional)

Instead of the node, the same code can start a **bridge gateway**: a MeshUp participant of its own with
key B that connects a self-hosted bridge (`meshup-bridge`, separate repo, Go, AGPL – WhatsApp to begin
with) to **one** MeshUp account. The node itself remains unchanged; the gateway is a
separate process that signs in to the node like an app. Background and plan: plan "MeshUp-Bridges"
§5.1, §5.9, §7, §10 P2.

```
meshup-bridge ──(Unix socket, CBOR, seq/ack)── gateway ──(mesh node tunnel/LAN, Noise)── devices of account A
```

**Why in the mesh node code:** The gateway needs the same building blocks as the node and the tests – Noise,
the relay client (`src/client.js`), the frames of the control channel – and on top of that the MeshUp protocol
core in JavaScript (`src/mesh/`). One package, no dependencies, one test run (`npm test`); it is started
through the same entry point with `--gateway` (`src/gateway/main.js`), but runs as a separate service on a
different machine (bridge host `messenger`) and does not open any port of the node. `deploy/install.sh` for the
node does not copy `src/gateway/` and `src/mesh/` along.

```bash
node src/index.js --gateway run --data ./data-gateway --node mesh-node1.3xd.eu:47480 \
     --bridge-socket /run/meshup-bridge/link.sock --name MeshUp-Bridge [--listen 0.0.0.0:47591] [--compat on]
node src/index.js --gateway pair [--replace]        # pairing link and QR code (qrencode), valid for 10 minutes
node src/index.js --gateway status                  # state as JSON (via the control socket)
node src/index.js --gateway notify "Maintenance at 10 pm"   # text to all of the owner's devices (wakes)
node src/index.js --gateway reserve                 # tenant: link/QR for another account (see "Tenants")
node src/index.js --gateway tenants                 # tenants as JSON; tenant-delete <id>, open on|off
```

Further flags are in the header of `src/gateway/main.js` (also as `MESHUP_GATEWAY_<NAME>`, e.g.
`MESHUP_GATEWAY_BRIDGE_TOKEN`). Multiple bridges (one network per bridge instance): see "Multiple bridges" below.

### Pairing and authorization

- `pair` generates a one-time secret (16 bytes; only its hash is stored) and prints:
  `meshup://bridge?k=<B>&s=<secret>&a=<addresses>&n=<name>&v=1` for apps with bridge support (they
  send `NetPair`), and – as a transition – the ordinary contact card `meshup://add?k=<B>&n=<name>` together with the
  code `/pair <secret>`, which you send to the new contact as the first message.
- Whoever sends a valid secret first becomes the **owner** (account A). Five failed attempts or 10 minutes
  use up the pairing; a new one with an owner already bound only with `--replace`.
- After that, the gateway only accepts from A itself and from the devices on A's **validly signed device list**
  (XEdDSA, versions, consent of every device, revocations as in `DeviceListRules`). Revoked devices – including
  ones that have disappeared from the list – are rejected permanently. The list arrives as with any contact: as a
  payload, as a `DEVICES` frame, or in the sender wrapper (`mdd`) of a secondary device.
- For A, the bridge is a **contact, not a device** (plan §4.4): it is not on A's device list –
  otherwise all of A's contacts would seal for it as well – but it gets the list like any contact.

### Reachability and delivery

- **Mesh node** (outbound, no inbound ports): control connection with key B, `watch` on A's
  devices; if one is there, the gateway sets up a tunnel (like the app: smaller key first,
  otherwise after 4 s; at most every 30 s per device). It always accepts tunnels that a device asks for.
  **LAN** optionally with `--listen`: enter it in the app under "Nearby → Connect by address";
  the gateway does not do mDNS advertising. It resolves duplicate connections by the app's rule.
- **Fan-out:** every event as a separate envelope to each effective device of A (multi-device wrapper `md` with
  the list version; without a list exactly one envelope to A), Noise X, padding, receipt (`DONE`).
- **Queue per device** in `queue/`, encrypted (ChaCha20-Poly1305, key derived from B),
  until the receipt or for 14 days; at most 20,000 envelopes or 512 MB per device, silent ones are dropped first.
  When a device comes back, they go directly over the new connection; the envelopes of the owner's other
  devices are listed in the inventory (devices with forwarding take them along).
- **Wake-up:** If a device is asleep and something that wakes is waiting, the gateway POSTs to its push address
  (from the profile, sender wrapper, or link profile – ntfy/UnifiedPush or the node's FCM address, all the same
  to the gateway; it needs no Google services): body `wake`, `TTL: 60`, `Urgency: high`, at most
  every 30 s per device. Muted chats, status updates, history, and chat and contact states never wake. 404/410
  forgets the address. https only (`--wake-insecure` for local tests), optionally only to `--wake-hosts`. If the
  device has already received an envelope but not acknowledged it (it fell asleep again right away, or the app
  cannot process it), the gateway wakes it on that envelope's account only after 1, 5, 15, and 60 minutes, then no
  more – previously the check woke it every minute until the envelope expired after 14 days. New waking content
  wakes as always, and a receipt restarts the count.

### Bridge link and payloads

- Client of the bridge link (`src/gateway/bridgelink.js`, protocol: `docs/bridge-link.md` of the bridge):
  `MSHB` 0x01, frames with CBOR (core deterministic), `hello` with instance and last `seq`. Durable
  messages are first taken into the queues and then acknowledged (`ack`); after interruptions
  the bridge replays from `lastSeq`, and on a new instance or a gap the gateway fetches a snapshot.
  The gateway fetches an event's media as soon as it arrives (at most six messages ahead, concurrently per
  event), but delivery still follows the bridge's order. `media.get` carries `max` (bytes): a bridge that
  knows it answers with `too_large` when exceeded; with an older one the gateway stops listening at the limit.
  Sends are idempotent via `txn` (= message ID) and survive a restart (`hot.json`).
- Devices with `Hello.FEATURE_NETWORKS` (32, the app has announced it since bridge support, P3) get the
  new payloads `NetHello` (with `owner`, the bridge's owner ID), `NetState`, `NetChat`, `NetGhost`,
  `NetEvent` (content = existing payload, ID = event ID), `NetReceipt`, `NetAck`, `NetBackfill`,
  `NetLoginStep`, `NetResult`, and typing as frame `NET_SIGNAL` (0x32), and new devices a snapshot; pairing
  is confirmed to them with `NetResult("net-pair")` instead of the greeting as text; coming back are `NetSend`,
  `NetRead` (mirrored to the owner's other devices), `NetLogin*`, `NetCommand`, `NetPair`, `NetUnpair` (schema:
  `Payload.kt`). Older apps do not know the types, silently discard them, and still acknowledge – they do not
  get them anyway (for testing: `--net-devices all`).
- **Media (P5, `src/gateway/media.js`):** The gateway fetches images, stickers, and voice messages of up to 600 KiB
  immediately (`media.get` with `noRequest`) and puts them into the message – as a CBOR byte string that all apps
  with Net* payloads can read. Larger media and everything in the history become a **file offer on demand**: its own
  key, without block hashes (the app verifies via the AEAD tag), with a thumbnail from `media.thumb`. Only when
  a device asks for it via `FILE_QUERY` (setting "Load media immediately" or a tap) does the gateway fetch the
  medium from the bridge, encrypt it block by block like `FileTransfers` into its store, and serve
  `FILE_HAVE/REQUEST/CHUNK` – only once for all of the owner's devices. If the network no longer has it, the
  requesting device learns that as `NetResult("file:<id>")` (`media_expired`); `NetCommand media_request` requests
  it again from the phone (`media.get` with `request`). If the phone does not answer right away (WhatsApp: often only
  once the app is open there; the bridge waits just 30 s), the answer is `state: "waiting"`: the gateway keeps waiting
  for up to 24 h, asks again at intervals (1, 2, 5, then every 15 min, every minute while the chat is open), and tells
  all of the owner's devices (`NetResult("file:<id>")` ok) as soon as the medium is there; after that `media_expired`
  again. Since autumn 2026 the WhatsApp phone encrypts re-uploaded old media with a new key no linked device learns – they
  no longer match the message. So instead of `media_expired` (for which the app shows "request from phone") devices get
  `media_phone_only` with the (German) text "nur noch in WhatsApp auf dem Handy …"; `mediaPhoneReupload` restores the
  request path. Offers nobody fetched for 30 days move from the index into an
  archive (`media/archive.jsonl`) and come back as soon as a device asks after all; for offers from before that (until
  December 2026 they were lost and old pictures stayed at 0 %), `NetCommand media_restore` restores the offer – the
  device names file ID, key, and message, the bridge the address (`media_locate`, Bridge-Link 1.31, WhatsApp so far).
  Media from the devices: photo and voice message from the
  message; file offers (video, document, long voice message) are downloaded by the gateway from the device like a
  recipient would; then `media.put`/`media.chunk` and `net.send` with the URI. GIF, WebM, and QuickTime only go as
  video if the bridge reports ffmpeg, otherwise as a file.
  The echo to the owner's other devices carries the original (the same file). The app fetches profile and group
  pictures with `NetCommand avatar` (response with Base64); the gateway keeps them in its store as well.
  **Stickers** (bridge link 1.1 `NetContent.sticker`/`media.kind: sticker`, since 1.16 `sticker.v1` with `stickerMeta`
  and Lottie) arrive as `Payload.Message.sticker` (`StickerInfo`): WebP, with Discord also PNG/APNG and GIF, inline
  like images, without text, with `id` = SHA-256 of the bytes, emoji, description (`label`), and pack from
  `stickerMeta`, and `animated` from `stickerMeta`, otherwise detected from the image (WebP VP8X bit 0x02, APNG
  `acTL`, GIF with a loop); `w`/`h` as given by the bridge (often a display size). If too large or in the history,
  as an offer with `sticker` (`id` only if the gateway already had the bytes). Lottie (`application/x-lottie+json`,
  unpacked, without `size`) is fetched by the gateway in full right away (limit of 2 MiB when fetching) and offered
  as "sticker.json", with the still image from `media.thumb` if available and the text "Sticker" for older apps; in
  the history without a size, when too large, and in old formats (`video/lottie+json`, `application/was`, gzip) the
  description "😀 Sticker" remains. Reading is tolerant (`sticker` also as an object, `emojis` as a list,
  `pack {id, name}`, numeric IDs). Stickers from the devices (WebP in `image` or as an offer) go as
  `sticker: true` with `media.kind: sticker`, 512 × 512, without text, with `sticker.v1` including `stickerMeta`
  (emoji, `label`, pack, creator, animated); the gateway rejects Lottie. The echo carries the sticker as the device
  sent it – even if the bridge sent an image. Whether the chat accepts stickers
  is decided by the bridge (`caps.stickerSend`; the gateway passes the capabilities on to the app unchanged).
- **Threads** (bridge link 1.17, `thread.v1`, like Matrix `m.thread`): `Payload.Message.thread` (ID of the root, in
  the network its event ID) and `replyFallback` (`replyTo` is only the fallback for devices without threads, Matrix
  `is_falling_back`) ⇄ `NetContent.thread`/`replyFallback` – on text, media, cards, stickers, and polls. The gateway
  passes both on only with `thread.v1`: without it, only `replyTo` goes out from MeshUp (the fallback reply the app
  sets; if it is missing, the root), and `thread` from the network stays at the gateway (the app sees an ordinary
  reply). A thread message from the network without `replyTo` gets the root as its fallback. Whether a chat supports
  threads is in `caps.thread` (unchanged to the app); compatibility mode knows no threads (fallback reply).
- **History:** `net.backfill` silently and split into envelopes; nothing in it is fetched immediately. Connected
  devices get the progress ("12 of 40 chats") as `NetSync`, after 20 s without new history with `active: false`.
- **Status (P6, bridge link 1.2):** The contacts' status updates arrive in the status chat (`NetChat` with
  `kind: status`) as `NetEvent` with `Payload.Story` – text with background (ARGB as a Kotlin Int) and font
  (0 normal, 1 serif, 2 script), an image of up to 600 KiB within the status, larger images and videos as a file
  offer on demand with a thumbnail. They **never wake** (silent, like MeshUp status updates) and come along with the
  next contact; the envelope only lives as long as the status (24 h from the network's time), and the gateway does
  not deliver expired ones in the first place. Deleted status updates arrive as `Delete`, views of your own status
  updates as `NetReceipt` with the ghost as the reader. The devices send their own status updates as `NetSend` with
  `Payload.Story` into the status chat (photo or video uploaded beforehand as with messages); replies to a status
  are ordinary messages with `replyTo` = status, and "seen" is
  `NetRead` in the status chat (mirrored to the owner's other devices).
- **Online status (bridge link 1.4, `presence.v1`):** Devices report with frame `NET_WATCH` (0x34, `NetWatch`) that
  someone is currently looking at a network chat (repeated every 30 s, otherwise forgotten after 75 s; ends with the
  connection). Aggregated across all devices, this results in `net.cmd presence {chatId, active}` to the bridge – on
  with the first device, refreshed every 30 s, off with the last; on again right after the bridge reconnects. Its
  `net.presence` goes as frame `NET_PRESENCE` (0x33, `NetPresence`) **only to connected devices**: it never wakes,
  and nothing is kept for sleeping devices. A device that opens a chat that is already being watched gets the most
  recently reported state (at most 10 min old, in memory only). Without `presence.v1` at the bridge, the gateway
  sends none of this.
- **Link preview (bridge link 1.7, `preview.v1`):** `NetContent.preview` ⇄ `Payload.Message.link` (`LinkPreviewInfo`).
  With WhatsApp the sender sends the preview along; recipients do not generate any. From the network, the gateway
  fetches the preview image via `media.get` (up to 160 KiB, the app scales it down) and puts it into the message, in
  the history without an image. From MeshUp, it uploads the preview image beforehand via `media.put` and sets
  `preview.image` to the URI; if that fails, the preview goes without an image. Only on pure text messages, only if
  the link is in the text, only to a bridge with `preview.v1`.
- **Link preview on text status updates (bridge link 1.10, `statuspreview.v1`):** the same in the status chat –
  `NetContent.preview` on the content "story" ⇄ `Payload.Story.link`, only on text status updates (not on photos and
  videos), image via `media.get` or beforehand via `media.put`. The gateway lists `statuspreview.v1` in the hello;
  from MeshUp the preview only goes to a bridge that lists it too.
- **Albums (bridge link 1.8, `album.v1`):** `NetContent.album` (`id`, `index`, `count`, `videos`) ⇄
  `Payload.Message.album` (`AlbumInfo`), only on photos and videos. From the network, the parts of an album carry the
  same ID (the app shows them as a grid, even if parts arrive later); captions without a medium get no album. From
  MeshUp, `album` only goes to a bridge with `album.v1`, including `count`/`videos` from the app – the bridge uses
  that to announce the album in the network before the first part. The gateway holds back later parts of an album
  until the earlier ones have gone to the bridge (at most 5 min) so that the order in the network is right.
  Documents never belong to an album.
- **Calls (bridge link 1.9, `call.v1`):** The bridge reports every state of a call as `net.event` with
  `NetContent.type: call` (`NetCall`: `id`, `state` ringing/accepted_elsewhere/rejected/missed/ended/failed, `video`,
  `group`, `startedAt`, `durationMs`, `elsewhere`). The gateway passes it to the devices as `NetEvent.call` (it
  discards invalid ones); older apps skip the field, so for them it attaches a notice to the **first** event of a
  call (`NetNotice` "call", a readable line such as "Eingehender Sprachanruf"; it remembers in memory which calls
  already had one). Only "missed" comes without `silent` and wakes; compatibility mode shows missed calls as the
  line "📞 Verpasster Sprachanruf". The gateway lists `call.v1` in the hello – only then does the bridge drop its
  English notice.
- **Taking calls in MeshUp (bridge link 1.15, `call.v2`, call link 1.0 – [docs/call-link.md](../docs/call-link.md)):**
  The bridge itself speaks the app's call protocol (`CallSignal`, `CALL_AUDIO`). If its hello lists
  `calls {socket, …}`, the gateway additionally connects to this **call link** (a separate Unix socket per bridge,
  `MSHC` 0x01, frames `u32 len | kind | body`) and passes `CALL_SIGNAL`/`CALL_AUDIO` frames through between the
  devices (only owner devices with hello bit 64) and the chat's bridge; it translates chat IDs when two bridges
  collide. Without a matching bridge it declines on its own (`REASON_NET_UNAVAILABLE`, or `REASON_DECLINED` for
  older apps, instead of ringing into the void for 45 s). It reports the devices to the bridge (connected,
  capabilities, wakeable), wakes urgently at its request (5 s lockout, TTL 30, tunnel immediately), and, as long as
  a device is on a call, holds back bulk traffic to it (envelopes ≤ 32 KiB/s, large ones and `FILE_REQUEST` only
  afterwards, saving less often); the event loop delay is then in the log and under
  `status.calls`. It passes `NetCall.here` (taken in MeshUp) through. Flag `--call-socket auto|off|<path>` per
  bridge (default `auto`: path from the hello).
- **Commands** (`NetCommand`, passed through to the bridge): `contacts`, `resolve_identifier`, `create_dm`,
  `backfill`, `ghost_info`, `mute`, `pin`, `archive`, `mark_unread`, `status_chat`, `block`, `search_users`; answered
  by the gateway itself: `avatar`, `media_request`, `media_restore`.
- Flags: `--media-max <MiB>` (default 2048), `--media-ttl <days>` (default 14; after that a medium is fetched
  from the bridge again when needed).
- **Cookie login (bridge link 1.11, `cookielogin.v1`):** The gateway lists `cookielogin.v1` in the hello and passes
  the new fields of a `net.login` step on 1:1 as `NetLoginStep`: `userAgent`, `waitForUrl` (regex), `extractJs`,
  `hidden`, and per field `required` and `sources` (`type` cookie/local_storage/request_header/request_body/special,
  `name`, `cookieDomain`, `requestUrlRegex`). The values come back as `NetLoginSubmit.cookies` (key = field ID).
  Without these fields (older bridge) the encoding is exactly as before.
- **Managing members (bridge link 1.14, `member.v1`):** `NetCommand member` with `args {chatId, member, action,
  reason?}` (`member` = ghost ID from `NetChat.members`, `action` = `kick`, `ban`, `unban`, or `invite`) goes
  unchanged to the chat's bridge; the response is `{chatId}`, and the new state arrives as `NetChat` (banned members
  with `membership: ban`). What the network allows is in `caps.member_actions`. A bridge without `member.v1` does
  not get the command – the gateway answers with `unsupported` itself.
- **Blocking (bridge link 1.21, `block.v1`):** `NetCommand block` with `args {chatId, block, reportSpam?}` (`chatId` =
  one-to-one chat) goes unchanged to the chat's bridge, the response `{chatId, blocked}` back; the new state arrives
  as `NetChat.blocked` (from `net.chat` `blocked: true`, missing = false – without the field the bytes are as
  before). Whether a network supports it is in `networks[].caps.block` or `blockSpam` ("Also report"), `no_unblock`
  in the chat capabilities. Deadline 60 s.
- **User search (bridge link 1.21, `search.v1`):** `NetCommand search_users` with `args {network, login?, query}` goes
  to the network's bridge, the response `{results: [{ghostId, remoteId, name, identifiers, avatar?, isBot?,
  chatId?}]}` (at most 50, like `contacts`) back; the gateway translates the `chatId` of an already existing
  one-to-one chat like any chat ID. Networks with `networks[].caps.search`. Deadline 60 s. Without `block.v1` or
  `search.v1` at the bridge, the gateway answers with
  `unsupported` itself.
- **Bridge link 1.22 to 1.29** (the gateway speaks 1.29, `MINOR` in `src/gateway/bridgelink.js`): 1.22 `editmedia.v1`
  (HD version or new medium via an edit), 1.23 `community.v1` (managing communities; commands without a chat go to a
  bridge whose network supports them according to `caps.communityCmds` – [docs/communities.md](../docs/communities.md)),
  1.24 `viewoncesend.v1` (sending "View once" – [docs/viewonce-send.md](../docs/viewonce-send.md)), 1.25 `readonly.v1`
  (write permissions), 1.26 `communitymembers.v1` (viewing and inviting members of a community), 1.27 `spaceinvite.v1`
  (invitations to spaces as a request), 1.28 `groupinvite.v1`, `viewonceunavailable.v1`, and `threadreplies.v1`
  (WhatsApp: invitations to groups as a card with `join_invite`, view-once only on the phone, comments in
  announcement groups), 1.29 without a feature of its own (`remove` in `caps.communityCmds`, pictures of groups not
  joined in `community_groups`). Commands
  whose feature the chat's bridge does not list are answered by the gateway
  itself with `unsupported` (table in `src/gateway/bridges.js`); details in [docs/netze.md](../docs/netze.md) and
  [docs/communities.md](../docs/communities.md).
- The app side (Connected networks, login renderer, network chats, routing switch for `x:` IDs) is described in
  [docs/netze.md](../docs/netze.md).

### Multiple bridges (e.g. WhatsApp and Snapchat)

The bridge link is network-neutral, but a bridge instance serves one network. For a second network, a second
instance runs with its own socket, token, `seq`, and instance; the gateway connects to both
(`src/gateway/bridges.js`) and still shows the devices **one** bridge.

```bash
# as before: one bridge ("main") on the default socket, token from MESHUP_GATEWAY_BRIDGE_TOKEN
node src/index.js --gateway run …
# two: the existing one first and without a name, the second with a name
node src/index.js --gateway run … --bridge-socket /run/meshup-bridge/link.sock,snapchat=/run/meshup-bridge-snapchat/link.sock
MESHUP_GATEWAY_BRIDGE_TOKEN=…            # token of the first bridge (as before)
MESHUP_GATEWAY_BRIDGE_TOKEN_SNAPCHAT=…   # token of the bridge "snapchat" (name in uppercase, "-" → "_")
--bridge-token-file snapchat=/path       # or from a file (systemd LoadCredential); without a name: the first
```

- **Name:** a–z, 0–9, "-", "_"; an entry without a name is called `main`. The name is the key of the bridge's state
  in `state.json` (`bridges.<name>`: socket, instance, `lastSeq`, last hello). If a bridge is renamed, its
  state finds it again via the same socket. The first bridge gets requests without a hint to a network (older apps).
- **Migration without re-pairing:** On the first start with the new code, the state of the one bridge (`link`,
  `bridge` in `state.json`) moves under the bridge that used to be the only one (`main`, or the one whose name is its
  network, otherwise the one on the default socket); all chats, logins, and pending sends belong to it. Instance and
  `lastSeq` stay – the bridge only replays what had not been acknowledged yet, and no snapshot is needed.
  `owners.json`, queues, and media are left untouched. In the log: "Zustand der bisherigen Bridge übernommen als
  Bridge „main“".
- **One bridge for the devices:** one `NetHello` with the networks of all bridges (including one that is currently
  disconnected, from its last hello), `features` = what at least one lists, `connected` = at least one connected,
  `upstream` combined. Logins, chats, and ghosts come in one mirror; `origin` in `state.json` remembers which bridge
  reports a chat or login.
- **Routing:** Sends, reads, typing, online status, and chat commands go to the chat's bridge, `net-logout` and
  commands with `login` to the login's, `net-login-start` to the bridge with the given `network` (without a network:
  the one with the flow), `net-login-submit`/`-cancel` to the bridge of the process, ghost commands to that of the
  ghost's network, media and profile pictures to the bridge that issued the URI. `contacts` without a network asks
  all connected bridges and returns the contacts combined. Without a hint: the first. An unknown chat yields
  `no_such_chat`, a foreign network
  `bad_request`.
- **Features per bridge:** What a bridge has not listed in its hello does not go to it – commands (`cmd.chat`,
  `ghost.info`, `favorites.v1`, `presence.v1`, `status.v1` …) end with `unsupported` and the network in the text
  ("Das kann die Bridge für Snapchat nicht (cmd.chat)"); status updates without `status.v1`, polls and votes without
  `rich.v1`, and media without `media.v1` are rejected by the gateway right away; link previews and albums simply go
  without when the feature is missing.
- **Network-specific things only for their network:** Voice messages are repackaged into clean Ogg Opus only for
  WhatsApp, "every Ogg audio is a voice message" applies only to WhatsApp, `ffmpeg` (GIF/WebM as video) follows the
  `caps` of the chat's network.
- **Failure of a bridge:** The others keep running. Requests to the missing one end with `network_error` "Bridge für
  Snapchat nicht verbunden", sends wait in the outgoing list. If it is gone for 30 s, the devices get its logins as
  `BRIDGE_UNREACHABLE` (the app shows "interrupted"), afterwards the latest state again.
- **Chat IDs:** The bridge derives them from portal ID and recipient, without the network – they are practically
  never the same across networks, but it is not impossible. If a bridge reports an ID that belongs to another one,
  and it is a chat of a different network, it gets a fixed ID of its own in the gateway (`aliases` in `state.json`,
  in the log "Chat-ID … gibt es schon bei Bridge …"); the bridge continues to get its own in requests. Existing chats
  keep their ID.
- `meshup-gateway status` shows every bridge under `bridges` (connected, networks, features, instance, `lastSeq`,
  logins, chats, aliases); `bridge` remains the first. Compatibility mode prefixes the lines with `[WA]` or
  `[Snapchat]`.
- Further MeshUp accounts: see "Tenants" – per tenant a gateway of its own with its own data folder and all bridges
  that support tenants (one child process of the bridge per network, as soon as the tenant logs in there).

### Tenants (additional MeshUp accounts, all networks per account – bridge link 1.18 `tenant.v1`)

A bridge instance with `tenants.enabled: true` (bridge repo, `docs/mandanten.md`) starts a separate child process
with its own database and its own link socket for every additional MeshUp account ("tenant"). **A tenant is one
MeshUp account across all networks** – as with the owner: one pairing, one key B_i, one bridge in the app; under
"Connected networks" all networks are listed, and the user logs in to the ones they want. Per tenant, the gateway
keeps a **gateway instance of its own in the same process** (`src/gateway/tenants.js`, `TenantManager`): its own
key, its own data folder `<data>/tenants/<id>/`, no control socket, and in it every bridge of the main gateway that
lists `tenant.v1` – initially **sleeping**: no child process, no link, its hello is a template made from that of the
owner bridge (networks, login flows, caps, features without calls). The bridge only creates a network's child
process when the tenant logs in there; networks the tenant never uses cost nothing. All bridges use the same tenant
ID. The **owner** – the one account that existed so far – remains completely unchanged (no re-pairing, same files).
The app needs nothing new: the pairing link is the same
(`meshup://bridge?k=B_i&s=…&a=…&n=…&v=1`), and to it the tenant bridge is just another bridge.

```
/bridge page ──provision.sock───┐                       ┌─ owner links: tenant.create/delete/list ──► bridges (owner)
meshup-gateway reserve ─control─┴─► TenantManager ──────┤
                                    gateway per tenant  └─ tenant links (own tokens) ◄── child processes "-tenant <id>"
                                    (all networks, sleeping          (only networks the tenant has logged in to)
                                     until login)
```

- **Bridge link 1.18:** The gateway always lists `tenant.v1`; if the bridge lists it too, its hello carries
  `tenants {max, used}`, and there are the requests `tenant.create {id}` → `{id, socket, token}` (error `capacity`),
  `tenant.delete {id, logout}` → `{}` (with `logout` up to ~75 s, the gateway waits up to 90 s), and `tenant.list` →
  `{max, tenants: [{id, createdAt, running, restarts}]}`. `tenant.v1` applies only between gateway and bridge; the
  devices do not see it. Without `tenant.v1` at the bridges everything is as before.
- **Seats:** `--tenant-max <n>` (default 15) limits the tenants (accounts) at the gateway; ones being deleted no
  longer count. A bridge's `tenants.max` only limits how many of them are logged in to its network at the same time
  (the gateway's own count of the tenants with a child process there, checked on wake-up; the bridge has the last
  word with `capacity`).
- **Reserving:** `meshup-gateway reserve [--ttl <min>]` (operator; prints link and terminal QR like `pair`; a
  bridge name after it is ignored) or the page via `provision.sock`. Prerequisite: at least one bridge with
  `tenant.v1` connected, one seat free under `--tenant-max`. For the page additionally `open` (kill switch
  `meshup-gateway open on|off`, persisted), at most 10 open reservations and 30 reservations per hour – the operator
  is not bound by that. Then: ID (16 hex) → instance with all bridges sleeping → pairing (default 30 min). Nothing
  is created at the bridges at this point yet. Name in the app: `--tenant-name` (default "MeshUp-Bridge"; a
  `{network}` from v1 becomes
  "MeshUp").
- **Pairing:** as with the owner. After a valid secret, the instance asks the hook `accountAllowed`: not the owner
  of the main gateway and no other bound tenant with the same account – otherwise `NetResult` `net-pair` with error
  code `taken` (the app shows the message), and the pairing stays open for another account. `tenants.json` contains
  only the SHA-256 of the account. The NetHello lists all networks; sleeping bridges count as reachable as long as
  the owner link to them is up (`connected`).
- **Waking up:** `net-login-start` for a network of a sleeping bridge → `tenant.create {id}` on the owner link of
  that bridge → socket and token in `tenants.json` → the instance starts the link to the child process, waits at
  most 30 s for the connection, and passes the login start on. Errors go to the device as `net-result`: all seats of
  the network taken → code `capacity`, "Für <Netz> sind gerade alle Plätze belegt – bitte später noch einmal";
  bridge unreachable → `network_error` as usual. Other requests to a sleeping bridge do not wake it: commands get
  `not_logged_in`, contacts an empty list. After a restart, woken bridges run normally, the rest keep sleeping.
- **Deadlines** (checked every minute, across all networks): reservation expired → delete (without logging out).
  Bound, but not logged in to any network for **6 h**, logged out of all of them for **7 days**
  (`LOGGED_OUT`/`BAD_CREDENTIALS`; advance warning one day before; a single login is enough), or no sign of life
  from any device for **30 days** (advance warning on day 23; every connection of a device counts) → notice to the
  devices (wakes), deletion happens after delivery or 10 min after it at the latest – with logout from all networks
  (WhatsApp: the linked device disappears on the phone). If things are fine again in the meantime (login, sign of
  life), the deletion is canceled. "Unpair" in the app (`net-unpair`) deletes immediately (after the receipt),
  including logout.
- **Deleting:** `deleting` (persisted) → stop the instance → `tenant.delete` to every woken bridge (each one that
  confirms it drops out of `bridges`; the rest are retried until they confirm – an owner link may be gone at the
  moment) → data folder gone → entry gone. Operator: `meshup-gateway tenant-delete <id> [--keep-login]`.
- **Reconciliation** after every connect of an owner link: tenants that only the bridge knows, or that according to
  `tenants.json` have not been created there at all (crash between `tenant.create` and saving), are deleted there by
  the gateway (with logout); entries the bridge is missing are created anew (empty child process, new token – the
  instance reconnects, the logins of this network count as logged out, the user gets a notice and logs in again; in
  the log "fehlt bei der Bridge"). In addition, sleeping bridges get the fresh template (changed networks or flows →
  new NetHello); if a bridge lists `tenant.v1` only now, running instances restart with it.
- **`tenants.json` version 2:** per tenant `bridges: {<name>: {socket, token, createdAt}}` (the woken bridges)
  instead of `bridge` and `link` from version 1. The gateway rewrites version 1 entries on loading (`bridges =
  {[bridge]: link}`, name and network are dropped – all tenants are named after `--tenant-name`); a reservation
  without a link (crash in v1) is deleted, at its bridge too.
- **`meshup-gateway tenants`:** JSON with `free`/`max` and per tenant ID, state, name, start of the key, times,
  login yes/no, the networks created (`networks`, `bridges` with connected yes/no), number of devices – without
  accounts and tokens. `status` lists under `tenants` the numbers, `free`/`max`, and the networks with their free
  seats; the `status` of an instance marks sleeping bridges with `sleeping`.
- **`provision.sock`** (`--provision <path>`, default off; `--provision-group`, mode 0660) – only for the server of
  the page, one JSON line in, one back:
  `{"cmd":"capacity"}` → `{"ok":true,"open":true,"free":12,"max":15,"networks":[{"network":"whatsapp","name":"WhatsApp","free":5,"max":5},…]}`
  (`free`/`max`: tenants at the gateway, `free` 0 as long as no bridge with `tenant.v1` is connected; `networks`:
  the networks of the connected bridges with `tenant.v1`, per network the free seats according to `tenants.max`
  minus those created there);
  `{"cmd":"reserve"}` (a `bridge` field is ignored) → `{"ok":true,"link":"meshup://bridge?…","expiresAt":<ms>,"name":"MeshUp-Bridge"}`
  or `{"ok":false,"error":"full"|"closed"|"busy"|"rate"|"unknown"}` (`unknown` = no bridge with `tenant.v1`); an
  unreadable or different request → `{"ok":false,"error":"bad_request"}`. No IDs, accounts, or tokens; more than
  1 KiB without a line ending closes the connection. With `--tenants off`: `capacity` with `open: false`,
  `free`/`max` 0 and without networks,
  `reserve` → `closed`.
- **Flags:** `--tenants on|off` (default on – does nothing without `tenant.v1`; off: instances do not start,
  `tenants.json` stays), `--tenant-max <n>` (default 15), `--tenant-media-max <MiB>` (media per tenant, default
  256), `--tenant-name <name>`, `--provision`, `--provision-group`.
- **Operation:** drop-in [deploy/gateway/tenants.conf](deploy/gateway/tenants.conf) (`install.sh messenger tenants`):
  heap via `NODE_OPTIONS` (rule of thumb: 128 MiB + 16 MiB per logged-in network of a tenant, there 704 MiB for up
  to 35; MemoryHigh/Max 1152M/1600M), `SupplementaryGroups=meshup-provision`, a second runtime directory
  `RuntimeDirectory=meshup-gateway-provision`, and
  `MESHUP_GATEWAY_PROVISION=/run/meshup-gateway-provision/provision.sock`
  along with `…_PROVISION_GROUP=meshup-provision`. systemd creates the folder as 0700 (like `/run/meshup-gateway`
  with `control.sock`, which stays that way); on startup the gateway gives the socket's own folder the group
  `meshup-provision` and 0750, and the socket 0660 – it does not touch a shared folder. The page reads the path from
  `BRIDGE_PROVISION`. `install.sh` creates the group `meshup-provision`; its only member is the page's service. The
  child processes' sockets are in the socket folder of the respective bridge
  (`/run/meshup-bridge/tenants/<id>/link.sock`, group meshup-link) –
  the unit's `ReadWritePaths` covers that.
- **Rollback:** `meshup-gateway open off`, log tenants out cleanly with `tenant-delete`, then `--tenants off` or
  revert the code – the owner notices none of it. An older gateway (v1) does not understand `tenants.json` version 2
  – delete all tenants beforehand.

**Mesh node limits** – all instances come from the same address (checked 2026-10-22):

| Limit | Where | Does it affect the gateway? |
|---|---|---|
| `pendingPerIp` 64 open tunnel tokens per address | `src/relay.js` | **yes, with many tenants:** every instance requests tunnels to its devices; a token stays open for up to 20 s if the device does not answer (phone asleep, control connection not yet detected as dead). After a restart of node or gateway all instances ask at once – from roughly 30 tenants with several devices this can reach 64; then `unavailable` and a new attempt after 30 s (heals itself, but causes delay) |
| `perIp` 120 wake-ups per address per minute | `src/fcm.js` (`/fcm/<token>`) | **yes, with many FCM devices:** every instance wakes its devices (at most every 30 s per device, calls every 5 s); behind Caddy, `X-Real-IP` = the address of messenger is what counts. 429 means: the next attempt comes with the next round (every minute) |
| `clientsPerIp` 256 control connections, `watchPerIp` 100,000 watched keys per address | `src/relay.js` | **only with hundreds of tenants:** every instance keeps one control connection |
| `perAddress` 120 wake-ups per address per minute via the node | `src/wake.js` | no – the gateway wakes its devices itself (FCM: see above) |
| `connectsPerMinute`, `maxTunnelsPerClient` | `src/relay.js` | no – per connection or key, every instance has its own |
| `dirClaimsPerIpPerDay`, `dirLookupsPerIpPerDay` | `src/relay.js` | no – the gateway does not use the directory |
| `bytesPerIpPerDay` (mailbox) | `src/mailbox.js` | no – the gateway does not deposit anything in the mailbox |
| `perAddress` 64 (WebSocket) | `src/ws.js` | no – the gateway connects via TCP |

Hence the node flag `--exempt-addresses <a,…>` (IPv6 per /64): for these senders `pendingPerIp`, `clientsPerIp`,
`watchPerIp`, the wake-up limits per address (FCM, APNs, node) and the mailbox limits `boxesPerIpPerDay` and
`inFlightPerIp` do not apply; limits per connection, key or token, and in total remain. Default: none. On messenger the most precise
fit is: gateway with `--node 127.0.0.1:47480 --advertise mesh-node1.3xd.eu:47480` (node on the same machine) and on
the node `--exempt-addresses 127.0.0.1,10.0.0.8,2002:dc3::8` (for FCM, what counts is the address messenger arrives
at the router's Caddy with – presumably 10.0.0.8 or 2002:dc3::8; verify with a wake-up before turning it on).
If the gateway keeps going through `mesh-node1.3xd.eu:47480`, the node sees the address of the router's masquerade –
all devices on the local network share it, so the exemption would then apply to them as well. Outside the code: ntfy
(`push-gateway…`) also limits requests per sender (default 60 at once, then one per 5 s); with many tenants with
ntfy devices, add the address of messenger to `visitor-request-limit-exempt-hosts` there (the user's Matrix stack –
only by arrangement).

### Compatibility mode (transition until the app has bridge support)

Default **off** (`--compat on` or `/kompat an` in the chat with the bridge). Devices without
`FEATURE_NETWORKS` then get the network messages as text from the bridge contact: `[WA] Name: Text`, in groups
`[WA] Group › Name: Text`, things written on the phone itself as `[WA] Ich → Name: Text`. The ID is the
event ID – that way edits, deletions, and reactions from the network apply to exactly this message.
Writing: `@Name Text` (name, part of it, number from `/chats`, phone number; `@"Name with spaces"`),
without `@` to the most recently used chat, replies and reactions to a `[WA]` message to that message's chat.
State of your own messages: ✓ at the gateway, ✓✓ accepted by the network (the gateway holds back the receipt
until `net.ack`), blue when read in the network; errors arrive as a notice. Commands: `/hilfe`, `/status`,
`/chats`, `/an`, `/kompat an|aus`, `/entkoppeln ja`. Without compatibility mode the gateway answers
text only with a notice.

### Files (`--data`, on messenger: `/opt/meshup-gateway/data`, system user `meshup-gateway`, 0700)

| File | Contents |
|---|---|
| `identity-b.json` | key B – whoever has it is the bridge |
| `owners.json` | account A, most recently verified device list, revocations, per device push address and capabilities |
| `pairing.json` | pairing in progress: hash of the secret, expiry, failed attempts |
| `state.json` | mirror of the chats, ghosts, and logins of all bridges with origin (`origin`) and own chat IDs on collisions (`aliases`), per bridge (`bridges.<name>`) socket and last hello – written only when the mirror changes. Additionally carries a copy of `hot.json` and `links.json` (state at the time of writing, current on exit): an older gateway reads the file as it used to after a rollback |
| `hot.json` | pending sends (each with its bridge), held-back receipts, polls, mappings of compatibility mode – takes effect on loading if it is at least as new as `state.json` |
| `links.json` | per bridge instance and `lastSeq`, written before every acknowledgment to the bridge; with the same instance, the higher `seq` from the two files applies on loading |
| `seen.json` | envelopes delivered to B (ID → receipt secret), 14 days; written in batches (at most every 2 s) |
| `queue/` | encrypted queue per device |
| `media/` | media store: `media.json` (offers, bit fields, states; "last used" saved only every ten minutes, offers without a blob deleted 30 days after last use), `blobs/<file ID>.bin` (encrypted blocks), profile pictures. Uploads from the devices go to the bridge directly, decrypted block by block, without plaintext on disk (startup deletes an old `plain/`) |
| `control.sock` | control socket for `pair`, `status`, `notify`, `unpair`, `reserve`, `tenants`, `tenant-delete`, `open` (0600; systemd: `/run/meshup-gateway/`) |
| `tenants.json` | tenants (only with `tenant.v1`, version 2): per ID state (`reserved`, `bound`, `deleting`), times and deadlines, SHA-256 of the account, per woken bridge socket and token of the child process (`bridges`); plus `open` (kill switch of the page) |
| `tenants/<id>/` | data folder of a tenant (0700) – containing the same files as here, with its own key B_i (in `state.json` also the sleeping bridges with their template) |
| `provision.sock` | only with `--provision` (systemd: `/run/meshup-gateway-provision/provision.sock`, folder 0750 and socket 0660 with group `meshup-provision`): `capacity` and `reserve` for the page |

The gateway does not log content – only short IDs, types, and states.

### Operation on `messenger` (draft, not installed)

[deploy/gateway/meshup-gateway.service](deploy/gateway/meshup-gateway.service) (`DynamicUser`,
`StateDirectory`, shared group `meshup-link` with the bridge socket, hardening as for the node),
[deploy/gateway/install.sh](deploy/gateway/install.sh) (`./deploy/gateway/install.sh messenger`), and the
helper script `meshup-gateway` (`pair`, `status`, `notify` as root via the control socket). The token of the
bridge link belongs in `/etc/meshup-gateway.env` (`MESHUP_GATEWAY_BRIDGE_TOKEN=…`, 0600, template
[deploy/gateway/meshup-gateway.env.example](deploy/gateway/meshup-gateway.env.example)).

**Updating the gateway code:** [deploy/gateway/deploy-src.sh](deploy/gateway/deploy-src.sh) deploys only changed
and new files from `relay/src` – instead of copying everything via `install.sh`:

```bash
relay/deploy/gateway/deploy-src.sh messenger --dry-run   # only compare and show the plan
relay/deploy/gateway/deploy-src.sh messenger
```

1. Locally, `relay/src` must be committed (the backup is named after the commit).
2. sha256 of all files under `relay/src` and `/opt/meshup-gateway/src`; backup files on the server (`*.bak*`,
   `*.vor-*`) do not count. Shown are changed files, new files, and files that exist only on the server (they stay).
   The changed `.js` files are checked locally with `node --check`.
3. Upload into a folder under `/root`, then `node --check` there with the server's Node – if that fails, nothing
   changes.
4. Backup `/root/meshup-gateway.vor-<commit>-<time>.tar.gz` (the whole `src`, 0600).
5. Deploy with the owner and permissions of the existing file (on messenger `matrix:matrix 644`; new ones like
   `src/index.js`), per file via a temporary file and a rename.
6. `systemctl restart meshup-gateway`, then `is-active`, error lines (`journalctl -p err`) since the restart, and
   waiting up to 60 s until the journal contains as many "Bridge-Link … verbunden" lines as
   `MESHUP_GATEWAY_BRIDGE_SOCKET` in `/etc/meshup-gateway.env` lists sockets. If a check fails, the script exits
   with 1 and names the way back
   (`tar -C /opt/meshup-gateway -xzf <backup> && systemctl restart meshup-gateway`). If everything is fine, it deletes the
   older backups from step 4, only the new one stays.

Environment: `MESHUP_SSH`, `MESHUP_GATEWAY_BASE`, `MESHUP_GATEWAY_UNIT`, `MESHUP_BACKUP_DIR`, `MESHUP_WAIT` (defaults
in the header of the script). `package.json`, the unit, and `meshup-gateway` are still updated by `install.sh`.

Second bridge (Snapchat) on `messenger` – gateway side only, the bridge instance itself comes from the bridge repo:

1. Snapchat instance of the bridge with its own socket `/run/meshup-bridge-snapchat/link.sock` (mode 0660, group
   `meshup-link` like the WhatsApp bridge, otherwise add its group to `SupplementaryGroups=`) and its own
   `link.token`.
2. In `/etc/meshup-gateway.env`:
   `MESHUP_GATEWAY_BRIDGE_SOCKET=/run/meshup-bridge/link.sock,snapchat=/run/meshup-bridge-snapchat/link.sock` and
   `MESHUP_GATEWAY_BRIDGE_TOKEN_SNAPCHAT=…` (`MESHUP_GATEWAY_BRIDGE_TOKEN` remains that of the WhatsApp bridge). The
   unit in the repo no longer lists `--bridge-socket` (a flag would take precedence over the environment) and opens
   up `/run/meshup-bridge-snapchat` (`ReadWritePaths=… -/run/meshup-bridge-snapchat`); with the older unit, extend
   the flag there instead.
3. `systemctl restart meshup-gateway`; in the log "Zustand der bisherigen Bridge übernommen als Bridge „main“" (only
   on the first start), then both bridge links connected; `meshup-gateway status` shows both under `bridges`.
   Re-pairing is not necessary, the apps get a NetHello that now includes Snapchat. To go back: remove the line –
   the state of the second bridge stays in `state.json`, its chats no longer appear in new snapshots.

### Tests

`test/vectors.test.js` checks the protocol reimplementation against vectors from the app's Kotlin sources
(`test/vectors/kotlin.json`, generated by `app/src/test/…/mesh/GatewayVectorsTest.kt`: Noise X, envelopes,
payloads byte for byte, Hello, device lists, XEdDSA, SecureLink) and the CBOR of the bridge link against the
bridge's vectors. `test/gateway.test.js` runs through pairing, fan-out, revocation, the queue across a
restart, wake-ups, bridge link, and compatibility mode with a real node, a simulated bridge
(`test/fake-bridge.js`), and simulated devices (`test/sim-device.js`); `test/gateway-media.test.js` covers
media in both directions, fetching only on request, "expired" and re-requesting, history with `NetSync`, and
profile pictures – there the devices speak the app's file protocol (`test/sim-files.js`);
`test/gateway-status.test.js` covers status updates in both directions (text with color, image, video on demand,
remaining lifetime, status updates do not wake, deletion, reply, seen). `test/gateway-multi.test.js` runs through
two bridges (WhatsApp and Snapchat): configuration, NetHello, routing, features per bridge, failure, identical chat
IDs, migration of a state with one bridge, and `cookielogin.v1`. `test/gateway-tenants.test.js` runs through
tenants with two bridges (WhatsApp, Signal) (the FakeBridge starts another one per tenant as a "child process" with
its own token): pairing → NetHello with all networks (sleeping) → `net-login-start` wakes only the network's bridge,
the login step arrives; `capacity` on waking; requests that do not wake; reachability of sleeping bridges; restart;
`tenant.v1` turned on later; hook `taken`; `--tenant-max`, `closed`/`busy`/`rate`/`unknown`; deadlines across all
networks with a fake clock; deletion at all woken bridges; reconciliation with `tenant.list`; migration of
`tenants.json` version 1; `provision.sock`, `control.sock`, and the unchanged behavior without `tenant.v1`.
