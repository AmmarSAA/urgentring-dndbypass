# Urgent Ring backend: client API (v1)

This is the API the Android client is written against. The base URL is `https://<your-domain>`.
Every request and response body is JSON (`Content-Type: application/json`) and is at most 8 KB.
All endpoints except `POST /v1/devices` need this header:

```
Authorization: Bearer <token from POST /v1/devices>
```

## Errors

Every error uses the same shape:

```json
{ "error": { "code": "tier_required", "message": "human readable" } }
```

| HTTP | `code` | Meaning |
| --- | --- | --- |
| 400 | `invalid_request` | Body or query failed validation. `details` lists the fields. |
| 401 | `unauthorized` | Token is missing, malformed or revoked. Register again. |
| 403 | `tier_required` | The current membership doesn't include this feature. `requiredTier` says which one does. |
| 403 | `feature_disabled` | The feature is switched off on the server right now (see `features` in `GET /v1/me`). `feature` names it. Don't retry; hide the entry. |
| 404 | `not_found` | |
| 409 | `conflict` | For example, a WhatsApp link already exists or is in progress. |
| 422 | `purchase_invalid` / `purchase_mismatch` / `sender_name_locked` / `telegram_not_linked` / `no_route` | |
| 429 | `rate_limited` | `Retry-After` header is set when known. |
| 502 | `upstream_error` | Google Play or WhatsApp pairing failed. Retry with backoff. |
| 503 | `unavailable` | The feature isn't configured on this server (for example, the Telegram bot is off). |

## Tiers

| Tier | Play product id | Server channels |
| --- | --- | --- |
| `free` | none | none (app-only features) |
| `basic` | `urgentring_basic_monthly` | WhatsApp from the shared Urgent Ring numbers, Telegram bot |
| `pro` | `urgentring_pro_monthly` | Basic, plus official WhatsApp Business messages and linking your own WhatsApp number |

Pro WhatsApp routing: own number (if linked and connected), then official Cloud API, then the
shared pool.

---

## Devices

### `POST /v1/devices` (no auth)

Registers the app install. Call it once and store the result in EncryptedSharedPreferences.
Limited to 10 per IP per hour.

Request: `{ "platform": "android", "appVersion": "0.3.0" }` (both fields optional)

Response `201`:

```json
{ "deviceId": "6f1c...uuid", "token": "6f1c...uuid.Q2x...43chars" }
```

### `DELETE /v1/devices/me`

Deletes everything stored for this device: its WhatsApp link (logged out), Telegram links,
entitlement record, send history, every Family v2 row (verified number HMAC and masked number,
public key, inbox topic, add-requests to or from it, its blocks, lookup and relay logs; see
`DELETE /v1/family/me`), and the device itself. After this the token stops working.
Pool jobs still queued for the device are cancelled, so nothing is sent after the `204`. If the
device had a Play subscription, that subscription's abuse counters stay behind as anonymous rows
(no device id, recipient or route) until they age out, so delete + reinstall + restore cannot
reset the hourly and daily send limits.
The Play subscription itself is not cancelled; the user manages that in Google Play.

Response `204`.

### `GET /v1/me`

```json
{
  "deviceId": "6f1c...",
  "tier": "pro",
  "tierSource": "subscription",
  "promo": null,
  "tierExpiresAt": "2026-12-23T10:00:00.000Z",
  "productId": "urgentring_pro_monthly",
  "subscriptionState": "SUBSCRIPTION_STATE_ACTIVE",
  "features": { "waPool": true, "waOwnLink": true, "waCloud": true, "telegram": true, "familyV2": true },
  "channels": {
    "whatsapp": {
      "available": true,
      "routes": ["own", "cloud_api", "pool"],
      "ownNumber": { "status": "open", "phoneMasked": "+44•••••••321" }
    },
    "telegram": {
      "available": true,
      "linked": true,
      "chats": [{ "chatId": "-100123", "type": "group" }]
    }
  },
  "limits": { "perHour": 20, "perDay": 100, "perRecipientPerHour": 3, "distinctRecipientsPerDay": 10 }
}
```

