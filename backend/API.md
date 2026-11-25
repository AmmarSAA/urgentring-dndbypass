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
entitlement record, send history, and the device itself. After this the token stops working.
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
  "tierExpiresAt": "2026-12-23T10:00:00.000Z",
  "productId": "urgentring_pro_monthly",
  "subscriptionState": "SUBSCRIPTION_STATE_ACTIVE",
  "features": { "waPool": true, "waOwnLink": true, "waCloud": true, "telegram": true },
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
`waCloud` (official WhatsApp Business messages, Pro), `telegram` (the bot). The server owner can
turn `waPool` and `waOwnLink` off at any time (`FEATURE_WA_POOL`, `FEATURE_WA_OWN_LINK`). When a
feature is `false` the app should hide or disable it and say it's not available right now; the
server also stops routing sends to it and `POST /v1/whatsapp/link` returns `403 feature_disabled`.
Clients built before this field existed see no `features` key and should treat every feature as on.

### `GET /v1/features` (no auth)

`{ "features": { "waPool": true, "waOwnLink": true, "waCloud": false, "telegram": true } }`, the
same object as in `GET /v1/me`. The paywall calls it before the install has registered, so it
never advertises a switched-off feature. It takes no input and stores nothing.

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
{ "tier": "basic", "tierExpiresAt": "2026-12-23T10:00:00.000Z", "productId": "urgentring_basic_monthly",
  "subscriptionState": "SUBSCRIPTION_STATE_ACTIVE", "acknowledged": true }
```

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
