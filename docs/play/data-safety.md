# Data safety form, v0.3.0 (versionCode 5)

Play Console: **App content → Data safety**. This replaces section 5 of
`docs/PLAY_CONSOLE_CHECKLIST.md` (v0.2.0 had no server; v0.3.0 does).

Sources: `PRIVACY_POLICY.md` (authoritative policy text), `docs/index.html` (hosted copy),
`backend/FAMILY_V2.md` (sections 1, 3, 8), `backend/API.md` (`POST /v1/devices`,
`DELETE /v1/devices/me`), `backend/README.md` (risks 3 and 8, which list what the form must
disclose), `app/src/main/java/com/dndbypass/urgentring/backend/ApiModels.kt` (`SendRequest`:
`to`, `senderName`, `lat`, `lng`, `accuracyM`, `fixTimeMillis`, `timeZone`),
`backend/BackendClient.kt` (every endpoint the app calls), `backend/BackendConfig.kt` (https
only in release), `app/src/main/AndroidManifest.xml`.

## Play definitions used

- **Collected** = sent off the device by the app (to us or anyone), unless an exemption applies.
  Exemptions that matter here: data that is **end-to-end encrypted** so no one but sender and
  recipient can read it; data only processed **on the device**; and data the user sends
  themselves through another app (**user-initiated**, e.g. tap-to-send opens the SMS app).
- **Shared** = transferred to a **third party**. Not sharing: a **service provider** that
  processes data for us, or a **user-initiated** transfer the user reasonably expects.
- **Our own infrastructure** (the Urgent Ring API at `ur-api.z88.tech` and our self-hosted ntfy
  at `ur-ntfy.z88.tech` on our Oracle VM) is first party, not a third party.

## Overview answers

| Question | Answer | Why |
|---|---|---|
| Does your app collect or share any of the required user data types? | **Yes** | Location, phone number, contacts' numbers, name, device IDs (below). |
| Is all of the user data collected by your app encrypted in transit? | **Yes** | Release builds talk to the backend over https only (`BackendConfig.kt`; the cleartext exception is in `src/debug/AndroidManifest.xml` only). ntfy servers must be https (`PairingInvite.normalizeServer`). Automatic SMS (not encrypted) is debug-only and not in the release build; tap-to-send SMS is sent by the user's SMS app (user-initiated, not app collection). |
| Do you provide a way for users to request that their data is deleted? | **Yes** | In app: Family → Your number → Remove; Plans → Delete my server data. Web: `https://ammarsaa.github.io/urgentring-dndbypass/delete.html` (email `contact@ammarsaa.com`). |
| Does your app allow users to create an account? | **Yes**, phone number + one-time code (verified number on the Family screen, optional) | A server-side identity is created. Play then requires an in-app deletion path (Family → Your number → Remove) and a **Delete account URL**: `https://ammarsaa.github.io/urgentring-dndbypass/delete.html`. |
| Account creation method | "Other" or "Phone number" (one-time code sent by WhatsApp) | No username/password, no Google sign-in. |
| Committed to Play Families Policy | Not applicable | Target audience is 13+ and the app is not directed at children. |
| Independent security review | No | |
| Advertising ID (App content → Advertising ID) | **No** | No ads SDK, no `AD_ID` permission. |

## Per data type

Legend: **Opt.** = optional for the user (they can use the app without it).

| Category → type | Collected | Shared | Ephemeral | Required / Opt. | Purposes |
|---|---|---|---|---|---|
| Location → **Precise location** | **Yes** | **Yes** | No | Optional | App functionality |
| Location → **Approximate location** | **Yes** | **Yes** | No | Optional | App functionality |
| Personal info → **Name** | **Yes** | **Yes** | No | Optional | App functionality |
| Personal info → **Phone number** | **Yes** | **Yes** | No | Optional | App functionality, Account management, Fraud prevention, security and compliance |
| Contacts → **Contacts** | **Yes** | **Yes** | No | Optional | App functionality, Fraud prevention, security and compliance |
| Device or other IDs → **Device or other IDs** | **Yes** | No | No | Required when any server feature is used; otherwise not sent | App functionality, Account management, Fraud prevention, security and compliance |
| Financial info → **Purchase history** | **Yes** | No | No | Optional | App functionality |
| Messages (emails, SMS, other in-app messages) | **No** | No | | | |
| App activity → App interactions, search, other actions | **No** | No | | | |
| App info and performance → Crash logs, Diagnostics | **No** | No | | | |
| Photos and videos, Audio, Files, Calendar, Health, Web browsing | **No** | No | | | |
| Personal info → Email address, User IDs, Address, other | **No** | No | | | |