`ownNumber` is `null` when no number is linked. `routes` lists only the routes that are usable
right now. For `free`, `available` is `false` and `routes` is `[]`.

`features` is the same for every device and says which server features are switched on, whatever
the tier: `waPool` (shared Urgent Ring numbers, Basic), `waOwnLink` (link your own WhatsApp, Pro),
`waCloud` (official WhatsApp Business messages, Pro), `telegram` (the bot), `familyV2` (number
verification, in-app encrypted delivery and add-requests, free; `FEATURE_FAMILY_V2`). The server owner can
turn `waPool` and `waOwnLink` off at any time (`FEATURE_WA_POOL`, `FEATURE_WA_OWN_LINK`). When a
feature is `false` the app should hide or disable it and say it's not available right now; the
server also stops routing sends to it and `POST /v1/whatsapp/link` returns `403 feature_disabled`.
Clients built before this field existed see no `features` key and should treat every feature as on.

`tier` is what the device may use right now. `tierSource` says why: `subscription` (a Play
purchase or an operator grant), `promo` (the launch promo below), or `none` (free).
`tierExpiresAt`, `productId` and `subscriptionState` always describe the device's own
subscription (all `null` when it never had one), never the promo.

**Launch promo.** `promo` is `null`, or `{ "tier": "basic", "until": "2027-02-01T00:00:00.000Z" }`
while the server runs a promo (`FREE_PROMO_TIER`, `FREE_PROMO_UNTIL`; `until` is `null` for no end
date). While it is on, every registered device gets at least `promo.tier`: nothing is stored, a
higher real subscription still wins, and all abuse limits apply as usual. The app should show
"Free during testing" on the Plans screen and hide the purchase buttons while `promo` is not
`null`. When the promo ends the tier falls back to the real subscription on the next request.

### `GET /v1/features` (no auth)

`{ "features": { "waPool": true, "waOwnLink": true, "waCloud": false, "telegram": true, "familyV2": true }, "promo": null }`,
the same objects as in `GET /v1/me`. The paywall calls it before the install has registered, so it
never advertises a switched-off feature, and can show the promo. It takes no input and stores nothing.

---

## Billing

### `POST /v1/billing/verify`

Call this after every successful purchase, at app start, and from "Restore purchases". The app
should call `BillingFlowParams.Builder.setObfuscatedAccountId(deviceId)` when it starts the
purchase.

Request:

```json
{ "productId": "urgentring_basic_monthly", "purchaseToken": "<from Purchase.getPurchaseToken()>", "restore": false }
```

Set `restore: true` when restoring on a new install, which accepts a purchase made under a
different `deviceId`. One purchase serves one device at a time, so restoring moves it to this one.
Moves are limited: the install that currently holds the purchase must have been idle for
`RESTORE_PREV_DEVICE_IDLE_MS` (15 min), and a purchase can move at most
`ENTITLEMENT_MOVES_PER_DAY` (1) times a day and `ENTITLEMENT_MOVES_PER_30_DAYS` (4) times in 30
days. Send limits follow the purchase, not the install. This endpoint is limited to 10 calls per
device and 30 per IP per hour.

Response `200`:

```json
{ "tier": "basic", "tierSource": "subscription", "expiresAt": "2026-12-23T10:00:00.000Z", "productId": "urgentring_basic_monthly",
  "subscriptionState": "SUBSCRIPTION_STATE_ACTIVE", "acknowledged": true }
```

During a launch promo the purchase itself is still checked: an inactive purchase gets
`422 purchase_invalid` even though the device keeps its promo tier.

Errors: `400 invalid_request` (unknown productId), `422 purchase_invalid` (Google doesn't know the
token, the product doesn't match, it has expired, or it is a test purchase that isn't allowed),
`422 purchase_mismatch` (bought under another deviceId and `restore` was false),
`409 purchase_in_use` (restore while the other install was active recently; `retryAfterSec` is
included), `429 restore_limited` (moved too often), `429 rate_limited`, and
`502 upstream_error`.

