# Urgent Ring backend

When an urgent call is missed, this server automatically sends the user's location to the
person who called (on WhatsApp) and/or to the user's own Telegram chat. The Android app calls
`POST /v1/send`, and the server checks the user's Google Play membership before anything goes out.

| Plan | Price | What the server does |
| --- | --- | --- |
| Free | free | Nothing. Only the app's own features work. |
| Basic | $0.99/mo (`urgentring_basic_monthly`) | Sends WhatsApp from Urgent Ring's shared numbers (Baileys) and posts to Telegram through the shared bot |
| Pro | $2.99/mo (`urgentring_pro_monthly`) | Everything in Basic, plus the official WhatsApp Business Cloud API and the option to send from the user's own WhatsApp number |

- [API.md](API.md): the contract the Android client codes against.
- [DESIGN.md](DESIGN.md): internals, data model, encryption, threat model and retention.
- [Risks](#risks): read this section before launching.

## Requirements

- Node 24 LTS. Node 22 also works. Node 20 is end-of-life and is not supported, because
  `better-sqlite3@13` needs Node 22 or later.
- A small Linux VPS with 1 vCPU and 1–2 GB RAM, Docker, and a domain name for HTTPS.

## Local development

```bash
cd backend
npm ci
cp .env.example .env        # then fill in ENCRYPTION_KEY, ADMIN_TOKEN, etc.
npm run build
npm test                    # typecheck + vitest (Baileys, Telegram, Google, Graph API are mocked)
npm run dev                 # builds and starts with .env
```

Generate the secrets with:

```bash
openssl rand -base64 32     # ENCRYPTION_KEY
openssl rand -hex 32        # ADMIN_TOKEN, WA_CLOUD_VERIFY_TOKEN, TELEGRAM_WEBHOOK_SECRET
```

## Environment variables

`.env.example` documents every variable. The main ones:

| Variable | Required | Purpose |
| --- | --- | --- |
| `ENCRYPTION_KEY` | yes | 32 bytes in base64. Encrypts WhatsApp sessions (AES-256-GCM) and keys the recipient hashes. **If you lose it, every WhatsApp link has to be paired again.** Keep a backup somewhere other than the data volume. |
| `ADMIN_TOKEN` | for the pool CLI | Bearer token for the admin API, which listens on loopback only |
| `PUBLIC_BASE_URL`, `TRUST_PROXY` | behind Caddy | Public URL, and per-IP limits that work behind the proxy |
| `PLAY_PACKAGE_NAME`, `PLAY_PRODUCT_BASIC`, `PLAY_PRODUCT_PRO` | yes | Play identifiers |
| `PLAY_SERVICE_ACCOUNT_JSON` or `PLAY_SERVICE_ACCOUNT_FILE` | for billing | Service-account key. Without it, `/v1/billing/verify` returns 503. |
| `RTDN_AUDIENCE` + `RTDN_SERVICE_ACCOUNT_EMAIL`, or `RTDN_SHARED_SECRET` | for RTDN | Authenticates Pub/Sub push requests |
| `TELEGRAM_MODE`, `TELEGRAM_BOT_TOKEN`, `TELEGRAM_BOT_USERNAME`, `TELEGRAM_WEBHOOK_SECRET` | for Telegram | `polling` (default), `webhook` or `off` |
| `WA_CLOUD_*` | for Pro Cloud API | Token, phone-number id, template name and language, Graph version, app secret, verify token |
| `FEATURE_WA_POOL`, `FEATURE_WA_OWN_LINK` | no (default `true`) | Remote kill switches for the two Baileys features (shared-number pool, Pro "link my own WhatsApp"). See "Switching the WhatsApp-Web features off" below. |
| `WA_POOL_ENABLED`, `WA_USER_LINK_ENABLED` | no (default `true`) | Whether the server runs the pool / own-number sessions at all |
| `POOL_LIMIT_PER_MINUTE/HOUR/DAY`, `POOL_MIN_GAP_MS`, `POOL_JITTER_MS` | no | Per-number send limits and pacing for the shared numbers |
| `DEVICE_LIMIT_PER_HOUR/DAY`, `RECIPIENT_LIMIT_PER_HOUR`, `DEVICE_MAX_RECIPIENTS_PER_DAY`, `DEVICE_NOT_ON_WA_PER_DAY` | no | Anti-abuse limits (counted per subscription, every attempt counts) |
| `ENTITLEMENT_MOVES_PER_DAY`, `ENTITLEMENT_MOVES_PER_30_DAYS`, `RESTORE_PREV_DEVICE_IDLE_MS` | no | Limits on moving a purchase to another install ("restore") |
| `BILLING_VERIFY_PER_DEVICE_PER_HOUR`, `BILLING_VERIFY_PER_IP_PER_HOUR`, `WEBHOOK_REQUESTS_PER_IP_PER_MINUTE` | no | Protects the Play API quota and the webhook endpoints |
| `FEATURE_FAMILY_V2` | no (default `true`) | Family v2: number verification, in-app encrypted delivery, add-requests (free). See "Family v2" below. |
| `FAMILY_PEPPER` | recommended | 32 bytes base64. Keys the number directory hashes. Without it they are derived from `ENCRYPTION_KEY`. |
| `FAMILY_NTFY_SERVER`, `FAMILY_NTFY_TOKEN` | no (default `https://ntfy.sh`) | Inbox server for in-app delivery, and the backend's write token on a self-hosted ntfy |
| `FAMILY_NTFY_PUBLISH_URL` | no | Internal origin the backend publishes to for inboxes on `FAMILY_NTFY_SERVER` (e.g. `http://urgentring-ntfy:8080`) |
| `FREE_PROMO_TIER`, `FREE_PROMO_UNTIL` | no (default `none`) | Launch promo: every device gets at least this tier until the optional ISO date; reported as `promo` in `/v1/me` and `/v1/features` |
| `OTP_SENDERS`, `OTP_DEV_LOG`, `OTP_*`, `WA_CLOUD_OTP_TEMPLATE_NAME`, `WA_CLOUD_OTP_TEMPLATE_LANGS` | no | Verification-code senders (`cloud,pool`), dev logging (refused in production), and code throttles |
| `FAMILY_LOOKUP_*`, `FAMILY_RELAY_*`, `FAMILY_INBOUND_PER_HOUR`, `FAMILY_REQUEST*`, `FAMILY_MAX_PENDING_IN` | no | Discovery, relay and add-request abuse limits (FAMILY_V2.md section 9) |

## Deploy on a small VPS (Docker + Caddy)

1. **Server prep** (Debian/Ubuntu):
   ```bash
   sudo apt update && sudo apt install -y docker.io docker-compose-plugin caddy
   sudo ufw allow 22,80,443/tcp && sudo ufw enable
   ```
2. **DNS:** create an `A` record for `api.example.com` pointing at the VPS IP.
3. **App:**
   ```bash
   git clone <repo> && cd <repo>/backend
   cp .env.example .env && nano .env          # set secrets; TRUST_PROXY=true; PUBLIC_BASE_URL=https://api.example.com
   docker compose up -d --build
   docker compose logs -f backend
   ```
   Compose publishes the app only on `127.0.0.1:8080`. The admin port 8081 stays inside the
   container. The SQLite database lives in the `urgentring-data` volume.
4. **HTTPS:** copy `Caddyfile.example` to `/etc/caddy/Caddyfile`, set your domain, then run
   `sudo systemctl reload caddy`. Caddy gets and renews the Let's Encrypt certificate by itself.
5. **Check:** `curl https://api.example.com/healthz` should return `{"ok":true}`.
6. **Backups:** take a nightly
   `docker run --rm -v backend_urgentring-data:/d -v $PWD:/b alpine tar czf /b/data-$(date +%F).tgz -C /d .`
   and store `ENCRYPTION_KEY` separately (in a password manager). A backup is useless without
   the key, and that is intentional.
7. **Updates:** `git pull && docker compose up -d --build`. Shutdown is graceful: WhatsApp
   sockets are closed without logging out, so the sessions resume after the restart.

## Telegram bot (@BotFather)

1. In Telegram, open **@BotFather** and send `/newbot`. Choose a name (for example
   "Urgent Ring") and a username ending in `bot` (for example `UrgentRingBot`).
2. Copy the token into `TELEGRAM_BOT_TOKEN`, and put the username (without `@`) in `TELEGRAM_BOT_USERNAME`.
3. Recommended settings in BotFather:
   - `/setjoingroups`: **Enable**, so users can add the bot to a family group.
   - `/setprivacy`: **Enable**. The bot only needs `/link` commands, not group messages.
   - `/setcommands`:
     ```
     link - Link this chat with the code from the Urgent Ring app
     unlink - Stop Urgent Ring posting in this chat
     help - How it works
     ```
4. Long polling (`TELEGRAM_MODE=polling`) needs no extra setup. For webhooks, set
   `TELEGRAM_MODE=webhook`, `TELEGRAM_WEBHOOK_SECRET` and `PUBLIC_BASE_URL`. The server
   registers `https://<domain>/v1/telegram/webhook` itself.

## Shared WhatsApp numbers (Basic pool)

Use dedicated numbers, one SIM or eSIM each, that have been on WhatsApp (or WhatsApp Business)
on a real phone for a while. Don't use anyone's personal number.

```bash
# inside the running container:
docker compose exec backend npm run pool -- add +447700900123
#   prints:  Pairing code for +447700900123:  ABCD-EFGH
#   On that phone: WhatsApp > Settings > Linked devices > Link a device >
#   "Link with phone number instead" > enter the code (within ~3 minutes).

docker compose exec backend npm run pool -- list               # health table
docker compose exec backend npm run pool -- status +447700900123
docker compose exec backend npm run pool -- remove +447700900123 # logs out + wipes
```

- Status `logged_out` means someone removed the linked device on the phone. Status `banned`
  means WhatsApp returned 403. Either way the number leaves rotation automatically, and its auth
  is wiped. Run `add` again to re-link a logged-out number. A banned number has to be replaced.
- Keep the phones charged and online now and then. WhatsApp unlinks companion devices if the
  primary phone stays offline for about 14 days.
- Start with strict limits (the defaults are 4/min, 60/h, 300/day per number, with a 4–7 s gap)
  and add numbers as usage grows. Don't raise the limits.
- For testing without Play: `docker compose exec backend npm run admin -- grant <deviceId> pro 7`.

## Google Play: service account + RTDN

1. **Products.** In Play Console > Monetize > Subscriptions, create `urgentring_basic_monthly`
   ($0.99/month) and `urgentring_pro_monthly` ($2.99/month), each with an auto-renewing base plan.
2. **Service account.** In Google Cloud Console (any project), enable the **Google Play Android
   Developer API**, create a service account, and create a JSON key for it. Then in Play Console
   > Users and permissions > Invite new users, add the service-account email with app access to
   Urgent Ring and the permissions **View financial data** and **Manage orders and subscriptions**.
   Changes can take up to 24–36 h to take effect.
3. Put the key in `PLAY_SERVICE_ACCOUNT_JSON` (one line), or mount it and set `PLAY_SERVICE_ACCOUNT_FILE`.
4. **App side.** Call `setObfuscatedAccountId(deviceId)` on `BillingFlowParams`, then send the
   `purchaseToken` to `POST /v1/billing/verify`. The server acknowledges the purchase.
5. **RTDN.** In Google Cloud > Pub/Sub, create a topic (for example `play-rtdn`) and grant
   `google-play-developer-notifications@system.gserviceaccount.com` the **Pub/Sub Publisher**
   role on it. Create a **push** subscription to `https://api.example.com/v1/billing/rtdn` with
   **Enable authentication** using a service account (for example `rtdn-push@…`), and set the
   audience to the same URL. Set `RTDN_AUDIENCE` to that URL and `RTDN_SERVICE_ACCOUNT_EMAIL` to
   that account. Finally, in Play Console > Monetize > Monetization setup > Real-time developer
   notifications, enter the topic name and press **Send test notification** (the server answers
   204).
6. During testing, set `PLAY_ALLOW_TEST_PURCHASES=true` for license testers. Set it back to
   `false` in production.

## Meta WhatsApp Business Cloud API (Pro)

1. **Business account.** Create a Meta Business portfolio at business.facebook.com and complete
   **Business verification** (legal name, address, documents, website that shows the business).
   Unverified businesses are held to low messaging limits.
2. **App.** At developers.facebook.com, create an app of type *Business* and add the
   **WhatsApp** product. This creates a WhatsApp Business Account (WABA).
3. **Phone number.** Add a number that is **not** registered on the WhatsApp or WhatsApp
   Business app, verify it by SMS or voice, and set its display name ("Urgent Ring"), which
   needs approval. Copy the **Phone number ID** into `WA_CLOUD_PHONE_NUMBER_ID`.
4. **Token.** In Business settings > System users, create a system user, assign the app and the
   WABA, and generate a permanent token with `whatsapp_business_messaging` and
   `whatsapp_business_management`. Put it in `WA_CLOUD_TOKEN`.
5. **Template.** In WhatsApp Manager > Message templates, create:
   - Name: `missed_call_location`, Category: **Utility**, Language: English (`en`)
   - Body:
     ```
     {{1}} missed your call and shared their location: {{2}}. Sent automatically by Urgent Ring. Reply STOP to stop these messages.
     ```
   - Sample values: `{{1}}` = `Alex`, `{{2}}` = `https://maps.google.com/?q=40.71278,-74.00597 (±12 m, 14:05 UTC)`
   - Optional quick-reply button: `STOP`
   - Text to use when the submission asks for a justification: *"Transactional alert sent only
     when the recipient has just phoned the sender and the call was missed. It tells them the
     sender's location so they can reach them. One message per missed call, with STOP opt-out."*
   - Then set `WA_CLOUD_TEMPLATE_NAME` and `WA_CLOUD_TEMPLATE_LANG`, and `WA_CLOUD_ENABLED=true`.
6. **Webhook** (for STOP replies). In App > WhatsApp > Configuration, set the callback URL to
   `https://api.example.com/v1/whatsapp/cloud/webhook` and the verify token to
   `WA_CLOUD_VERIFY_TOKEN`, then subscribe to the `messages` field. Copy App settings > Basic >
   **App secret** into `WA_CLOUD_APP_SECRET`. Requests are checked with `X-Hub-Signature-256`.
7. Set `WA_CLOUD_GRAPH_VERSION` to a version that is currently supported (see the Graph API changelog).

## Family v2 (verified numbers, in-app delivery)

Two Urgent Ring users can reach each other by phone number instead of pairing by QR code
(QR pairing still works and needs no server). Design: [FAMILY_V2.md](FAMILY_V2.md); client
contract: [API.md](API.md#family-v2-verified-numbers-in-app-delivery-add-requests-free).

- **Verification codes** go out from the owner's WhatsApp: first the Cloud API AUTHENTICATION
  template `WA_CLOUD_OTP_TEMPLATE_NAME` (default `urgentring_verify`, copy-code button, must be
  **approved by Meta** in every language listed in `WA_CLOUD_OTP_TEMPLATE_LANGS`), then a pool
  number (fixed text, capped at `OTP_POOL_PER_DAY`, default 100). Until the template is approved
  the pool sends every code, which carries the same ban risk as other pool messages. Numbers
  that replied STOP never get a code. `OTP_GLOBAL_PER_DAY` (default 2000) pauses verification
  when reached and logs an error.
- **Local testing without a sender:** `OTP_DEV_LOG=true` writes each code to the log
  (`"msg":"DEV OTP"`, field `devOtp`, never the number). The server refuses to start with it when
  `NODE_ENV=production`.
- **Keys:** set `FAMILY_PEPPER` (`openssl rand -base64 32`) and back it up with `ENCRYPTION_KEY`.
  Rotating `ENCRYPTION_KEY` without a pepper makes every number hash and sealed inbox topic
  unreadable, so every user has to verify again.
- **What the server stores:** a keyed HMAC of the verified number and a masked form (country
  code and last 3 digits), the X25519 public key, the sealed inbox topic, request metadata (30 d),
  relay metadata (who sent to whom and when, 7 d), lookup rate-limit rows (48 h). It never sees
  in-app locations: they are sealed on the phone. WhatsApp fallback (`POST /v1/send`) is not
  end-to-end encrypted, as before.

### Self-hosted ntfy (recommended for production)

On ntfy.sh anyone who learns an inbox topic can post to it, and all relays come from one IP, so
ntfy.sh's per-IP limits apply. Run ntfy next to the backend so that only the backend can publish:

```yaml
# docker-compose.yml (add next to the api service)
  ntfy:
    image: binwiederhier/ntfy:v2.11.0
    command: serve
    restart: unless-stopped
    volumes: ["./ntfy:/etc/ntfy", "./ntfy-cache:/var/cache/ntfy"]
```

```yaml
# ntfy/server.yml
base-url: "https://ntfy.example.com"
cache-file: "/var/cache/ntfy/cache.db"
cache-duration: "12h"
auth-file: "/var/cache/ntfy/auth.db"
auth-default-access: "read-only"
behind-proxy: true
```

```bash
docker compose exec ntfy ntfy user add backend            # choose a password
docker compose exec ntfy ntfy access backend 'fam_*' write-only
docker compose exec ntfy ntfy token add backend           # -> FAMILY_NTFY_TOKEN
```

Add a Caddy site `ntfy.example.com { reverse_proxy ntfy:80 }`, then set
`FAMILY_NTFY_SERVER=https://ntfy.example.com` and `FAMILY_NTFY_TOKEN=<token>`. With a token set,
the server checks at startup that it can publish and logs an error if not. Changing
`FAMILY_NTFY_SERVER` applies to new inboxes; existing users get the new server after
`POST /v1/family/inbox/rotate` or re-verification.

Production deployment (Oracle VM, own compose stack with api + ntfy behind an existing Caddy):
see [`deploy/DEPLOY.md`](deploy/DEPLOY.md).

## Operations

- Logs are JSON from pino. They never contain coordinates, phone numbers, tokens, codes,
  envelopes, public keys, inbox topics or message text. Requests are logged as method, route and
  status, without query strings or IPs.
- The shared-number health table is `npm run pool -- list`. Watch `failedTotal`,
  `disconnects`, and any number stuck in `connecting`.
- Every 15 minutes, maintenance prunes expired codes, idempotency rows, `send_log` rows past
  retention, and Pro sessions whose subscription lapsed more than 30 days ago. It also expires
  add-requests after 7 days and prunes the Family v2 tables (FAMILY_V2.md section 10), including
  identities of installs idle for `FAMILY_IDLE_DAYS` (365).
- `DELETE /v1/devices/me` keeps a Play subscription's abuse counters (send_log rows without
  device id or route, but with the keyed recipient HMAC, plus the sender-name lock) until
  `SEND_LOG_RETENTION_DAYS`, so wipe + restore cannot reset the limits. No phone number or
  location is kept. See DESIGN.md section 12.

### Switching the WhatsApp-Web features off

The shared-number pool (Basic) and "link my own WhatsApp" (Pro) use Baileys, the unofficial
WhatsApp Web library. Either can be switched off without an app update, for example for the
Play Store build:

1. Set `FEATURE_WA_POOL=false` and/or `FEATURE_WA_OWN_LINK=false` in `.env`.
2. Restart the server (`docker compose up -d`).

`GET /v1/me` (and the unauthenticated `GET /v1/features` the paywall uses) then reports
`features.waPool` / `features.waOwnLink` as `false`; the app hides them from the plan cards, hides the
shared-number route and the "Link my WhatsApp" entry and shows "Not available right now". The
server stops routing sends through the disabled route (a send with no other WhatsApp route
returns `no_route`) and `POST /v1/whatsapp/link` returns `403 feature_disabled`. Existing own-number
links are kept but unused, and users can still remove them. The official Cloud API route
(`WA_CLOUD_ENABLED`) and Telegram are not affected. To stop the server running the Baileys code at
all, also set `WA_POOL_ENABLED=false` / `WA_USER_LINK_ENABLED=false`.

## Risks

Be honest with yourself and with users about these.

1. **Baileys is unofficial.** It reverse-engineers WhatsApp Web, which WhatsApp's Terms of
   Service do not allow for automated or bulk messaging. WhatsApp can **ban the shared pool
   numbers** at any time. This is most likely when many recipients don't have the number saved,
   block it, or report it. **It can also ban a Pro user's own number** if they link it, and the
   user loses access to their personal WhatsApp account. Mitigations are built in (fixed
   message, strict per-number limits, pacing, existence check, STOP blocklist, per-device and
   per-recipient caps), but they reduce the risk, they don't remove it. Tell Pro users plainly,
   in the app, before they link: *"Linking uses an unofficial method; WhatsApp may restrict your
   account."* Keep the official Cloud API as the dependable Pro route, and expect to lose some
   pool numbers. Baileys updates can also break when WhatsApp changes its protocol, so watch
   releases and pin versions (it is pinned to `7.0.0-rc14`, which is a release candidate).
2. **Meta Cloud API opt-in rules.** WhatsApp Business policy says businesses may only message
   people who have **opted in** to receive messages from that business. The person who missed
   the call never opted in to Urgent Ring. A utility template sent right after they called is
   defensible, but Meta can reject the template, lower the quality rating, or restrict the
   number if recipients block or report it. Keep the STOP flow, keep the volume low, and be
   ready to rely only on Telegram and the app if the template is rejected.
3. **Google Play policy and the Data safety form.** The app's Data safety section and privacy
   policy **must** disclose that the following are sent to and processed on this server:
   precise **location**, the **phone number of the missed caller** (recipient), the user's
   chosen **sender name**, and, for Pro own-number linking, a **linked WhatsApp session** (the
   server holds credentials that can send messages from the user's WhatsApp account). They must
   also say which third parties receive it: WhatsApp/Meta and Telegram. Location is used for
   app functionality, sent encrypted in transit, not stored after sending, and users can delete
   everything (`DELETE /v1/devices/me`). Sending location without the user tapping anything also
   needs a clear in-app disclosure and consent screen, plus background-location justification if
   the app reads location in the background. The PRIVACY_POLICY.md in the repo needs updating
   before this ships.
4. **Recipient privacy.** Recipients get the user's location without asking for it. The fixed
   text explains why and offers STOP. The server stores recipients only as HMACs, but message
   content still passes through WhatsApp, Meta and Telegram.
5. **Abuse.** A paying user could try to use the shared numbers to message strangers. Fixed
   content, the limit of 10 distinct recipients a day, per-recipient caps, and the payment wall
   make this unattractive, but watch `send_log` for outliers and revoke devices if needed. Play
   Integrity checks on registration are a sensible next step.
6. **Single server.** SQLite with one process is enough for a small user base. Queued pool
   messages are in memory and are dropped on a restart (the client retries with its idempotency
   key). Each linked WhatsApp session costs 30–80 MB of RAM. `USER_WA_MAX_SESSIONS` caps them.
7. **Key loss.** If `ENCRYPTION_KEY` is lost, every pool number and Pro own-number link has to
   be paired again, and the STOP blocklist is effectively reset.
8. **Family v2 disclosures.** The Data safety form must add **Phone number** (the user's own,
   collected for verification and contact discovery) and the privacy policy must say: the
   server stores a keyed hash and masked form of the verified number, a public key, an inbox
   topic and request/relay metadata; a verified user can check whether a number they already
   know uses Urgent Ring; in-app locations are end-to-end encrypted, WhatsApp delivery is not;
   first contact trusts the key the server hands out (the app shows "security key changed"
   afterwards; QR pairing is the out-of-band alternative).
