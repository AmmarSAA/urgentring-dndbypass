# Urgent Ring backend: design

The server takes one request from the Urgent Ring Android app ("this contact's call was just
missed, here is my location") and sends that location automatically over WhatsApp and/or
Telegram. It also verifies Google Play subscriptions so each channel is only available on the
right membership tier.

The Android client contract is in [API.md](API.md). This file covers the internals.

## 1. Components

```
                 +---------------------------- Fastify (PORT, behind Caddy HTTPS) -------------+
 Android app --> | /v1/devices  /v1/me  /v1/billing/*  /v1/send  /v1/whatsapp/*  /v1/telegram/* |
 Pub/Sub RTDN -> | /v1/billing/rtdn                                                            |
 Meta webhook -> | /v1/whatsapp/cloud/webhook                                                  |
 Telegram ----->  | /v1/telegram/webhook (only if TELEGRAM_MODE=webhook)                         |
                 +------+-------------------+---------------------+---------------------------+
                        |                   |                     |
                 SendService          EntitlementService     TelegramService (grammY)
                  |   |   |                 |                     |
        PoolManager  CloudApi  UserLinks   Google Play API      Telegram Bot API
         (Baileys)   (Graph)   (Baileys)
                        |
                 SQLite (better-sqlite3, WAL) in DATA_DIR

 Admin listener: 127.0.0.1:ADMIN_PORT (never published) <-- `npm run pool -- ...` CLI
```

| Module | Path | Job |
| --- | --- | --- |
| config | `src/config.ts` | Reads and validates every environment variable with zod. Fails fast on bad config. |
| db | `src/db.ts` | Opens SQLite in WAL mode and runs the schema migrations. |
| crypto | `src/crypto.ts` | AES-256-GCM sealing, HKDF subkeys, recipient HMAC, token hashing, timing-safe compare. |
| logger | `src/logger.ts` | pino with redaction. No coordinates, phone numbers, tokens or message text in logs. |
| devices | `src/services/devices.ts` | Device registration, bearer auth, and full wipe. |
| entitlements | `src/services/entitlements.ts`, `src/billing/play.ts` | Play verification, tier and expiry, RTDN. |
| limits | `src/services/limits.ts` | Per-device, per-recipient and distinct-recipient limits, all read from `send_log`. |
| message | `src/services/message.ts` | Builds the fixed message server-side and validates `senderName`. |
| send | `src/services/send.ts` | Checks the tier for each channel, routes WhatsApp, calls Telegram, returns a status per channel. |
| wa/authState | `src/whatsapp/authState.ts` | Baileys `AuthenticationState`, encrypted in SQLite. |
| wa/session | `src/whatsapp/session.ts` | One Baileys socket: pairing, reconnect with backoff, logout and ban detection, STOP/START. |
| wa/pool | `src/whatsapp/pool.ts` | Shared numbers: rotation, per-number limits, pacing, queue, health metrics. |
| wa/userLinks | `src/whatsapp/userLinks.ts` | Pro users' own numbers, linked by pairing code. |
| wa/cloudApi | `src/whatsapp/cloudApi.ts` | Official WhatsApp Business Cloud API template sends and the webhook. |
| telegram | `src/telegram/*.ts` | Shared bot, one-time link codes, `/start` and `/link`, sending. |
| optout | `src/services/optout.ts` | Global and per-device blocklists, all keyed by HMAC. |
| admin | `src/admin.ts`, `src/cli/pool.ts` | Loopback admin API and the operator CLI. |

Everything that reaches the outside world goes through an interface that the tests replace with
a mock: `SocketFactory` for Baileys, `PlayApi` for Google, `fetch` for the Graph API, and
`TelegramSender` for the bot.

## 2. Membership tiers and enforcement

| Capability | Free | Basic `urgentring_basic_monthly` ($0.99) | Pro `urgentring_pro_monthly` ($2.99) |
| --- | --- | --- | --- |
| Any server sending (`POST /v1/send`) | 403 `tier_required` | yes | yes |
| WhatsApp from the shared pool (Baileys) | no | yes | yes (last fallback) |
| Telegram through the shared bot | no | yes | yes |
| WhatsApp Business Cloud API (official template) | no | no | yes (if configured) |
| Link own WhatsApp (`/v1/whatsapp/link`) | no | no | yes |

- The effective tier is `entitlement.tier` when `expiry > now` and the state is `ACTIVE`,
  `IN_GRACE_PERIOD`, or `CANCELED` (a cancelled subscription is still paid up until it expires).
  In every other case the tier is `free`.
- Each channel is checked separately. A Basic device that asks for `whatsapp` gets the pool route.
  The Cloud API and own-number routes are never used for Basic.
- WhatsApp routing for Pro, in order: **own number** (if linked and connected), then **Cloud
  API** (if configured), then **shared pool**. If a route fails with a transient error, the next
  route is tried. These outcomes are final and stop the fallback: `recipient_opted_out`,
  `not_on_whatsapp`, and rate-limit errors.
- If a Pro subscription lapses while the user's own number is linked, the session stays stored
  but is not used. It is closed (logged out and wiped) once the tier has been `free` for 30 days,
  or right away on `DELETE`.

## 3. Data model (SQLite)

No location is ever written to disk. Recipient phone numbers are stored only as
`HMAC-SHA256(hmacKey, E.164)`. The only plaintext phone numbers on disk are the operator's own
pool numbers.

| Table | Columns (main ones) | Notes |
| --- | --- | --- |
| `devices` | `id` (uuid), `token_hash` (sha256), `created_at`, `last_seen_at`, `sender_name_hmac`, `name_changes_day`, `name_changes` | One row per app install. |
| `entitlements` | `device_id` PK, `tier`, `product_id`, `token_hash` UNIQUE, `state`, `expiry_ms`, `auto_renewing`, `acknowledged`, `updated_at` | `token_hash` = sha256(purchaseToken). The raw token is never stored. |
| `telegram_links` | `device_id`, `chat_id`, `chat_type`, `created_at` | UNIQUE(device_id, chat_id), at most 3 chats per device. |
| `telegram_codes` | `code_hash` PK, `device_id`, `expires_at`, `used_at` | 15 min, single use. |
| `wa_sessions` | `key` PK (`pool:<E164>` or `user:<deviceId>`), `kind`, `device_id`, `phone` (pool only), `phone_masked`, `status`, `last_error`, `connected_since`, `disconnects`, `sent_total`, `failed_total`, `last_sent_at`, `created_at`, `updated_at` | `status`: `pairing`, `connecting`, `open`, `closed`, `logged_out`, `banned`, `disabled`. |
| `wa_auth` | `session_key`, `item_key`, `iv`, `tag`, `ct` | Encrypted Baileys creds and signal keys. PK(session_key, item_key). |
| `pool_sends` | `session_key`, `ts` | Per-number sliding windows. Rows older than 1 day are pruned. |
| `send_log` | `device_id`, `channel`, `route`, `recipient_hmac`, `status`, `ts` | Drives the limits and abuse review. Retention is `SEND_LOG_RETENTION_DAYS` (30). No coordinates. |
| `blocklist` | `recipient_hmac` PK, `source`, `created_at` | Global opt-out (pool numbers and Cloud API). |
| `device_blocklist` | `device_id`, `recipient_hmac` | Opt-outs received on a Pro user's own number. |
| `idempotency` | `device_id`, `key`, `response`, `ts` | Lets the client retry `/v1/send` safely. Kept 24 h. The response holds no location. |

The 15-minute maintenance timer prunes expired codes, old `pool_sends`, `idempotency` rows,
`send_log` rows past retention, and Pro sessions whose tier lapsed more than 30 days ago.

## 4. Encryption and secrets

- `ENCRYPTION_KEY` is 32 random bytes in base64 (`openssl rand -base64 32`). Two subkeys are
  derived from it with HKDF-SHA256:
  - `info="wa-auth-v1"` is the AES-256-GCM key for `wa_auth`.
  - `info="recipient-hmac-v1"` is the HMAC key for recipient numbers and sender names.
- Every sealed value gets a fresh 12-byte random IV and keeps its 16-byte GCM auth tag. The AAD is
  `session_key + "\0" + item_key`, so a ciphertext copied to another slot or session fails to
  decrypt.
- Values are serialised with Baileys' `BufferJSON.replacer`/`reviver` before they are sealed.
- Device tokens look like `<deviceId>.<32 random bytes base64url>`. Only `sha256(secret)` is
  stored, and the check uses `crypto.timingSafeEqual`.
- Rotating `ENCRYPTION_KEY` makes all stored WhatsApp sessions unreadable, so every pool number
  and linked user number has to be paired again. The global blocklist also resets, because its
  HMACs change. Rotate only if the key has leaked. README covers the procedure.

## 5. Baileys session lifecycle (pool and user sessions)

```
 add/link --> [pairing] --requestPairingCode(digits)--> code shown to operator / user
                 | user enters the code in WhatsApp > Linked devices > Link with phone number
                 v
             creds.registered=true, connection 'open' --> [open]
                 |
      close(reason) --+-- loggedOut 401 ------------> [logged_out]  auth wiped, out of rotation
                      +-- forbidden 403 ------------> [banned]      auth wiped, out of rotation, alert log
                      +-- connectionReplaced 440 ---> [closed]      not retried (another client took over)
                      +-- restartRequired 515 ------> reconnect right away (normal right after pairing)
                      +-- anything else ------------> reconnect, backoff base*2^n (max WA_RECONNECT_MAX_MS) +/-30% jitter
```

- Socket options: `browser: Browsers.ubuntu('Chrome')`, `markOnlineOnConnect: false`,
  `syncFullHistory: false`, `shouldSyncHistoryMessage: () => false`, `generateHighQualityLinkPreview: false`,
  and a pino child logger at `BAILEYS_LOG_LEVEL` (`silent` by default, because Baileys logs JIDs).
- Pairing: `requestPairingCode` is called once, on the first `connection.update` that has a `qr`
  (the socket is ready for it at that point), and only when `creds.registered` is false. A pairing
  that is not finished within `WA_PAIRING_TIMEOUT_MS` (3 min) is torn down and its auth wiped,
  unless `creds.registered` is already true (the phone accepted the code and the socket is only
  doing its 515 restart or a reconnect): then the session just moves to `connecting`.
- Restore on boot: every `wa_sessions` row in `open`, `connecting` or `closed` state with stored
  auth is started again. Startup is staggered by 1.5 s per session.
- Before sending, `sock.onWhatsApp(digits)` checks that the number exists. If it doesn't, the
  result is `not_on_whatsapp`. This avoids messaging numbers that aren't on WhatsApp, which is a
  strong spam signal for WhatsApp.
- Send: one native location message
  `{ location: { degreesLatitude, degreesLongitude, accuracyInMeters, name: "<senderName>'s location" } }`,
  then a text message with the fixed body (section 7). Both go to `<digits>@s.whatsapp.net`.
- Incoming messages: only `messages.upsert` with `type === 'notify'` and `!key.fromMe` is read.
  The text is taken from `conversation` or `extendedTextMessage.text`. Only the exact words
  `STOP`/`START` (case-insensitive, trimmed) do anything, and nothing is logged. A LID sender
  (`@lid`) is resolved through `key.remoteJidAlt` to the phone JID. If that isn't possible, it is
  ignored.
  - Pool number: STOP adds the sender to the global `blocklist`. START removes them. A short
    confirmation is sent back.
  - User's own number: STOP counts only if that device has sent to the sender within the last 30
    days (checked against `send_log`). It goes into `device_blocklist`. No confirmation is sent,
    because the message comes from the user's own account.

### Pool rotation, limits, pacing, queue

- Eligible numbers are `kind='pool'` with `status='open'`. A number is available when it is
  under all three windows (`POOL_LIMIT_PER_MINUTE`, `_PER_HOUR`, `_PER_DAY`, counted from
  `pool_sends`) and `now >= nextAllowedAt`.
- Selection: among available numbers, pick the lowest count for the last day. Ties go to the
  least recently used number (round-robin).
- Pacing: after each send, `nextAllowedAt = now + POOL_MIN_GAP_MS + random(0..POOL_JITTER_MS)`.
- Queue: FIFO in memory, at most `POOL_QUEUE_MAX` jobs. One worker loop drains it as numbers
  become available. A job that waits longer than `POOL_QUEUE_MAX_WAIT_MS` fails with
  `pool_unavailable`. `/v1/send` waits up to `SEND_SYNC_WAIT_MS` for the result. If the job is
  still queued after that, the response says `queued` with a `sendId`, and the client can poll
  `GET /v1/sends/:id`. Results stay in memory for 1 h and never include a location. The queue
  itself lives only in memory, so a restart drops queued jobs. The client's idempotent retry
  covers that.
- Health: each number records connected-since, disconnect count, sent and failed totals, last
  error, and live window counters. `npm run pool -- status` and `GET /admin/pool` show them.
- Removal: `pool remove` logs out (best effort), wipes the auth and deletes the row.

### Admin CLI

The pool sockets live inside the server process, so the CLI talks to a second Fastify listener
bound to `127.0.0.1:ADMIN_PORT`, which requires `Authorization: Bearer ADMIN_TOKEN`. The port is
never published by Docker or proxied by Caddy. `pool add <E.164>` starts pairing, prints the
8-character code, and polls until the number is `open` (or the pairing times out).

## 6. WhatsApp Business Cloud API (Pro)

- `POST https://graph.facebook.com/{WA_CLOUD_GRAPH_VERSION}/{WA_CLOUD_PHONE_NUMBER_ID}/messages`
  with `Authorization: Bearer WA_CLOUD_TOKEN` and this body:

```json
{
  "messaging_product": "whatsapp",
  "recipient_type": "individual",
  "to": "15551234567",
  "type": "template",
  "template": {
    "name": "missed_call_location",
    "language": { "code": "en" },
    "components": [
      { "type": "body", "parameters": [
        { "type": "text", "text": "Alex" },
        { "type": "text", "text": "https://maps.google.com/?q=40.71280,-74.00600 (±12 m, 14:05 UTC)" }
      ] }
    ]
  }
}
```

- Suggested utility template (`missed_call_location`, category UTILITY):
  `{{1}} missed your call and shared their location: {{2}}. Sent automatically by Urgent Ring. Reply STOP to stop these messages.`
- Template parameters must not contain newlines, tabs, or more than 4 spaces in a row. The
  builder strips them.
- Graph errors are mapped to statuses. `131026` (recipient can't receive) becomes
  `not_on_whatsapp`. `131047`/`131049` (re-engagement / ecosystem limits), `130429`/`131056`/`80007`
  (rate limits), 5xx and network errors become `transient` (falls back to the pool). Any other
  error becomes `failed`.
- Webhook `GET /v1/whatsapp/cloud/webhook`: echoes `hub.challenge` when `hub.mode=subscribe` and
  `hub.verify_token == WA_CLOUD_VERIFY_TOKEN` (timing-safe). Otherwise 403.
- Webhook `POST`: the raw body is kept, and `X-Hub-Signature-256: sha256=<hex>` must equal
  `HMAC-SHA256(WA_CLOUD_APP_SECRET, rawBody)` (timing-safe). Otherwise 401. The handler walks
  `entry[].changes[].value.messages[]`. Text (`text.body`), `button.text` and
  `interactive.button_reply.title` equal to STOP/START update the global blocklist. It always
  answers 200 quickly.

## 7. Message content (anti-relay)

Clients cannot send free text. The server builds the only message it will send:

```
<senderName> missed your call. Their location: https://maps.google.com/?q=<lat>,<lng> (±<acc> m, <time>). Sent automatically by Urgent Ring. Reply STOP to stop these messages.
```

- `lat`/`lng` are rounded to 5 decimals. `acc` is rounded to a whole metre and the `(±… m, …)`
  part drops the accuracy when it is missing. `<time>` is `fixTime` formatted as `HH:mm` in the
  optional IANA `timeZone` (default UTC, which is printed as `UTC`).
- `senderName`: 1 to 40 characters from letters, marks, digits, space and `.'-()`. It is rejected
  if it contains a domain-like token (`\w\.\w{2,}`), `@`, or 5 or more digits in a row (phone
  numbers). The name is stored only as an HMAC. A device can change its name at most
  `SENDER_NAME_CHANGES_PER_DAY` (3) times a day.
- Telegram gets a variant addressed to the user's own chat:
  `Urgent Ring: <senderName> missed a call. Location: <link> (±acc m, time).`

## 8. Telegram (one shared bot, grammY)

- Polling is the default (`bot.start({ drop_pending_updates: true, allowed_updates: ['message'] })`).
  `TELEGRAM_MODE=webhook` mounts `webhookCallback(bot, 'fastify', { secretToken })` at
  `/v1/telegram/webhook` and calls `setWebhook(PUBLIC_BASE_URL + path, { secret_token })`.
  `off` disables the bot.
- Link codes are 10 characters from a 31-character alphabet (no 0/O/1/I/L), about 49 bits. Only
  `sha256(code)` is stored. A code expires after 15 min and works once. Creating a new code
  invalidates the device's older unused codes. Each chat gets at most 5 failed attempts per hour
  and is silently ignored after that. Each device can create at most 10 codes per hour.
- `/start <code>` works in private chats. `/link <code>` works in groups (and private chats).
  `/unlink` removes that chat. `/help` explains.
- Send: `sendLocation(chatId, lat, lng, { horizontal_accuracy })` plus `sendMessage(text)`. A 403
  from Telegram (bot blocked or kicked) removes the link.

## 9. Google Play billing

- `POST /v1/billing/verify {productId, purchaseToken}`:
  1. `productId` must be one of `PLAY_PRODUCT_BASIC` / `PLAY_PRODUCT_PRO`.
  2. `purchases.subscriptionsv2.get({ packageName, token })` with a service-account client
     (scope `androidpublisher`).
  3. A line item with the same `productId` must exist. Its `expiryTime` sets `expiry_ms`.
     `subscriptionState` sets the state. `testPurchase` is accepted only when
     `PLAY_ALLOW_TEST_PURCHASES=true`.
  4. If `externalAccountIdentifiers.obfuscatedExternalAccountId` is set, it must equal the
     calling `deviceId`, so the app should pass `setObfuscatedAccountId(deviceId)` to
     BillingFlowParams. If it doesn't match, the purchase is rejected (`purchase_mismatch`),
     unless the request has `restore: true`, which is the "restore purchases on a new install" flow.
  5. One purchase token serves one device at a time (`token_hash` UNIQUE). Verifying it from
     another device with `restore: true` moves the entitlement there, but only if the holder has
     been idle for `RESTORE_PREV_DEVICE_IDLE_MS` (else `409 purchase_in_use`) and the token has
     moved fewer than `ENTITLEMENT_MOVES_PER_DAY` / `_PER_30_DAYS` times (`entitlement_moves`,
     else `429 restore_limited`). These checks run again inside the transaction that records the
     move, so concurrent restores of one token cannot both pass while Google is being called. Abuse counters (`send_log.subject`, `subject_names`) are keyed
     on `ent:<token_hash>`, so they follow the purchase across installs.
  5a. Unknown tokens are cached for 5 min, token shapes are checked before calling Google, and
     the endpoint is limited per device and per IP, to protect the Play API quota.
  6. `ACKNOWLEDGEMENT_STATE_PENDING` triggers
     `purchases.subscriptions.acknowledge({ packageName, subscriptionId, token })`. Google refunds
     purchases that stay unacknowledged for 3 days.
  7. `linkedPurchaseToken` (upgrade or downgrade): the old token's row is replaced.
- RTDN `POST /v1/billing/rtdn` (Pub/Sub push):
  - If `RTDN_AUDIENCE` is set, `Authorization: Bearer <OIDC JWT>` is checked with
    `OAuth2Client.verifyIdToken({ audience })`. The `email` must equal
    `RTDN_SERVICE_ACCOUNT_EMAIL` and be verified.
  - Otherwise, if `RTDN_SHARED_SECRET` is set, `?secret=` must match (timing-safe).
  - If neither is set, the endpoint returns 404.
  - `message.data` (base64 JSON) → `subscriptionNotification.purchaseToken` → look up by
    `token_hash` → fetch the subscription again from Google and update. Unknown tokens are
    acknowledged with 204 and nothing else happens. `testNotification` returns 204.

## 10. Limits (defaults, all from env)

| Limit | Default | Error |
| --- | --- | --- |
| Device registrations per IP | 10 / hour | 429 `rate_limited` |
| Requests per device (all endpoints; keyed on the verified device, else the IP) | 120 / min | 429 `rate_limited` |
| Send attempts per subscription (each channel counts, failed and `not_on_whatsapp` included) | 20 / hour, 100 / day | per channel `rate_limited` |
| `not_on_whatsapp` results per subscription | 5 / day (misses cached 24 h across devices, and do not use pool budget) | per channel `rate_limited` |
| Purchase moves (restore) | 1 / day, 4 / 30 days, holder idle 15 min | 429 `restore_limited` / 409 `purchase_in_use` |
| `/v1/billing/verify` | 10 / hour per device, 30 / hour per IP | 429 `rate_limited` |
| Webhooks (Cloud API, RTDN) | 120 / min per IP | 429 `rate_limited` |
| Messages per recipient (across all devices) | 3 / hour | per channel `rate_limited` |
| Distinct WhatsApp recipients per device | 10 / day | per channel `rate_limited` |
| Sender name changes | 3 / day | 422 `sender_name_locked` |
| Pool number | 4 / min, 60 / hour, 300 / day, 4–7 s gap | queued |
| Telegram link codes | 10 / hour per device; 5 failures / hour per chat | 429 / ignored |

## 11. Threat model

| Threat | Mitigation |
| --- | --- |
| **Spam relay**: someone uses the shared numbers to message strangers | Fixed server-built text with no free text or URLs; validated sender name with limited changes; paid tier required; per-device hour and day caps; per-recipient cap across devices; at most 10 distinct recipients per device per day; `onWhatsApp` existence check; global STOP blocklist; pool pacing. Device tokens can be revoked by deleting the row. Future hardening: Play Integrity attestation on `/v1/devices`. |
| Fake or replayed purchase tokens | Every token is verified with Google. Expiry comes from Google, never from the client. One token binds to one device. `obfuscatedExternalAccountId` check. RTDN keeps the state current. |
| Stolen device token | 256-bit secret, only the hash stored, timing-safe compare, HTTPS only (Caddy). `DELETE /v1/devices/me` revokes it. |
| DB or backup leak | WhatsApp sessions are AES-256-GCM encrypted with the key in env, not on the data volume. Recipients and names are only HMACs. No locations. Purchase tokens are hashed. |
| Linked-session takeover (Pro) | Sessions are encrypted at rest. The user can unlink with `DELETE /v1/whatsapp/link` or from the phone (WhatsApp > Linked devices), which produces `loggedOut` and the server wipes the session. The server never reads or stores the user's chats; only STOP/START replies from recent recipients are looked at. |
| Forged webhooks | Meta: `X-Hub-Signature-256` HMAC. Pub/Sub: OIDC JWT. Telegram webhook: `secret_token` header. |
| Brute-forcing Telegram link codes | About 49-bit codes, 15 min TTL, single use, per-chat failure limit, per-device issue limit. |
| Admin API exposure | Bound to 127.0.0.1, separate port, bearer `ADMIN_TOKEN`, not in the Caddy config. |
| Data in logs | pino `redact` (authorization, tokens, body fields, `to`, `lat`, `lng`, `phoneNumber`, `purchaseToken`, `code`). The request serialiser logs only method, route and status, with no query string or IP. Baileys logger is `silent`. |
| Request floods | 8 KB body limit (64 KB RTDN, 256 KB Cloud API and Telegram webhooks; the Cloud API signature header is checked before the body is read), per-IP webhook rate limits, rate limits keyed on verified devices only, bounded queue. |

## 12. Retention

| Data | Kept for |
| --- | --- |
| Location (lat/lng/accuracy/time) | Not stored. It exists in memory only while a send is in flight, and at most 1 h inside a queued job's closure. |
| Recipient phone numbers | Only HMACs in `send_log` (30 d, also after the device is deleted when the send belonged to a Play subscription), `blocklist` (until START), and `device_blocklist` (until the device is deleted). |
| Send results (`/v1/sends/:id`) | 1 h, in memory. |
| Idempotency responses | 24 h. |
| Telegram codes | Pruned 1 h after they expire. |
| Linked user WhatsApp session | Until unlinked, logged out from the phone, the device is deleted, or 30 d after the Pro tier lapses. |
| Device and entitlement | Until `DELETE /v1/devices/me`. |

`DELETE /v1/devices/me` first cancels the device's queued pool jobs, then logs out and wipes the
user's WhatsApp session, and deletes the Telegram links and codes, the entitlement, `send_log`,
`device_blocklist`, idempotency rows and the device row, all in one transaction (the logout runs
before it). Exception: abuse counters of a Play subscription are kept, keyed on the
purchase-token hash, so wiping, reinstalling and restoring the purchase cannot reset the limits:
- `send_log` rows lose the device id and route but keep `recipient_hmac` (needed for the
  per-recipient and distinct-recipient caps) until `SEND_LOG_RETENTION_DAYS`. `recipient_hmac` is a
  keyed hash (HMAC-SHA256 with a subkey of `ENCRYPTION_KEY`), not a phone number; it can only be
  matched against a number someone already knows, by someone who also has the key.
- The `subject_names` row (sender-name HMAC and today's change count) is kept, and is pruned once
  the subscription has no entitlement and no `send_log` rows left.

Operator grants (`ent:manual:<deviceId>`) cannot be restored elsewhere, so their rows are deleted
with the device.

## 13. Runtime

- Node 24 LTS, the version the Dockerfile uses. `better-sqlite3@13` needs Node 22 or later, and
  Node 20 reached end of life in April 2026, so `engines` is `>=22`. One process, one SQLite file.
- Graceful shutdown on SIGINT/SIGTERM: first fail the queued pool jobs with `shutting_down`
  and end the Baileys sockets without logging out (this releases in-flight `/v1/send` and
  `/v1/whatsapp/link` requests at once), then stop the Telegram bot, `fastify.close()`, run a WAL
  checkpoint, and close the DB. A hard exit follows after 15 s (`stop_grace_period` is 20 s).
- Memory: each Baileys socket uses roughly 30–80 MB. `USER_WA_MAX_SESSIONS` caps the Pro
  own-number sessions per server (default 50).