The server acknowledges the purchase itself. The client should **not** acknowledge as well,
though doing so does no harm.

### `POST /v1/billing/rtdn`

Server to server only (Google Pub/Sub push). The app never calls it.

---

## Sending (the main call)

### `POST /v1/send`

Call this when a chosen contact's call is missed. The server writes the message text itself;
clients cannot send free text.

Request:

```json
{
  "channels": ["whatsapp", "telegram"],
  "to": "+15551234567",
  "senderName": "Alex",
  "lat": 40.712776,
  "lng": -74.005974,
  "accuracyM": 12.5,
  "fixTime": "2026-11-23T14:05:09Z",
  "timeZone": "America/New_York",
  "idempotencyKey": "b5b1f2a0-4c1e-4a59-9f5e-0b8e3c7d1a22"
}
```

| Field | Rules |
| --- | --- |
| `channels` | 1–2 unique values from `whatsapp`, `telegram` |
| `to` | E.164 (`^\+[1-9]\d{6,14}$`). Required if `channels` includes `whatsapp`. This is the missed caller. |
| `senderName` | 1–40 characters: letters, digits, space, `.'-()`. No URLs, `@`, or 5+ digits in a row. Changing it is limited to 3 times a day. |
| `lat` / `lng` | -90..90 / -180..180 |
| `accuracyM` | optional, 0..100000 |
| `fixTime` | ISO-8601 or epoch milliseconds. Must be within the last 24 h and no more than 5 min in the future. |
| `timeZone` | optional IANA zone used to format the time in the message. Default `UTC`. |
| `idempotencyKey` | optional, 8–64 chars `[A-Za-z0-9_-]`. A retry with the same key returns the first response (kept 24 h). |

The WhatsApp text the caller receives (pool and own-number routes send a native location pin
first):

```
Alex missed your call. Their location: https://maps.google.com/?q=40.71278,-74.00597 (±13 m, 09:05). Sent automatically by Urgent Ring. Reply STOP to stop these messages.
```

Response `200` (always 200 once the request is authenticated, the tier check passes for at least
one channel, and the body is valid; each channel has its own status):

```json
{
  "results": [
    { "channel": "whatsapp", "status": "sent", "route": "own" },
    { "channel": "telegram", "status": "sent", "chats": 1 }
  ]
}
```

Possible values of `status` for each channel:

| `status` | Meaning | Client action |
| --- | --- | --- |
| `sent` | Delivered to WhatsApp or Telegram. `"partial": true` means the native location went out but the explanatory text did not; it is never re-sent. | none |
| `queued` | Waiting in the shared-number queue. A `sendId` is included. | poll `GET /v1/sends/:sendId` |
| `skipped` | Not attempted. See `error`. | see below |
| `failed` | Attempted and failed. See `error`. | retry later only if `error` is `transient` or `pool_unavailable` |

| `error` | When |
| --- | --- |
| `tier_required` | That channel isn't in the current plan (`requiredTier` is included) |
| `recipient_opted_out` | The caller replied STOP earlier |
| `not_on_whatsapp` | The number isn't a WhatsApp account |
| `rate_limited` | A device, recipient, distinct-recipient or not-on-WhatsApp limit was reached. Every attempt counts, including failed and `not_on_whatsapp` ones. |
| `telegram_not_linked` | No Telegram chat is linked |
| `pool_unavailable` | No shared number was free in time |
| `transient` | Temporary upstream error |
| `no_route` | No WhatsApp route is configured, switched on, or connected |

If **every** requested channel fails with `tier_required`, the response is `403 tier_required`
instead.

### `GET /v1/sends/:sendId`

`{ "sendId": "...", "channel": "whatsapp", "status": "sent", "route": "pool" }`. Results are
kept for 1 hour, after which this returns `404`.

---

## WhatsApp: link your own number (Pro)

### `POST /v1/whatsapp/link`

Request: `{ "phoneNumber": "+447700900321" }`

Response `200`:

```json
{ "status": "pairing", "pairingCode": "ABCD-EFGH", "expiresInSec": 180 }
```

Show the code to the user with these steps: WhatsApp > Settings > Linked devices > Link a device >
"Link with phone number instead" > enter the code. Then poll `GET` every 3 s.

`expiresInSec` is the time actually left on the code. If the connection drops before the code
is entered, `GET` reports `expired` and the client should call `POST` again for a new code.

Errors: `403 feature_disabled` (own-number linking is switched off on the server; `GET` and
`DELETE` keep working so an existing link can still be seen and removed, but it isn't used for
sending), `403 tier_required`, `409 conflict` (already linked or pairing, so `DELETE` first),
`503 unavailable` (server session cap reached), `502 upstream_error`.

### `GET /v1/whatsapp/link`

`{ "status": "none" | "pairing" | "connecting" | "open" | "closed" | "logged_out" | "banned" | "expired", "phoneMasked": "+44•••••••321" }`

- `open` means messages will come from the user's own number.
- `logged_out` means the user removed the linked device on their phone. Offer to link again.
- `banned` means WhatsApp restricted the session. Tell the user.

### `DELETE /v1/whatsapp/link`

Logs out of WhatsApp (the linked device disappears from the phone) and wipes the session. Returns `204`.

---

## Telegram (Basic and Pro)

### `POST /v1/telegram/link`

Response `200`:

```json
{ "code": "K7QW2MZP9X", "deepLink": "https://t.me/UrgentRingBot?start=K7QW2MZP9X", "expiresAt": "2026-11-23T14:20:00.000Z" }
```

- Private chat: open `deepLink` and tap **Start**.
- Group: add the bot to the group and send `/link K7QW2MZP9X`.

The code works once and lasts 15 minutes. Creating a new code invalidates older ones. Poll
`GET /v1/telegram/link` until `linked` is true. A device can link at most 3 chats.

### `GET /v1/telegram/link`

`{ "linked": true, "chats": [{ "chatId": "123456789", "type": "private" }] }`

### `DELETE /v1/telegram/link`

Body is optional: `{ "chatId": "123" }` removes that one chat; without it, all chats are removed.
Returns `204`. Users can also send `/unlink` in the chat.

---

## Family v2: verified numbers, in-app delivery, add-requests (free)

Design and rationale: [FAMILY_V2.md](FAMILY_V2.md) (envelope format in section 6, threat model in
section 11). Every endpoint below needs the device token and is free for every tier; tiers and
the automatic WhatsApp channel (`POST /v1/send`, Basic) are unchanged. When `features.familyV2`
is `false`, every `/v1/family/*` endpoint except `GET` and `DELETE /v1/family/me` returns
`403 feature_disabled` with `feature: "familyV2"`.

"Verified" means this device confirmed a number with a code. Endpoints marked *verified* return
`403 not_verified` otherwise.

New error codes:

| HTTP | code | Meaning |
| --- | --- | --- |
| 400 | `envelope_invalid` | Envelope malformed, over 2048 characters, or an unknown version or suite |
| 403 | `not_verified` | Verify your number first |
| 409 | `key_mismatch` | `which: "sender"`: the envelope isn't from this device's current key (refresh `GET /v1/family/me`). `which: "recipient"`: `to` isn't a current key (look the number up again). Retry once. |
| 409 | `request_exists` | You already have an open request to that person |
| 409 | `conflict` | Public key already registered to another device, or the request isn't pending |
| 422 | `otp_invalid` | Wrong code; `attemptsLeft` is included |
| 422 | `otp_expired` | Start again |
| 422 | `delivery_blocked` | The number replied STOP to Urgent Ring; send START to the Urgent Ring number first |
| 422 | `not_on_whatsapp` | No WhatsApp account for that number |
| 429 | `otp_locked` | 5 wrong codes; start again after `Retry-After` |
| 502 | `upstream_error` | The code or message could not be delivered right now; retry |
| 503 | `delivery_unavailable` | No code sender is available, or the daily safety cap was reached |

### `GET /v1/family/me`

