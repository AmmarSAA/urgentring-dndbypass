# Family v2: verified numbers, in-app encrypted delivery, add-requests

Status: **backend built** (`src/services/family/`, `src/familyRoutes.ts`, migration v3, tests in
`test/family-*.test.ts`); app side not built yet. Extends [API.md](API.md) (v1 client API) and
[DESIGN.md](DESIGN.md). The app-side plan is in [`../app/FAMILY_V2_APP_PLAN.md`](../app/FAMILY_V2_APP_PLAN.md).

Implementation notes (where the build is more specific than this design):

- `family_otps` also stores `number_masked` (built at `start`, copied to the identity at
  `confirm`), since the plaintext number is not kept between the two calls.
- `family_lookup_log` holds one row per counted call (`target_hmac` NULL) plus one per new
  distinct target. A call made only of free lookups stores nothing.
- `GET /v1/family/me` also returns `inboxAlerts`. Request `env` messages also carry
  `"rq": "<requestId>"` (a hint, like `sys`).
- The dev-log line uses the field `devOtp` (not redacted); every other field name that could
  carry a code, number, envelope, key or topic is redacted.
- A decline that hasn't expired yet counts as an open request for `409 request_exists` and the
  unanswered cap, so a 409/202 difference can't reveal the decline. Adding a block declines
  pending requests from that number.
- Blocks don't require the blocker to be verified. Requests sent while the recipient's pending
  cap is full are stored as `suppressed`.
- `DELETE /v1/family/me` keeps blocks and decline cooldowns other users made against the
  number, and the timestamp-only throttle counters (24 h), so delete + re-verify can't reset them.

## 0. What this replaces and what it keeps

Today two Urgent Ring phones can only exchange locations after pairing **in person by QR code**
(family push v1: a shared AES key in the QR code, messages over an ntfy topic, no server
involved). Family v2 lets two people who both have the app reach each other by **phone number**:

1. Each user verifies their own number once, with a 6-digit code that the server sends from the
   owner's WhatsApp (Cloud API template, else the shared pool).
2. A verified install registers an **X25519 public key**. The server creates a private **ntfy
   inbox topic** for it.
3. When A misses a call from B and B is in A's Location sharing list, A's phone looks up B's
   number. If B is a verified Urgent Ring user, A's phone encrypts the location to B's key and
   the server passes the opaque blob on to B's inbox (in-app, end-to-end encrypted). If B isn't
   an app user, the existing automatic WhatsApp channel (`POST /v1/send`, Basic and Pro) is used,
   as it is today.
4. B can **ask** A to add them to A's list (add-request). A accepts or declines in the app.

QR pairing (v1) stays as an optional alternative that needs no server and no number, and it is
not changed. Tiers are not changed: every v2 endpoint is free. Automatic WhatsApp still needs
Basic, as it does today.

Feature switch: `FEATURE_FAMILY_V2` (default `true`), reported as `features.familyV2` in
`GET /v1/features` and `GET /v1/me`. When it is off, every `/v1/family/*` endpoint except
`GET /v1/family/me` and `DELETE /v1/family/me` returns `403 feature_disabled`.

---

## 1. Endpoints

All of them need `Authorization: Bearer <device token>`, the same as v1. Bodies are JSON and at
most 8 KB. The error shape is the v1 shape: `{ "error": { "code", "message", ... } }`.
"Verified" means the calling device has a current row in `family_identities` (section 3).

### 1.1 `GET /v1/family/me`

```json
{
  "verified": true,
  "numberMasked": "+44•••••••321",
  "keyId": "q3U9cX8bT0e1mK2vYp4h7w",
  "inbox": { "server": "https://ntfy.urgentring.example", "topic": "fam_V1StGXR8_Z5jdHi6B-myT" },
  "verifiedAt": "2026-12-01T10:00:00.000Z",
  "moved": false,
  "pendingIncomingRequests": 1
}
```

- When the device is not verified: `{ "verified": false, "moved": <bool> }`. `moved: true` means
  this install's number was verified on another install within the last 30 days (section 5.4),
  so the app can say "Your number is now used on another phone".
- `numberMasked` keeps the country code and the last 3 digits. The server builds it during
  verification and stores only the masked form (section 3).

### 1.2 `POST /v1/family/verify/start`

Request: `{ "phoneNumber": "+447700900321", "channel": "whatsapp", "locale": "en" }`

- `phoneNumber`: E.164 (`^\+[1-9]\d{6,14}$`).
- `channel`: `"whatsapp"` (the only value for now; `"sms"` is reserved for the future
  `SmsOtpSender`, section 4.4, and returns `400 invalid_request` until then).
- `locale`: optional BCP-47 tag for the template language. Default `en`.

Response `202`:

```json
{ "verificationId": "vrf_3q2Gm7nU0sYb9QeX4w1c8A", "expiresInSec": 600, "resendAfterSec": 60,
  "deliveredVia": "whatsapp_cloud" }
```

`deliveredVia` is one of `whatsapp_cloud`, `whatsapp_pool` or `dev_log` (non-production only).
The response is the same whether or not the number is already verified on another install, so
it doesn't say whether a number uses Urgent Ring.

Errors:

| HTTP | code | When |
| --- | --- | --- |
| 400 | `invalid_request` | Bad number or channel |
| 403 | `feature_disabled` | `FEATURE_FAMILY_V2=false` |
| 422 | `delivery_blocked` | The number replied STOP to Urgent Ring earlier (global blocklist). `message` tells the user to send START to the Urgent Ring number first. |
| 422 | `not_on_whatsapp` | The pool route checked `onWhatsApp` and the number isn't a WhatsApp account (the Cloud API reports the same through Graph error 131026) |
| 429 | `rate_limited` | Any throttle in section 9. `Retry-After` is set. |
| 503 | `delivery_unavailable` | No OTP sender is configured or connected, and dev-log mode is off |
| 502 | `upstream_error` | Every configured sender failed with a transient error |

Calling `start` again for the same number from the same device before `resendAfterSec` returns
`429 rate_limited`. After that it replaces the earlier code: the old `verificationId` stops
working.

### 1.3 `POST /v1/family/verify/confirm`

Request:

```json
{ "verificationId": "vrf_...", "code": "482913",
  "publicKey": "<base64url, 32 bytes X25519>", "inboxAlerts": true }
```

Response `200`: the `GET /v1/family/me` object, with `verified: true`.

What happens, in one transaction:

1. Load the OTP row. It must belong to this device, must not be used or expired, and must have
   fewer than 5 failed attempts. Compare `HMAC(otpKey, verificationId + ":" + code)` with
   `timingSafeEqual`. A wrong code counts an attempt and returns
   `422 otp_invalid { attemptsLeft }`. The 5th wrong code burns the row: `429 otp_locked`.
2. Validate `publicKey`: it must decode to 32 bytes and must not be all zero or one of the known
   small-order points. The server computes the key id as
   `keyId = base64url(SHA-256("urgentring/family/keyid/v2" || publicKey)[0..16])`. The client
   never chooses it.
3. **Number transfer**: if `number_hmac` already belongs to another device, delete that
   device's identity (key and topic), cancel its pending requests in both directions, and write
   a `family_moved` tombstone for the old device (section 5.4).
4. If this device was already verified with a different number, its old identity is replaced
   in the same way.
5. Create a new inbox topic: `"fam_" + base64url(16 random bytes)`. Store it sealed (section 3).
6. Mark the OTP row as consumed.

Errors: `404 not_found` (unknown or replaced `verificationId`), `422 otp_expired`,
`422 otp_invalid`, `429 otp_locked`, `400 invalid_request` (bad key), `409 conflict` (the
same public key is already registered to another device; the client must generate a new one).

### 1.4 `POST /v1/family/key` (rotate key)

Request: `{ "publicKey": "<base64url 32 bytes>" }`. Verified only. Response `200`:
`{ "keyId": "..." }`. Peers that pinned the old key see an unknown key id on the next message
and look the number up again (see the app plan, "key changed"). Limit: 3 per day.

### 1.5 `POST /v1/family/inbox/rotate`

No body. Verified only. Issues a new topic and returns `{ "inbox": { "server", "topic" } }`.
For a user who thinks their topic leaked. Limit: 3 per day.

### 1.6 `DELETE /v1/family/me`

Deletes the identity (number HMAC, masked number, key, topic), every request to or from it
(pending and resolved), the blocks the device made, its lookup, relay and idempotency rows, and
its `family_moved` tombstone. Returns `204`. `DELETE /v1/devices/me` does the same as part of
its wipe. The device itself stays registered.

### 1.7 `POST /v1/family/lookup` (contact discovery)

Verified only.

Request: `{ "numbers": ["+447700900123", "+15551234567"] }` (1 to 20 numbers, E.164, unique).

Response `200`:

```json
{ "results": [
  { "number": "+447700900123", "found": true, "keyId": "...", "publicKey": "<b64url>",
    "caps": ["inbox_v2"] },
  { "number": "+15551234567", "found": false }
] }
```

- The only data returned is a public key, its id and a capability list. No name, no masked
  number, no verification date, no device id and no "last seen".
- `caps` is `["inbox_v2"]` today. A later version can add, for example,
  `"requests_v2"`.
- The server computes `HMAC(directoryKey, E.164)` for each number, looks it up, and throws the
  plaintext number away. Nothing about the lookup is stored except the rate-limit row
  (`family_lookup_log`: device, target HMAC, time; kept 48 h).
- A lookup of the caller's own number returns `found: false`.
- A number whose owner **blocked** the requester (section 7) returns `found: false`, the same
  as a number that isn't verified.
- **Free lookups**: a number whose device relayed a message or request to the caller in the
  last 24 hours doesn't count against the caller's lookup limits. That is how a receiver checks
  who sent a message (app plan, inbox handling).

Errors: `403 not_verified`, `429 rate_limited`.

### 1.8 `POST /v1/family/relay` (in-app delivery)

Verified only. Sends an end-to-end-encrypted envelope to another verified user's inbox.

Request:

```json
{ "to": "<recipient keyId>", "envelope": "<base64url, section 6>", "idempotencyKey": "<8-64 chars>" }
```

Response `202`: `{ "id": "rly_..." }`.