### Location (precise and approximate)

- **What leaves the phone:** after a missed call from a contact the user set to share
  automatically, `SendRequest` carries `lat`, `lng`, `accuracyM`, `fixTimeMillis` and
  `timeZone` to the Urgent Ring server, which writes the WhatsApp (or Telegram) message
  (`ApiModels.kt`, `locationshare/channel/ServerLocationChannels.kt`; policy "Optional paid
  plans"). During testing every device has Basic for free, so this path is open to everyone.
- **Not collected on the other paths:** in-app alerts are end-to-end encrypted on the phone
  (X25519 + HKDF-SHA256 + AES-256-GCM, `backend/FAMILY_V2.md` section 6); the server and ntfy
  see only ciphertext. QR pairing is end-to-end encrypted through ntfy. Tap-to-send is sent by
  the user from their own SMS/WhatsApp app. These alone would be exempt.
- **Shared: Yes** - the server hands the location link to **WhatsApp / Meta** (pool number via
  Baileys, later the Cloud API) and **Telegram** to deliver it to the chosen contact. The
  user-initiated exemption could be argued (the user picked the recipient and turned automatic
  sending on), but the message is sent later without a tap, through a third party that is not
  our contracted processor, so declaring "shared" is the safer, consistent answer.
- **Ephemeral: No** - the server does not store location, but messages can wait in the pool
  send queue in memory and the copy delivered through WhatsApp/Telegram persists there.
- **Optional:** the feature is off by default.

### Personal info → Name

- The **sender name** the user types (e.g. "Ammar") is sent with every server send
  (`SendRequest.senderName`) and put in the message text. The server keeps it only as a
  keyed hash (policy "What the server keeps"). **Shared: Yes**, it is in the WhatsApp/Telegram
  message text.
- The add-request name is end-to-end encrypted (exempt).

### Personal info → Phone number (the user's own)

- Sent to the server to verify the number (`POST /v1/family/verify/start`,
  `BackendClient.familyVerifyStart`). After verification the server keeps only a keyed hash
  and a masked form (`family_identities.number_hmac`, `number_masked`, FAMILY_V2 section 3).
- **Shared: Yes** - the number and the one-time code are handed to WhatsApp (Urgent Ring's
  pool number now, later Meta's Cloud API) to deliver the code. If you treat WhatsApp as a
  service provider for OTP delivery you could answer No, but with a Baileys pool number there
  is no processor agreement, so declare Yes.
- Pro own-number linking (`POST /v1/whatsapp/link`) also sends the user's WhatsApp number, but
  Pro is off for this release.
- Purposes: App functionality (in-app alerts), Account management (the verified identity),
  Fraud prevention (OTP and lookup rate limits).

### Contacts (numbers of people the user picks)

- Only numbers the user adds, never the address book. Sent for: automatic WhatsApp delivery
  (`SendRequest.to`, the recipient's number), contact discovery
  (`POST /v1/family/lookup`, 1 to 20 numbers the user already chose), and add-requests (the
  number asked). The server HMACs lookup and request numbers and discards the plain number;
  logs keep only keyed hashes (lookup log 48 h, request records 30 days, send log 30 days;
  FAMILY_V2 sections 1.7 and 3; policy "Where that data goes").
- **Shared: Yes** - the recipient's number goes to WhatsApp/Meta to deliver the message.
- Contact names and the contact list are read on the device only and never transmitted
  (`READ_CONTACTS`, `data/ContactLookup.kt`).

### Device or other IDs

- **Install id and access token**: issued by the server on `POST /v1/devices` (request body is
  only `platform` and `appVersion`; `backend/API.md`), stored in the app and sent with every
  API call. Not the Android ID, IMEI or advertising ID.
- **Public key, key id and ntfy inbox name** for verified numbers (FAMILY_V2 section 3).
- Not shared. Purposes: App functionality, Account management, Fraud prevention (the relay log
  "which install sent to which, when" is kept 7 days for abuse limits).

### Financial info → Purchase history

- When a plan is bought or restored, the app sends the Google Play **purchase token** and
  product id to the server (`BackendClient.verifyPurchase`, `POST /v1/billing/verify`), which
  checks it with Google Play and keeps a hash of the token and the subscription status.
- **Answer: Yes, collected, not shared** (Google Play is the billing provider), optional,
  purpose App functionality. In v0.3.0 the purchase buttons are hidden and no purchase can
  start while the promo runs, but the billing library ships and at every app start
  `BillingManager.onAppStart` queries Google Play and, for a subscription the account already
  owns (for example a license tester from the versionCode 4 Alpha), still sends its purchase
  token to `/v1/billing/verify`. So the data type can be collected in this build.

### Feature check (not collection)

- Every install, including ones that never use a server feature, calls `GET /v1/features` at
  most every 6 hours (`TierRepository.refreshIfStale`, `STALE_AFTER_MILLIS`) to learn which
  features are on and whether the free promo is running. The request carries no identifier,
  token or user data (only what any HTTPS request carries, the IP address, which the server
  does not log), so nothing is declared for it. The privacy policy mentions it.

### Why "Messages" is No

- The location message is composed by our server from the location, sender name and
  recipient, all declared above; the user writes no message content that we receive.
- The add-request note (up to 80 characters) is end-to-end encrypted to the recipient (exempt).
- Notification access reads only WhatsApp **call** notifications on the device and never
  their message text, and nothing about them is transmitted (policy "Optional: WhatsApp
  calls ringing through"; `screening/WhatsAppCallListener.kt`).
- If Pro own-number linking is ever turned on, revisit: the server then receives the user's
  incoming WhatsApp messages while linked (ignored, not stored, except STOP/START).

### Why "App activity" and "App info and performance" are No

- No analytics or crash SDK. The Debug logs screen is local; it leaves the phone only if the
  user copies it into an email (user-initiated).
- The send log and relay log are delivery records for the declared data types and are covered
  by their "Fraud prevention" purpose.

### Third parties and our own services

| Service | Role | Gets | Form treatment |
|---|---|---|---|
| WhatsApp / Meta | Delivers automatic location messages and OTP codes | Message text (sender name + map link), recipient number; user's number + code | **Shared** (Location, Name, Phone number, Contacts) |
| Telegram | Delivers automatic location to linked chats (if enabled on the server) | Message text, chat id | **Shared** (same types) |
| Google Play | Billing | Purchase token | Not sharing (billing provider) |
| ntfy (self-hosted, `ur-ntfy.z88.tech`) | Our relay for verified-number inboxes | Ciphertext only, inbox name, IP | First party; ciphertext is exempt |
| ntfy.sh (QR pairing default) | Third-party relay | Ciphertext only, random channel, IP | E2E encrypted, not declared; mentioned in the policy |
| Mobile carrier / user's SMS or WhatsApp app | Tap-to-send | What the user sends | User-initiated, not declared |

## Before submitting

- The privacy policy URL must show **Last updated: November 29, 2026** and the "Account and
  data deletion" section (`docs/index.html` must be on `main` for GitHub Pages).
- Done: the release build's backend URL is https (`BACKEND_BASE_URL` in
  `app/build.gradle.kts` is `https://ur-api.z88.tech`). The server must be live at that URL
  before testers install (`backend/deploy/DEPLOY.md`).
- If the QR-pairing ntfy default moves from `ntfy.sh` to `ur-ntfy.z88.tech`, update the table
  above and the policy.