```json
{ "verified": true, "moved": false, "numberMasked": "+44•••••••321", "keyId": "q3U9cX8bT0e1mK2vYp4h7w",
  "inbox": { "server": "https://ntfy.sh", "topic": "fam_V1StGXR8_Z5jdHi6B-myTw" },
  "verifiedAt": "2026-12-01T10:00:00.000Z", "inboxAlerts": true, "pendingIncomingRequests": 1 }
```

Not verified: `{ "verified": false, "moved": false }`. `moved: true` means this install's number
was verified on another install in the last 30 days ("Your number is now used on another phone").
Subscribe to `inbox` with the existing ntfy stream/poll client. Never publish to it.

### `POST /v1/family/verify/start`

`{ "phoneNumber": "+447700900321", "channel": "whatsapp", "locale": "en" }` → `202`
`{ "verificationId": "vrf_...", "expiresInSec": 600, "resendAfterSec": 60, "deliveredVia": "whatsapp_cloud" }`.
`deliveredVia` is `whatsapp_cloud`, `whatsapp_pool` or `dev_log` (development servers only).
`channel: "sms"` is reserved and returns `400` for now. The answer is the same whether or not
the number is already verified elsewhere. A new start (after `resendAfterSec`) replaces the
earlier code. Limits: 3 per number per hour and 6 per day, 5 per device per day, 10 per IP per
hour, 60 s between codes for the same number; `429` with `Retry-After`.

### `POST /v1/family/verify/confirm`

`{ "verificationId": "vrf_...", "code": "482913", "publicKey": "<base64url 32-byte X25519>", "inboxAlerts": true }`
→ `200` with the `GET /v1/family/me` object. The server computes `keyId` from the key
(`base64url(SHA-256("urgentring/family/keyid/v2" || pub)[0..16])`); the client never chooses it.
Codes are 6 digits, valid 10 minutes, single use, 5 attempts. If the number was verified on
another install, that install loses its key and inbox, its open requests are cancelled and it
sees `moved: true`. Errors: `404 not_found` (unknown, used or replaced id), `422 otp_expired`,
`422 otp_invalid`, `429 otp_locked`, `400 invalid_request` (bad or small-order key; the attempt
is not counted), `409 conflict` (key used by another device: generate a new one).

### `POST /v1/family/key` and `POST /v1/family/inbox/rotate` (verified)

`{ "publicKey": "<b64url>" }` → `{ "keyId": "..." }`; no body → `{ "inbox": { "server", "topic" } }`.
3 per day each.

### `DELETE /v1/family/me`

Deletes the identity (number HMAC, masked number, key, inbox), every add-request to or from it,
the blocks this device made, its lookup, relay, OTP and idempotency rows, and its moved notice.
`204`. The device stays registered. Kept: blocks and decline cooldowns other users made against
your number (their data, keyed hashes) and timestamp-only throttle counters (24 h).

### `POST /v1/family/lookup` (verified)

`{ "numbers": ["+447700900123", "+15551234567"] }` (1–20 unique E.164) →

```json
{ "results": [
  { "number": "+447700900123", "found": true, "keyId": "...", "publicKey": "<b64url>", "caps": ["inbox_v2"] },
  { "number": "+15551234567", "found": false } ] }
```

Nothing else is returned. Your own number, unverified numbers and numbers whose owner blocked
you all return `found: false`. Limits: 20 calls per hour, 30 distinct numbers per day, 60 calls
per IP per hour. Looking up a number whose install messaged you in the last 24 h is free.

Sender check for a received message: `{ "numbers": ["<the number the message claims>"],
"senderKeyId": "<the envelope's sender key id>" }` (exactly one number). When the install with
that key messaged you in the last 24 h, the answer is free (not counted against the limits
above; 120 per hour) and says only whether that number belongs to the sender: `found: true`
with the sender's key if it does, `found: false` otherwise (also when the sender blocked you).
Without such a message it is an ordinary, counted lookup. This stops a stranger from using up
your lookups by sending messages that claim other people's numbers.