What the server checks (it can't read the envelope):

1. The envelope is valid base64url, at most 2048 characters, has version byte `0x02` and suite
   byte `0x01`, and is at least as long as the header plus a 16-byte tag.
2. `senderKeyId` in the header equals the **caller's** current key id. Otherwise
   `409 key_mismatch` with `which: "sender"`, which means the app holds a stale identity.
3. `recipientKeyId` in the header equals `to`, and `to` is a **current** key id. Otherwise
   `409 key_mismatch` with `which: "recipient"`, and the client looks the number up again.
   A key id that was never current returns the same response, so the answer doesn't depend on
   whether a key existed before.
4. Rate limits (section 9).
5. If the recipient blocked the sender, the server returns `202` but sends nothing (the
   sender isn't told about the block).
6. It wraps the envelope (section 6.4), adding the **sender's public key from
   `family_identities`** as `spk` (the client can't supply it), and POSTs it to the recipient's
   inbox topic. A non-2xx
   answer from ntfy returns `502 upstream_error`. The client retries with the same
   `idempotencyKey`; the server replays its stored response for 24 h and doesn't post again
   after a success.

The server keeps no copy of the envelope after the POST. ntfy keeps it for its cache duration
(12 h).

### 1.9 Add-requests

#### `POST /v1/family/requests`

Verified only. B asks A to be added to A's Location sharing list.

Request: `{ "to": "<A's keyId>", "envelope": "<base64url, kind addreq>", "idempotencyKey": "..." }`

Response `202`: `{ "requestId": "req_...", "expiresAt": "..." }`

- The same header checks as relay apply (sender key id equals the caller's, recipient key id
  equals `to`).
- The server stores the envelope (at most 2 KB, opaque) on the request row until the request
  is resolved or expires, so A can still fetch it after ntfy's 12 h cache has dropped it.
- The request is relayed to A's inbox like a relay message. A `sys` hint follows on A's inbox
  (section 6.4).
- If A blocked B, or B is still in the decline cooldown for A, the response is `202` with a
  normal-looking `requestId`. The request is stored as `state = 'suppressed'` and never
  delivered, then expires. B can't tell the difference.
- `409 request_exists` when B already has a pending request to A. That leaks nothing: B made
  that request.

#### `GET /v1/family/requests?dir=in|out`

Verified only. Lists the requests that involve the caller's current identity.

```json
{ "requests": [
  { "requestId": "req_...", "dir": "in", "state": "pending", "peerKeyId": "...",
    "createdAt": "...", "expiresAt": "...", "envelope": "<b64url, only for dir=in and state=pending>",
    "senderPublicKey": "<b64url, with envelope>" }
] }
```

- `state` is one of `pending`, `accepted`, `declined`, `expired`, `cancelled`. Requests the
  server marked `suppressed` are reported to the requester as `pending`, and then as
  `expired`. The recipient never sees them.
- An outgoing request that the recipient **declined** is also shown as `pending` until it
  expires, and then as `expired`. Declines are not reported, so nobody is pressured into
  accepting (see section 7). Accepts are reported.
- The server has no plaintext names or numbers. The app shows the details it decrypted from
  the envelope and keeps locally.

#### `POST /v1/family/requests/:id/respond`

Only the recipient can call this.

Request: `{ "decision": "accept" | "decline" | "block", "envelope": "<b64url, kind addresp, required for accept>" }`

Response `200`: `{ "requestId": "...", "state": "accepted" | "declined" }`

- `accept`: the server relays the `addresp` envelope to the requester's inbox. The envelope's
  recipient key id must be the requester's current key. If the requester re-verified on another
  phone in the meantime, the request was already cancelled (`404`).
- `decline`: nothing is sent. A row in `family_pair_cooldowns` stops new requests from that
  requester to this recipient for `FAMILY_REQUEST_DECLINE_COOLDOWN_DAYS` (30).
- `block`: the same as decline, and the requester's number HMAC is added to the recipient's
  blocks (section 7).
- The envelope is deleted from the row when the request is resolved.
- `409 conflict` if the request isn't pending. `404 not_found` if it doesn't exist or doesn't
  belong to the caller.

#### `DELETE /v1/family/requests/:id`

Only the requester can call this. A pending request becomes `cancelled` and its envelope is
deleted. Returns `204`.

### 1.10 Blocks

- `POST /v1/family/blocks` `{ "number": "+E164" }` returns `204`. The server stores
  `HMAC(directoryKey, number)` and keeps no plaintext.
- `DELETE /v1/family/blocks` `{ "number": "+E164" }` returns `204`.
- `GET /v1/family/blocks` returns `{ "count": 3 }`. The server can't list the numbers, because
  it only has hashes. The app keeps its own list.

A block stops (silently) relays, requests and lookups from devices whose verified number
matches. It is tied to the number, so it still holds after the blocked person re-verifies on a
new phone.

### 1.11 New error codes

| HTTP | code | Meaning |
| --- | --- | --- |
| 403 | `not_verified` | The endpoint needs a verified number. Show "Verify your number". |
| 409 | `key_mismatch` | `which: "sender" \| "recipient"`. Refresh the identity or look the number up again, then retry once. |
| 409 | `request_exists` | A pending request to that person already exists |
| 422 | `otp_invalid` | `attemptsLeft` is included |
| 422 | `otp_expired` | Start again |
| 422 | `delivery_blocked` | The number opted out of Urgent Ring messages (STOP) |
| 422 | `not_on_whatsapp` | No WhatsApp account for the number |
| 429 | `otp_locked` | 5 wrong codes. Start again after `Retry-After`. |
| 503 | `delivery_unavailable` | No OTP sender is available |
| 400 | `envelope_invalid` | Envelope malformed, too big, or an unknown version or suite |

---

## 2. Flows

### 2.1 In-app location after a missed call

```
B calls A (SIM or WhatsApp); A misses it; B is in A's list with "Urgent Ring app" selected
A: AutoLocationWorker -> FamilyPushChannel
   - QR pairing with B exists?  -> v1 path (unchanged)
   - else A verified && directory says B is an app user (cached <= 24 h, else lookup, 3 s budget)
       payload {kind:loc, from:A, to:B, loc, at, id} -> seal(A_priv, B_pub)  [section 6]
       POST /v1/family/relay {to: B.keyId, envelope}
server: checks the header key ids and the limits, blocks -> silent drop, wraps -> POST ntfy/<B inbox topic>
B: FamilyListenerService (stream) / FamilyPollWorker (15 min) -> inbox handler
   open(B_priv); check that the sender key belongs to the claimed number "from" (pin or lookup);
   no replay -> notification "A missed your call: their location" -> map
```

If B isn't an app user, or the in-app send can't go through, and A selected WhatsApp for B (or
the app's "use WhatsApp when the app can't be reached" fallback applies), A's phone calls
`POST /v1/send` as it does today. That message comes from the owner's numbers or the Cloud API
and is **not** end-to-end encrypted: the server builds the text.

### 2.2 Add-request

```
B: picks A's number -> lookup(A) -> found
   payload {kind:addreq, from:B, to:A, name:"Sam", req:<client nonce>} -> seal(B_priv, A_pub)
   POST /v1/family/requests -> requestId
server: stores the row (pending, expires in 7 d), relays the envelope plus a sys hint to A's inbox
A: notification "Sam (+44…123) asks to get your location when you miss their call"
   Accept -> app: adds B to the Location sharing list with the "Urgent Ring app" channel,
             pins B's key
             payload {kind:addresp, from:A, to:B, req, decision:accept, name}
             -> POST /requests/:id/respond accept
   Decline / Block -> POST respond (nothing goes to B)
B: addresp arrives -> "A added you"; GET /requests?dir=out shows accepted
```

Accepting makes A share with B, in one direction only. To share both ways, A sends B a request
of their own (the app offers this after accepting).

---

## 3. Data model (SQLite migration v3)

As before, no location and no plaintext phone number is written to disk. Number hashes use a
**separate** subkey from `recipient_hmac`, so the directory can't be joined with `send_log`
without the master key:

- `directoryKey = HKDF(ENCRYPTION_KEY, info="family-directory-v1")`. If `FAMILY_PEPPER` (32
  bytes base64) is set, it replaces the derived key, so the pepper can be stored apart from the
  WhatsApp-session key.
- `otpKey = HKDF(ENCRYPTION_KEY, info="family-otp-v1")`
- `topicKey = HKDF(ENCRYPTION_KEY, info="family-topic-v1")` is the AES-256-GCM key for inbox
  topics at rest, with AAD `"family-topic\0" + device_id`.

| Table | Columns | Notes |
| --- | --- | --- |
| `family_identities` | `device_id` PK → devices ON DELETE CASCADE, `number_hmac` UNIQUE, `number_masked`, `public_key` BLOB(32) UNIQUE, `key_id` UNIQUE, `key_epoch` INT, `topic_iv`, `topic_tag`, `topic_ct`, `ntfy_server`, `inbox_alerts` INT, `verified_at`, `updated_at` | One identity per device and per number |
| `family_retired_keys` | `key_id` PK, `retired_at` | Kept 30 d so `key_mismatch` for an old key looks the same as for an unknown one. Holds no device id. |
| `family_otps` | `id` PK (`vrf_` + 128-bit), `device_id`, `number_hmac`, `code_hmac`, `attempts`, `delivered_via`, `created_at`, `expires_at`, `consumed_at` | Pruned 24 h after expiry |
| `family_otp_events` | `subject` (`num:<hmac>`, `dev:<id>`, `global`), `ts` | Persistent throttle windows (section 9). Pruned after 24 h. Per-IP throttles live only in memory. |
| `family_requests` | `id` PK, `from_device`, `from_key_id`, `from_number_hmac`, `to_device`, `to_key_id`, `to_number_hmac`, `envelope` BLOB NULL, `state`, `idem_key`, `created_at`, `expires_at`, `resolved_at` | Envelope cleared when resolved. Resolved rows deleted after 30 d. |
| `family_pair_cooldowns` | `from_number_hmac`, `to_number_hmac`, `until` | Decline cooldown. PK on both columns. |
| `family_blocks` | `blocker_device`, `blocked_number_hmac`, `created_at` | PK on both columns. Deleted with the blocker. |
| `family_lookup_log` | `device_id`, `target_hmac`, `ts` | Lookup limits. Pruned after 48 h. |
| `family_relay_log` | `from_device`, `to_device`, `kind` (`loc` / `req` / `resp`), `ts` | Relay limits, the free-lookup rule and abuse review. Pruned after 7 d. Holds no envelope. |
| `family_idempotency` | `device_id`, `key`, `response`, `ts` | 24 h |
| `family_moved` | `device_id` PK, `ts` | "Your number moved" notice. 30 d. |

`number_masked` is the only part of the number kept in a readable form. It is a coarse hint for
the owner's own UI, and it is deleted with the identity.

The 15-minute maintenance timer also prunes the new tables. Rotating `ENCRYPTION_KEY` without
`FAMILY_PEPPER` makes every number HMAC and every sealed topic unreadable, so every user has to
verify again. README should say so.

---

## 4. OTP delivery

### 4.1 Code

- 6 digits from `crypto.randomInt(0, 1_000_000)`, zero-padded.
- Valid for 10 min (`OTP_TTL_MS`), at most 5 attempts, single use.
- Only `HMAC(otpKey, id + ":" + code)` is stored. The code never appears in logs: `code` is
  already in the pino redact list.

### 4.2 Senders (`src/services/otp.ts`)

```ts
export interface OtpSender {
  readonly name: 'whatsapp_cloud' | 'whatsapp_pool' | 'sms' | 'dev_log';
  available(): boolean;
  send(toE164: string, code: string, locale: string): Promise<OtpSendOutcome>;
}
export type OtpSendOutcome = { ok: true } | { ok: false; error: 'not_on_whatsapp' | 'transient' | 'failed' };
```

They are tried in order (`OTP_SENDERS`, default `cloud,pool`). The next sender is tried only
after `transient`; `not_on_whatsapp` and `failed` are final.

- **`CloudOtpSender`** (preferred). This is the owner's official WhatsApp Business number. It
  uses an AUTHENTICATION-category template `WA_CLOUD_OTP_TEMPLATE_NAME` (default
  `urgentring_verify`) with a copy-code button. Meta fixes the body text: "*{{1}}* is your
  verification code. For your security, do not share this code." plus the footer "This code
  expires in 10 minutes."

  ```json
  { "messaging_product": "whatsapp", "to": "447700900321", "type": "template",
    "template": { "name": "urgentring_verify", "language": { "code": "en" },
      "components": [
        { "type": "body", "parameters": [ { "type": "text", "text": "482913" } ] },
        { "type": "button", "sub_type": "url", "index": "0", "parameters": [ { "type": "text", "text": "482913" } ] }
      ] } }
  ```

  Graph errors map as in DESIGN.md section 6. It needs `WA_CLOUD_ENABLED` and a template
  approved by Meta.
- **`PoolOtpSender`**. This is one of the owner's shared Baileys numbers. It needs a
  **text-only** send on `WaSession` (new `sendText(toE164, text)`: the `onWhatsApp` check
  first, no location pin). The fixed text is:
  `Urgent Ring code: 482913. It expires in 10 minutes. Don't share it with anyone. If you didn't ask for this code, ignore this message.`
  It uses the pool's pacing and counters, plus its own cap `OTP_POOL_PER_DAY` (default 100
  across the pool), because unsolicited one-off messages are the main ban risk for pool numbers.
  It is off when `FEATURE_WA_POOL=false`.
- **`DevLogOtpSender`**. It is enabled only when `OTP_DEV_LOG=true`. Config validation refuses
  to start with `OTP_DEV_LOG=true` and `NODE_ENV=production`. It logs at `warn`:
  `{"msg":"DEV OTP","verificationId":"vrf_…","code":"482913"}`, with a special allow-list in
  the logger for this one line and without the number. It returns `deliveredVia: "dev_log"`.
  Tests use a capturing mock sender instead.
- **`SmsOtpSender`**. Interface only. It is a later provider hook (Twilio Verify, MessageBird
  and so on) and isn't registered until it exists.

### 4.3 Recipients who opted out

A number in the global `blocklist` (it replied STOP) gets `422 delivery_blocked` instead of a
code. OTPs never bypass STOP. Replying START to the Urgent Ring number unblocks it, as it does
today.

### 4.4 Why one global cap

Every Cloud API authentication message costs the owner money, and every pool message risks a
ban. `OTP_GLOBAL_PER_DAY` (default 2000) is a circuit breaker: once it is reached, `start`
returns `503 delivery_unavailable` and the server logs an alert. It counts attempts, not
successes.

---

## 5. Identity lifecycle

### 5.1 States (server)

```
none --start--> otp_pending --confirm ok--> verified --DELETE /family/me--> none
                     |                          |  \--confirm on another device--> none (+ moved tombstone)
                     +--5 bad / expired--> none |  \--DELETE /devices/me--> gone
                                                +--key rotate / inbox rotate--> verified (new key id / topic)
```

### 5.2 One number, one install

`number_hmac` is UNIQUE. The newest confirmed install wins (owner decision: "re-verification
transfers the number"). The previous install loses its key and topic straight away. Messages
already queued on ntfy for the old topic can still be read by the old phone, because they were
sealed to the old key that this phone holds. That is acceptable: they were meant for this
person's old phone.

### 5.3 Senders after a transfer

Peers holding the old key id get `409 key_mismatch (recipient)` on the next relay. They look the
number up again, find the new key, and the app shows "Security key changed for Sam" before it
pins the new key (app plan, section 4.5).

### 5.4 `family_moved`

On a transfer the old device gets a tombstone (30 d). `GET /v1/family/me` reports
`moved: true`. A `sys` hint `{"event":"number_moved"}` is also posted to the old topic, best
effort, so a running app notices quickly.

---

## 6. Crypto envelope (version 2, suite 1)

The server never decrypts anything. Only the app implements this, and the app plan has the test
vectors. The server only parses the fixed header (section 1.8).

### 6.1 Keys

- Identity key: a static X25519 key pair per verified install. The private key never leaves the
  phone (wrapped by an Android Keystore AES key, app backup off).
- `keyId(pub) = SHA-256("urgentring/family/keyid/v2" || pub)[0..16]`, which is 16 bytes and
  22 characters as base64url.

### 6.2 Binary layout (before base64url, no padding)

| Offset | Size | Field |
| --- | --- | --- |
| 0 | 1 | `version` = `0x02` |
| 1 | 1 | `suite` = `0x01` (X25519, HKDF-SHA256, AES-256-GCM) |
| 2 | 16 | `senderKeyId` |
| 18 | 16 | `recipientKeyId` |
| 34 | 32 | `ephemeralPublicKey` |
| 66 | 12 | `nonce` (random) |
| 78 | n+16 | `ciphertext` and GCM tag |

The header is bytes 0..77 (78 bytes) and is the AES-GCM associated data.

### 6.3 Derivation

```
Sender (S = sender static pair, R_pub = recipient public, E = fresh ephemeral pair):
  dh1 = X25519(E_priv, R_pub)
  dh2 = X25519(S_priv, R_pub)          # authenticates the sender (static-static)
Recipient:
  dh1 = X25519(R_priv, E_pub)
  dh2 = X25519(R_priv, S_pub)          # S_pub found from senderKeyId (pin or lookup)
Reject if dh1 or dh2 is all zero.
salt = SHA-256(header[0..66])           # version || suite || key ids || E_pub
info = "UrgentRing family v2" || S_pub || R_pub
key  = HKDF-SHA256(ikm = dh1 || dh2, salt, info, 32 bytes)
ct   = AES-256-GCM(key, nonce, plaintext, aad = header[0..78])
```

This is close to HPKE's authenticated mode (RFC 9180 `AuthEncap`), but with a fixed and simpler
layout. Every message gets a fresh key (new ephemeral key), so the random nonce never repeats
under one key.

### 6.4 Plaintext and ntfy wrapper

The plaintext is UTF-8 JSON, padded with a `"p"` filler string to the next 256-byte boundary so
that the message kind doesn't show in the length:

```json
{ "v": 2, "kind": "loc", "id": "<16 random bytes b64url>", "at": 1764590000000,
  "from": "+447700900321", "to": "+447700900123", "name": "Alex",
  "loc": { "lat": 51.50735, "lng": -0.12776, "acc": 12.5, "fix": 1764589990000 },
  "p": "......" }
```

| `kind` | Extra fields |
| --- | --- |
| `loc` | `loc` (required), `call`: `"sim"` or `"whatsapp"` (optional, display only) |
| `addreq` | `req` (client nonce, echoed in the response), `msg` (optional, at most 80 characters, shown as plain text) |
| `addresp` | `req`, `decision`: `"accept"` |

`from` and `to` are inside the ciphertext. The receiver rejects a message whose `to` isn't its
own verified number, and accepts `from` only if `senderKeyId` is the key the directory has for
that number (app plan, section 4.5). `at` and `id` are used for replay protection: a message is
accepted only if it is newer than the last one from the same peer, or its `id` hasn't been seen
in the last 24 h, and it is at most 12 h old.

What the server POSTs to `"{ntfy_server}/{topic}"` (body `text/plain`, header `Cache: yes`,
`Authorization: Bearer FAMILY_NTFY_TOKEN` if set, plus `Firebase: no` on ntfy.sh):

```json
{"v":2,"type":"env","id":"rly_…","ts":1764590000123,"spk":"<sender public key b64url>","env":"<envelope b64url>"}
{"v":2,"type":"sys","event":"requests_changed"}
{"v":2,"type":"sys","event":"number_moved"}
```

`sys` messages are **hints only**. The app never trusts their content. It responds by calling
the authenticated `GET /v1/family/me` or `GET /v1/family/requests`, because on ntfy.sh anyone
who guessed a topic could post to it.

### 6.5 Versioning

- `version` changes the layout. `suite` changes the algorithms within a layout. The server
  accepts exactly `(0x02, 0x01)` today. New pairs are added to an allow-list, and clients
  advertise them in `caps` (for example `"inbox_v2s2"`). A sender uses the highest suite that
  both sides list.
- The plaintext `v` changes the JSON schema. A receiver drops a `v` it doesn't know and logs it
  locally.
- QR pairing v1 (`"1." + base64url`, AES with a shared key) is a different format on different
  topics. The two never mix.

---

## 7. Add-request lifecycle and rules

```
pending --accept--> accepted   (addresp relayed to the requester)
   |------decline--> declined  (silent; 30 d pair cooldown)
   |------block----> declined  (silent; plus a block on the requester's number)
   |------requester DELETE--> cancelled
   |------7 days------------> expired
   |------either side re-verifies / deletes family data --> cancelled
(suppressed: created while blocked or in cooldown; never delivered; shown to the requester as pending, then expired)
```

- At most one pending request per (requester, recipient).
- A requester can send at most 10 requests a day (`FAMILY_REQUESTS_PER_DAY`), and to at most
  5 distinct recipients that haven't answered.
- A recipient holds at most 20 pending incoming requests (`FAMILY_MAX_PENDING_IN`). A request
  past that cap is stored as `suppressed`.
- The requester never learns whether a request was declined or blocked.
- Accepting changes nothing on the server except the request row. The family relationship lives
  only on A's phone (their Location sharing list). The server doesn't store "who shares with
  whom".

---

## 8. Relay to ntfy

- `FAMILY_NTFY_SERVER` is the only inbox server (default `https://ntfy.sh`). **Recommended for
  production:** a self-hosted ntfy next to the backend (a docker-compose service, a Caddy
  route) with `auth-default-access: read-only`, `cache-duration: 12h`, and a write-only user
  for the backend (`FAMILY_NTFY_TOKEN`). Then only the backend can post to inboxes, which stops
  topic spam, and ntfy.sh's per-IP limits for a single publisher (all relays come from the
  server's IP) don't apply.
- Publish timeout is 10 s. One retry after 1 s on network errors or 5xx. After that, return
  `502` and the client retries with backoff using the same idempotency key.
- The app subscribes to its inbox with the existing `NtfyClient` (stream and poll). It
  publishes nothing to its own inbox.
- With `FAMILY_NTFY_TOKEN` set, the server verifies at startup that it can publish (it posts a
  `sys` ping to a throwaway topic) and logs an error if not. It doesn't crash.

---

## 9. Abuse limits (defaults, all from env)

| Limit | Default | Error |
| --- | --- | --- |
| `verify/start` per number | 3 / hour, 6 / day (`OTP_PER_NUMBER_PER_HOUR`, `_PER_DAY`) | 429 |
| `verify/start` per device | 5 / day (`OTP_PER_DEVICE_PER_DAY`) | 429 |
| `verify/start` per IP (in memory) | 10 / hour (`OTP_PER_IP_PER_HOUR`) | 429 |
| `verify/start` resend gap | 60 s (`OTP_RESEND_AFTER_MS`) | 429 |
| OTP attempts | 5 per code (`OTP_MAX_ATTEMPTS`) | 422 then 429 `otp_locked` |
| OTP sends, global | 2000 / day (`OTP_GLOBAL_PER_DAY`), pool 100 / day (`OTP_POOL_PER_DAY`) | 503 |
| `verify/confirm` per device | 20 / hour | 429 |
| Lookup calls per device | 20 / hour (`FAMILY_LOOKUP_PER_HOUR`) | 429 |
| Distinct numbers looked up per device | 30 / day (`FAMILY_LOOKUP_DISTINCT_PER_DAY`); free lookups (section 1.7) excluded | 429 |
| Lookup per IP (in memory) | 60 / hour | 429 |
| Relays per sender | 30 / hour (`FAMILY_RELAY_PER_HOUR`) | 429 |
| Relays per (sender, recipient) | 6 / hour (`FAMILY_RELAY_PER_PAIR_PER_HOUR`); the app itself sends at most 1 per 15 min per contact | 429 |
| Messages into one inbox | 60 / hour (`FAMILY_INBOUND_PER_HOUR`) | 429 to the sender |
| Add-requests | 10 / day per requester, 1 pending per pair, 20 pending per recipient, 7 d TTL, 30 d decline cooldown | 202 suppressed / 409 / 429 |
| Key or inbox rotation | 3 / day each | 429 |
| Everything | the existing 120 / min per device | 429 |

Verification already ties an identity to a real WhatsApp account. Play Integrity on
`POST /v1/devices` stays the planned future hardening (DESIGN.md section 11).

---

## 10. Retention

| Data | Kept |
| --- | --- |
| Plaintext phone numbers | Not stored. In memory only while the OTP is sent or a lookup is hashed. |
| Number HMAC and masked number, public key, sealed topic | Until `DELETE /v1/family/me`, `DELETE /v1/devices/me`, a transfer to another install, or the device's token idle for 365 days |
| Retired key ids | 30 d |
| OTP rows | 24 h after expiry. Throttle counters 24 h. |
| Pending request envelope | Until resolved or expired (at most 7 d) |
| Resolved request metadata | 30 d. Cooldowns 30 d. |
| Blocks | Until removed, or the blocker deletes their data |
| Lookup log | 48 h. Relay log 7 d. Idempotency 24 h. Moved tombstone 30 d. |
| Location envelopes | Not stored by the backend. ntfy caches the opaque blob for up to 12 h. |
| Locations in plaintext | Never reach the server for in-app delivery. For WhatsApp delivery, the same as `/v1/send` today (in memory while sending). |

---

## 11. Threat model

| Threat | Mitigation |
| --- | --- |
| **Enumerating the user base** (who uses Urgent Ring) | Lookups are only for verified requesters, cost a real WhatsApp account to obtain, and are capped at 20 per hour and 30 distinct per day per device, plus 60 per hour per IP. Numbers are only stored as a peppered HMAC. Responses hold a key and caps only. `verify/start` responds the same for known and unknown numbers. A number that blocked you looks unregistered. What is left: a verified user can confirm that a number they already know uses Urgent Ring (the same as Signal or WhatsApp). This is disclosed in the policy. |
| **Server reads locations** | In-app messages are sealed on the phone to the recipient's X25519 key. The server and ntfy see only an opaque blob, two key ids, timing and size (padded). |
| **Server or DB swaps keys (man-in-the-middle)** | Trust on first use: the app pins the first key it sees for each number and shows "security key changed" when it changes. QR pairing stays available as an out-of-band channel that the server can't touch. Residual risk: a malicious server could hand out a wrong key at first contact. This is disclosed. Optional later: compare safety numbers by QR. |
| **Spoofed sender** ("Mom's location" from a stranger) | The static-static DH binds the message to the sender's key. The server checks that `senderKeyId` is the caller's key. The receiver checks that the key belongs to `from` through the directory or a pin. Messages from senders who aren't in the user's contacts, Location sharing list, accepted requests or QR pairings are shown as a quiet "request", never as an alert. The user can block them. |
| **Key compromise impersonation** | If a recipient's private key leaks, an attacker can forge messages to that recipient (a known property of static-static DH). Mitigation: keys never leave the phone (Keystore-wrapped, no backup), and the user can rotate the key. |
| **OTP abuse** (WhatsApp "pumping", cost, pool bans) | Per-number, per-device, per-IP and global caps, a resend gap, Cloud API authentication templates preferred, a pool daily cap, the STOP blocklist respected. Codes are 6 digits, 10 min, 5 attempts, single use, and stored as HMAC. |
| **Number takeover** (someone verifies my number) | They would need my WhatsApp messages. If my WhatsApp is compromised, re-verifying moves the number back to me and invalidates the attacker's key. My peers see "security key changed". |
| **Topic leak** | The inbox topic is 128 bits, sealed at rest, and never shown to other users (senders address key ids). With self-hosted ntfy only the backend can publish. Contents stay sealed anyway. The user can rotate it. `sys` hints are untrusted. |
| **Spam add-requests or relays** | Verified-only, daily caps, one pending request per pair, a pending cap per recipient, silent suppression for blocks and cooldowns, inbound caps per inbox. |
| **Replay** | Unique `id` and increasing `at` per peer, a 12 h maximum age, and `to` inside the ciphertext. Header key ids in the AAD stop cut-and-paste between recipients. |
| **Metadata on the server** | The server knows that device X verified a number (HMAC and masked), and who relayed to whom and when (7 d), and request metadata (30 d). The server does not store who shares locations with whom. This is all disclosed. |
| **WhatsApp fallback** | Not end-to-end encrypted: the server builds and sends the text (DESIGN.md section 7). The disclosure says so. |
| **Data in logs** | New redaction paths: `phoneNumber`, `numbers`, `code`, `envelope`, `publicKey`, `topic`. Request logs stay method, route and status only. |

---

## 12. Implementation map (backend)

| File | Change |
| --- | --- |
| `src/config.ts` | `FEATURE_FAMILY_V2`, `FAMILY_*`, `OTP_*` (all optional with defaults); refuse `OTP_DEV_LOG` in production |
| `src/db.ts` | Migration v3 with the tables in section 3 |
| `src/crypto.ts` | `directoryHmac`, `otpHmac`, `sealTopic` / `openTopic`, `keyIdOf(pub)`, `isValidX25519Public(pub)` |
| `src/services/family/identity.ts` | Verify start and confirm, transfer, rotate, delete, moved tombstone |
| `src/services/family/otp.ts` | `OtpSender` plus the Cloud, Pool, DevLog and SMS-stub senders, throttles |
| `src/services/family/directory.ts` | Lookup with limits and free lookups |
| `src/services/family/relay.ts` | Envelope header parse and checks, wrapper, ntfy publisher (`NtfyPublisher` interface, mocked in tests), idempotency |
| `src/services/family/requests.ts` | Request lifecycle, cooldowns, suppression, blocks |
| `src/whatsapp/session.ts` | `sendText(toE164, text)` (onWhatsApp check, no location) |
| `src/whatsapp/cloudApi.ts` | `sendAuthTemplate(toE164, code, lang)` |
| `src/app.ts` | Routes, the `features.familyV2` flag, `DELETE /v1/devices/me` cascade |
| `src/logger.ts` | Redaction paths, dev OTP allow-list |
| `API.md`, `DESIGN.md`, `README.md` | Document the endpoints, tables, env and the ntfy self-host recipe |
| `docker-compose.yml`, `Caddyfile.example` | Optional `ntfy` service and route |

### Backend tests (vitest, `--no-file-parallelism`)

- OTP: 6 digits; expiry; 5 wrong codes lock the code; a new start replaces the old code; the
  resend gap; per-number, per-device, per-IP and global throttles; `delivery_blocked` for a
  STOP number; Cloud first, then a transient error falls back to the pool, `not_on_whatsapp`
  is final; dev-log only outside production (config test); the code is never in logs
  (capture the pino stream).
- Confirm: the server computes the key id; bad or small-order keys are rejected; a duplicate
  public key gives 409; a number transfer deletes the old identity, cancels requests and
  writes a moved tombstone; re-verifying with another number replaces the identity.
- Lookup: verified-only; at most 20 numbers; found and not-found shapes contain only key and
  caps; your own number is not found; a blocker looks not found; distinct-per-day cap; the
  free-lookup exemption after an inbound relay; nothing kept except the log row.
- Relay: header parse; version and suite allow-list; sender key id must equal the caller's;
  stale recipient gives 409 `key_mismatch`; a blocked sender gets 202 and nothing posted
  (assert on the mock ntfy); per-pair, per-sender and inbound limits; idempotent replay;
  a ntfy 5xx gives 502 with no idempotency row; size limit.
- Requests: create, list, accept relays the response; a decline is silent and starts the
  cooldown (the next request is suppressed and the requester still sees pending, then
  expired); block; cancel; expiry by the maintenance timer; one pending per pair; the pending
  cap for the recipient; re-verify cancels.
- Deletion: `DELETE /v1/family/me` and `DELETE /v1/devices/me` remove every family row for
  the device.
- Features: `familyV2` in `/v1/features` and `/v1/me`; when off, 403 `feature_disabled`
  except `GET` and `DELETE /family/me`.
- Migration: a v2 database upgrades to v3 and keeps its data.