### `POST /v1/family/relay` (verified)

`{ "to": "<recipient keyId>", "envelope": "<b64url>", "idempotencyKey": "<8-64 [A-Za-z0-9_-]>" }`
→ `202 { "id": "rly_..." }`. The server checks only the envelope header (version `0x02`, suite
`0x01`, sender key id = yours, recipient key id = `to` and current) and never decrypts. It posts
`{"v":2,"type":"env","id","ts","spk":"<your public key, from the server>","env":"<envelope>"}`
to the recipient's inbox and keeps no copy. A block by the recipient is silent (`202`, nothing
sent). An ntfy failure is `502`; retry with the same `idempotencyKey` (replayed for 24 h, never
posted twice). Limits: 30 per hour, 6 per hour to one person, 60 per hour into one inbox.

### Add-requests (verified)

- `POST /v1/family/requests` — same body as relay, envelope of kind `addreq` → `202
  { "requestId": "req_...", "expiresAt": "..." }`. The recipient's inbox gets the `env` message
  (plus `"rq": "<requestId>"`) and a `{"v":2,"type":"sys","event":"requests_changed"}` hint.
  `409 request_exists` if you already have an open request to them. 10 per day, at most 5
  people who haven't answered yet. Expires after 7 days.
- `GET /v1/family/requests?dir=in|out` (omit `dir` for both) → `{ "requests": [ { "requestId",
  "dir", "state", "peerKeyId", "createdAt", "expiresAt", "envelope"?, "senderPublicKey"? } ] }`.
  `envelope` and `senderPublicKey` are included only for incoming pending requests.
  `state`: `pending`, `accepted`, `declined`, `expired`, `cancelled`. For outgoing requests a
  decline is never shown: it stays `pending` until it expires. Accepts are shown.
- `POST /v1/family/requests/:id/respond` (recipient) — `{ "decision": "accept" | "decline" |
  "block", "envelope": "<addresp, required for accept, addressed to the requester's current key>" }`
  → `{ "requestId", "state": "accepted" | "declined" }`. Accept relays the envelope to the
  requester. Decline sends nothing and blocks new requests from them for 30 days. Block also
  blocks their number. `409 conflict` if not pending, `404` if not yours.
- `DELETE /v1/family/requests/:id` (requester) — cancels an open request, `204`.

### Blocks

`POST /v1/family/blocks` and `DELETE /v1/family/blocks` with `{ "number": "+E164" }` → `204`.
`GET /v1/family/blocks` → `{ "count": 3 }` (the server stores only number HMACs, so it can't list
them; the app keeps its own list). A block silently stops relays, requests and lookups from that
number, also after it re-verifies on a new phone. Blocking declines pending requests from it.

`sys` messages on the inbox are hints only. On ntfy.sh anyone who knows a topic can post to it,
so the app reacts by calling `GET /v1/family/me` or `GET /v1/family/requests`, never by trusting
the message.

## Opt-out (recipients)

Anyone who receives a message can reply **STOP** to the shared number or the official business
number, and the server will never message that number again from any Urgent Ring account. Replying
**START** reverses this. A STOP sent to a Pro user's own number blocks only that user.
The client doesn't need to do anything. Sends to a blocked number come back as `skipped` /
`recipient_opted_out`.

## Suggested client flow

1. First launch: `POST /v1/devices`, then store the token.
2. After a purchase or at app start: `POST /v1/billing/verify`, then `GET /v1/me` to update the UI.
3. In Settings: link Telegram and/or (Pro) WhatsApp.
4. On a missed urgent call: get a location fix, then `POST /v1/send` with a fresh `idempotencyKey`
   from a WorkManager job (expedited, with network constraint). Retry with the same key, using
   exponential backoff, on network errors or 5xx.
5. Family v2: verify the number once (`verify/start`, `verify/confirm`), subscribe to the inbox.
   On a missed call from a Location sharing contact, `lookup` (cache 24 h), seal the location to
   their key and `relay`; if they aren't an app user, fall back to `POST /v1/send` as before.
