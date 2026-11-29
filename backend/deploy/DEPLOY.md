# Deploying the Urgent Ring backend (Oracle VM, Docker Compose, existing Caddy)

Target: the Oracle Always Free VM `ubuntu@84.12.178.63` (x86_64, 1 GB RAM + 2 GB swap) that
already runs the hisaab-rakho stack (`hisaab-rakho-api` + `hisaab-rakho-caddy`, Caddy on ports
80/443). Urgent Ring gets its **own** compose project in `/opt/urgentring` (services `api` and
`ntfy`) and two extra site blocks in the existing Caddy:

| Public name | Goes to | Purpose |
| --- | --- | --- |
| `https://ur-api.z88.tech` | `urgentring-api:8080` | App API (`PUBLIC_BASE_URL`) |
| `https://ur-ntfy.z88.tech` | `urgentring-ntfy:8080` | Family v2 inboxes, read-only for the public (`FAMILY_NTFY_SERVER`) |

Nothing of ours is published on a public port. Both containers bind host ports on `127.0.0.1`
only (`18080` api, `18081` ntfy) for curl checks; the admin API (`8081`) listens on loopback
*inside* the api container and is never published or proxied.

Files in this folder:

| File | Goes to (server) |
| --- | --- |
| `Dockerfile` | used from `/opt/urgentring/app/deploy/Dockerfile` by compose |
| `docker-compose.yml` | `/opt/urgentring/docker-compose.yml` |
| `ntfy-server.yml` | `/opt/urgentring/ntfy/server.yml` |
| `.env.production.example` | `/opt/urgentring/.env` (filled in, `chmod 600`) |
| `Caddyfile.snippet` | appended to the hisaab Caddyfile |
| `backup.sh` | `/opt/urgentring/backup.sh` |

Commands marked **PC** run in Git Bash on the Windows PC; **VM** runs over `ssh ubuntu@84.12.178.63`
(add `-i <your key>` to ssh/scp if you use one).

---

## 0. Before you start

1. DNS: create `A` records `ur-api.z88.tech` and `ur-ntfy.z88.tech` -> `84.12.178.63`.
   **Both must be DNS-only** (in Cloudflare: the grey cloud, "DNS only", not the orange
   "Proxied" one). Through a proxy, Caddy would see Cloudflare's addresses as the client, so all
   per-IP limits (`DEVICE_REGISTRATIONS_PER_IP_PER_HOUR`, `OTP_PER_IP_PER_HOUR`,
   `FAMILY_LOOKUP_PER_IP_PER_HOUR`, ntfy's per-visitor limits) would fall into a few shared
   buckets and lock testers out, and the proxy can buffer ntfy's streams.
   Check: `nslookup ur-api.z88.tech` and `nslookup ur-ntfy.z88.tech` must answer exactly
   `84.12.178.63` (a `104.x` / `172.64-71.x` / `188.114.x` answer means proxied). Caddy cannot get
   the certificates until both resolve.
   If you ever want the Cloudflare proxy: the hisaab Caddyfile then needs a global
   `servers { trusted_proxies static <Cloudflare ranges> ; client_ip_headers CF-Connecting-IP }`
   (only Cloudflare's published ranges, never `0.0.0.0/0`), and ntfy needs its forwarded-header
   setting changed to match (see the ntfy docs for the version in `docker-compose.yml`). Until
   then keep it DNS-only.
2. Ports 80/443 are already open (hisaab uses them). Nothing else needs opening.
3. Memory: **VM** `free -m` and `docker stats --no-stream`. Our stack is capped at 320 MB (api)
   + 64 MB (ntfy). If `available` is below ~400 MB with swap mostly used, stop here.

## 1. Package the backend (PC)

Package from git, not from the folder: only committed, tracked files go in, so `backend/.env`,
`.env.local`/`.env.bak` copies, `data/`, `data.*` folders, `node_modules` and `dist` can never be
shipped. Commit first (`git status backend` must be clean for what you want to deploy).

```bash
cd "/f/Dev Projects/DND-Bypass-UrgentRing"
git archive --format=tar.gz -o urgentring-backend.tgz HEAD:backend
tar -tzf urgentring-backend.tgz | grep -E '(^|/)\.env($|\.)' | grep -vE '\.example$' \
  && echo "STOP: env file in tarball" || echo "no env files"
tar -tzf urgentring-backend.tgz | grep -E '\.db($|-)|(^|/)data(\.|/)' \
  && echo "STOP: data in tarball" || echo "no data"
scp urgentring-backend.tgz ubuntu@84.12.178.63:/tmp/
```

## 2. Lay out /opt/urgentring (VM)

```bash
sudo mkdir -p /opt/urgentring/{app,data,ntfy,ntfy-cache,ntfy-lib}
sudo chown ubuntu:ubuntu /opt/urgentring /opt/urgentring/{app,ntfy}
tar -xzf /tmp/urgentring-backend.tgz -C /opt/urgentring/app
cd /opt/urgentring
cp app/deploy/docker-compose.yml docker-compose.yml
cp app/deploy/ntfy-server.yml ntfy/server.yml
cp app/deploy/backup.sh backup.sh && chmod 700 backup.sh
cp app/deploy/.env.production.example .env && chmod 600 .env
# Both containers run as uid 1000 (api: "node"; ntfy: user "1000:1000" in compose, since the
# image would otherwise run as root). They must own their writable folders.
sudo chown -R 1000:1000 data ntfy-cache ntfy-lib
```

### 2b. Create the shared network once (VM)

`urgentring_edge` is shared by our stack and the hisaab Caddy, so it belongs to **neither**
compose project: both mark it `external: true`. Create it by hand, once:

```bash
# The subnet must be free:
docker network inspect $(docker network ls -q) --format '{{.Name}} {{range .IPAM.Config}}{{.Subnet}}{{end}}'
docker network create --subnet 172.30.77.0/24 --ip-range 172.30.77.128/25 urgentring_edge
docker network inspect urgentring_edge --format '{{range .IPAM.Config}}{{.Subnet}} {{.IPRange}}{{end}}'
```

If `172.30.77.0/24` is taken, pick another and change the subnet, the two `ipv4_address` values
in `docker-compose.yml` and `visitor-request-limit-exempt-hosts` in `ntfy/server.yml` together.

Never `docker network rm urgentring_edge` or `docker network prune` while the hisaab Caddy is
attached: with `external: true` in the hisaab compose file, Caddy (and so the hisaab site) will
not start again without it. `docker compose down` in `/opt/urgentring` leaves the network alone;
prefer `docker compose stop` anyway.

## 3. Secrets (.env)

Pick **one** of the two data options first (step 5): a fresh start, or migrating the local
database. Migration needs the PC's `ENCRYPTION_KEY` and `FAMILY_PEPPER`.

**Fresh start** (VM) - generates the three secrets in place without printing them:

```bash
cd /opt/urgentring
sed -i "s|^ENCRYPTION_KEY=.*|ENCRYPTION_KEY=$(openssl rand -base64 32)|" .env
sed -i "s|^FAMILY_PEPPER=.*|FAMILY_PEPPER=$(openssl rand -base64 32)|" .env
sed -i "s|^ADMIN_TOKEN=.*|ADMIN_TOKEN=$(openssl rand -hex 32)|" .env
grep -cE '^(ENCRYPTION_KEY|FAMILY_PEPPER|ADMIN_TOKEN)=.+' .env   # must print 3
```

**Migrating the local database**: open `.env` with `nano .env` and paste `ENCRYPTION_KEY` and
`FAMILY_PEPPER` exactly as they are in `backend/.env` on the PC (copy them by hand; never send
them through chat or git). Generate a new `ADMIN_TOKEN` with the `sed` line above.

Then copy all three values (plus the ntfy token from step 6) into your password manager. They are
not in the backups (step 10), on purpose.

Everything else in `.env` already has the production values: `PUBLIC_BASE_URL=https://ur-api.z88.tech`,
`TRUST_PROXY=true`, `FREE_PROMO_TIER=basic`, `OTP_SENDERS=pool`, `OTP_DEV_LOG=false`,
`FEATURE_FAMILY_V2=true`, `FAMILY_NTFY_SERVER=https://ur-ntfy.z88.tech`,
`FAMILY_NTFY_PUBLISH_URL=http://urgentring-ntfy:8080`, `PLAY_ALLOW_TEST_PURCHASES=false`,
`TELEGRAM_MODE=off` (set a BotFather token and `polling` to turn Telegram on), and the tight
promo abuse limits (next section).

### Launch promo and the pool number

`FREE_PROMO_TIER=basic` gives every install Basic, so every new install can send from the one
shared WhatsApp pool number. Free installs are limited per device, so the per-device limits
decide how few installs could use up the pool's daily budget (and send unsolicited messages to
random numbers, the main WhatsApp ban risk). While the promo runs keep the shipped values:
`DEVICE_LIMIT_PER_DAY=20`, `DEVICE_MAX_RECIPIENTS_PER_DAY=5`, `RECIPIENT_LIMIT_PER_HOUR=2`,
`DEVICE_REGISTRATIONS_PER_IP_PER_HOUR=5`, `POOL_LIMIT_PER_DAY=150`, `OTP_POOL_PER_DAY=50`.
Watch `pool.js list` (sent per day) during the first week.

- **Never** set `FREE_PROMO_TIER=pro` with the pool: it would open own-number linking to
  every install.
- End the promo at any moment, no deploy needed: set `FREE_PROMO_TIER=none` (or a
  `FREE_PROMO_UNTIL=` date) in `.env`, then `docker compose up -d api`. Apps pick it up from
  `/v1/features` within a few hours.

## 4. Build the image (off the VM if you can)

`npm ci` + `tsc` (and maybe a g++ build of better-sqlite3) need 400-700 MB. Docker builds have
no memory cap, so on the 1 GB VM a build can push `hisaab-rakho-api` or Caddy into swap or the
OOM killer. Build elsewhere and copy the image over.

**Preferred: build on another machine** (a CI runner, or the PC only while nothing else runs on
it; Docker is not installed on the PC today, so that needs Docker Desktop first). Any x86_64
machine with Docker works:

```bash
cd "/f/Dev Projects/DND-Bypass-UrgentRing"
mkdir -p /tmp/urb && tar -xzf urgentring-backend.tgz -C /tmp/urb       # the step 1 tarball
docker build --platform linux/amd64 -f /tmp/urb/deploy/Dockerfile -t urgentring-api:latest /tmp/urb
docker save urgentring-api:latest | gzip | ssh ubuntu@84.12.178.63 'gunzip | docker load'
```

VM: `docker image ls urgentring-api`. Later steps use `--no-build` so compose never rebuilds on
the VM.

**Fallback: build on the VM** at a quiet time:

```bash
free -m                         # stop if "available" is under ~500 MB
cd /opt/urgentring
docker compose build api &      # a few minutes; uses swap
docker stats --no-stream        # repeat while it builds; hisaab-rakho-api must stay up
wait
docker ps --filter name=hisaab --format '{{.Names}} {{.Status}}'   # both "Up", not restarted
docker image ls urgentring-api
```

The build fails early with a clear message if the better-sqlite3 native addon does not load.

## 5. Data: fresh start or migrate

### 5a. Fresh start

Nothing to copy. The database is created on first start. Link the WhatsApp Business pool number
after step 8 (5c).

### 5b. Migrate the local database (keeps devices, family identities and the linked pool number)

The WhatsApp session is stored encrypted in `urgentring.db` with `ENCRYPTION_KEY`, so the same key
must be in the server's `.env` (step 3).

**Never run the same pool session in two places.** Once the server has it, the PC backend must
not start again with that database (two clients on one linked device get it logged out).

PC:

```bash
# 1. Stop the local backend with Ctrl+C (a clean stop checkpoints the WAL into urgentring.db).
cd "/f/Dev Projects/DND-Bypass-UrgentRing/backend"
ls -l data/                       # urgentring.db-wal must be 0 bytes or missing; if not, start and stop once more
scp data/urgentring.db ubuntu@84.12.178.63:/tmp/urgentring.db
# 2. So it can never start again by accident. Outside the repo, so no package or commit ever
#    picks it up ("/f/Dev Projects/urgentring-data.migrated-<date>"):
mv data ../../urgentring-data.migrated-$(date +%F)
```

VM:

```bash
sudo install -o 1000 -g 1000 -m 600 /tmp/urgentring.db /opt/urgentring/data/urgentring.db
rm /tmp/urgentring.db
```

Family identities created locally keep the inbox server they were created with (for example
`https://ntfy.sh`) and keep working there; the backend sends its ntfy token only to
`FAMILY_NTFY_SERVER`. They move to `ur-ntfy.z88.tech` after `POST /v1/family/inbox/rotate` or a
new verification. New identities use the new server.

### 5c. Link the pool number on the server (fresh start, or if the migrated session logged out)

First remove the old link: on the WhatsApp Business phone, Settings > Linked devices > tap the old
"Urgent Ring" device > Log out. Then, after step 8:

```bash
cd /opt/urgentring
docker compose exec api node dist/cli/pool.js add +<number in E.164, e.g. +923001234567>
```

It prints an 8-character pairing code. On the WhatsApp Business phone: Settings > Linked devices
> Link a device > "Link with phone number instead", enter the code. The CLI waits up to 3 minutes
and prints `Linked.` Check with `docker compose exec api node dist/cli/pool.js list`.

## 6. ntfy: users, access, token (VM)

```bash
cd /opt/urgentring
docker compose up -d --no-build ntfy
docker compose ps ntfy                                    # wait for "healthy"
# Backend publisher. Its password is random and never needed again (the backend uses a token).
docker compose exec ntfy sh -c 'NTFY_PASSWORD="$(head -c 24 /dev/urandom | base64)" ntfy user add urbackend'
docker compose exec ntfy ntfy access urbackend 'fam_*' write-only
# The app subscribes to its own inbox topic with no credentials.
docker compose exec ntfy ntfy access everyone 'fam_*' read-only
docker compose exec ntfy ntfy access                      # shows both entries, default deny-all
docker compose exec ntfy ntfy token add urbackend         # prints tk_...
```

Put the `tk_...` value into `.env` as `FAMILY_NTFY_TOKEN=` (`nano .env`) and into your password
manager. Access model, matching the app (`NtfyClient`/`FamilyListenerService` read
`/<topics>/json` anonymously; the app never publishes to its inbox; v1 QR pairings use
`https://ntfy.sh` from the app settings and are unaffected):

- default: deny-all
- `everyone`: read `fam_*` (inbox topics are 128-bit random, `fam_` + 22 chars)
- `urbackend`: write `fam_*` (relays, sys hints, the startup ping to `fam_ping_*`)

## 7. Caddy (VM)

### Option A (primary): Caddy joins the `urgentring_edge` network

```bash
# Find the Caddy container and its Caddyfile on the host
docker ps --format '{{.Names}}\t{{.Image}}' | grep -i caddy          # expect hisaab-rakho-caddy
docker inspect hisaab-rakho-caddy --format '{{range .Mounts}}{{.Source}} -> {{.Destination}}{{println}}{{end}}'
docker inspect hisaab-rakho-caddy --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}'
```

Say the host file mounted on `/etc/caddy/Caddyfile` is `HOST_CADDYFILE` (from the mounts output):

```bash
HOST_CADDYFILE=/path/from/the/mounts/output/Caddyfile
sudo cp "$HOST_CADDYFILE" "$HOST_CADDYFILE.bak-$(date +%F)"
# Append (tee -a keeps the same inode, so a single-file bind mount keeps working)
cat /opt/urgentring/app/deploy/Caddyfile.snippet | sudo tee -a "$HOST_CADDYFILE" > /dev/null

# The network was created by hand in step 2b.
docker network connect urgentring_edge hisaab-rakho-caddy

docker exec hisaab-rakho-caddy caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile
docker exec -w /etc/caddy hisaab-rakho-caddy caddy reload --config /etc/caddy/Caddyfile --adapter caddyfile
```

`docker network connect` does not survive a re-creation of the Caddy container (for example
`docker compose up -d` in the hisaab project after a change). Make it permanent in the hisaab
compose file (in the working_dir printed above):

```yaml
services:
  caddy:            # the hisaab Caddy service, whatever its key is
    networks:
      - default
      - urgentring_edge
networks:
  urgentring_edge:
    external: true
```

Then `docker compose up -d caddy` in that folder, and check the hisaab site still answers. With
`external: true` the hisaab stack needs `urgentring_edge` to exist; it was made by hand in step 2b
and no `docker compose` command in either project removes it (see the warning there).

If the hisaab Caddyfile sets a global `trusted_proxies`, check it does not trust the internet:
per-IP limits in the backend and ntfy rely on Caddy writing the real client IP into
`X-Forwarded-For` (and on the DNS records being DNS-only, step 0).

The snippet sets `stream_close_delay 5m` on the ntfy site, so a `caddy reload` (also one for the
hisaab site) closes old ntfy streams after 5 minutes instead of keeping the old config in memory
until every stream ends; the app reconnects on its own.

### Option B: host loopback ports

Our containers also listen on `127.0.0.1:18080` (api) and `127.0.0.1:18081` (ntfy). Inside the
Caddy *container*, `127.0.0.1` is the container itself, so this only works if Caddy runs with
`network_mode: host` (or on the host directly). Then replace the upstreams in the snippet with
`127.0.0.1:18080` and `127.0.0.1:18081`. Changing the hisaab Caddy to host networking affects the
hisaab site too, so prefer option A.

## 8. Start and verify (VM)

```bash
cd /opt/urgentring
docker compose up -d --no-build
docker compose ps                                  # api and ntfy "healthy" after ~1 min
docker ps --filter name=hisaab --format '{{.Names}} {{.Status}}'   # hisaab still "Up"
docker compose logs --tail=50 api                  # no "cannot publish to FAMILY_NTFY_SERVER" error

# Host loopback
curl -s http://127.0.0.1:18080/healthz             # {"ok":true}
curl -s http://127.0.0.1:18081/v1/health           # {"healthy":true}

# Through Caddy (first request may take a few seconds while the certificate is issued)
curl -s https://ur-api.z88.tech/healthz            # {"ok":true}
curl -s https://ur-api.z88.tech/v1/features        # ..."promo":{"tier":"basic","until":null}
curl -s -o /dev/null -w '%{http_code}\n' https://ur-api.z88.tech/admin/pool          # 404
curl -s -o /dev/null -w '%{http_code}\n' -X POST -d hi https://ur-ntfy.z88.tech/fam_test   # 405 (Caddy)
curl -s -o /dev/null -w '%{http_code}\n' -X POST -d hi http://127.0.0.1:18081/fam_test     # 401 or 403 (ntfy ACL)
curl -s -o /dev/null -w '%{http_code}\n' "https://ur-ntfy.z88.tech/fam_test/json?poll=1"  # 200 (anonymous read)
curl -s -o /dev/null -w '%{http_code}\n' "https://ur-ntfy.z88.tech/other/json?poll=1"     # 401 or 403

# Real client IPs reach Caddy (no proxy in front; the backend deliberately never logs IPs):
curl -sI https://ur-api.z88.tech/healthz | grep -iE '^(server|cf-ray):'   # "server: Caddy", no cf-ray
getent hosts ur-api.z88.tech ur-ntfy.z88.tech                             # both 84.12.178.63

# Containers are hardened (expect: 1000:1000 true [ALL] for ntfy; node true [ALL] for api)
docker inspect urgentring-ntfy urgentring-api --format '{{.Name}} {{.Config.User}} {{.HostConfig.ReadonlyRootfs}} {{.HostConfig.CapDrop}}'

# Admin API is loopback-only inside the container
docker compose exec api node dist/cli/pool.js list

# The server refuses to log OTP codes in production (exits with "Invalid configuration: OTP_DEV_LOG")
docker run --rm --env-file .env -e OTP_DEV_LOG=true urgentring-api:latest; echo "exit=$?"   # exit=1
```

Now do 5c if the pool number is not `open` in `pool.js list`. Then point the app's backend URL at
`https://ur-api.z88.tech` and register a test device: `GET /v1/me` must show `"tier":"basic"`,
`"tierSource":"promo"`.

## 9. Logs and health

```bash
cd /opt/urgentring
docker compose logs -f --tail=200 api              # JSON lines (pino); no numbers, coordinates or codes
docker compose logs --tail=100 ntfy
docker compose exec api node dist/cli/pool.js list # pool health: status, sent/failed, disconnects
docker stats --no-stream                           # memory against the 320m / 64m limits
```

Logs rotate at 10 MB x 3 (api) and 5 MB x 3 (ntfy).

## 10. Backups

```bash
sudo crontab -e
# add:
17 3 * * * /opt/urgentring/backup.sh >> /var/log/urgentring-backup.log 2>&1
```

`backup.sh` makes a consistent online copy of `urgentring.db` and `ntfy-lib/auth.db` into
`/opt/urgentring-backups/urgentring-<timestamp>.tgz` and keeps 14 days. Run it once by hand:
`sudo /opt/urgentring/backup.sh`. Copy backups off the server now and then (PC):

```bash
scp 'ubuntu@84.12.178.63:/opt/urgentring-backups/urgentring-*.tgz' "/f/Backups/urgentring/"
```

The secrets (`.env`: `ENCRYPTION_KEY`, `FAMILY_PEPPER`, `ADMIN_TOKEN`, `FAMILY_NTFY_TOKEN`) are
deliberately **not** in these backups. Keep them in a password manager. Losing `ENCRYPTION_KEY`
means relinking every WhatsApp session; losing `FAMILY_PEPPER` means every user verifies again.

Restore: `docker compose stop api`, extract the archive, then
`sudo install -o 1000 -g 1000 -m 600 data/urgentring-backup.db /opt/urgentring/data/urgentring.db`,
`sudo rm -f /opt/urgentring/data/urgentring.db-wal /opt/urgentring/data/urgentring.db-shm`,
`docker compose start api`.

## 11. Updating

PC: package again (step 1) and `scp` the tarball. VM, first keep the running image as `prev`
(before `docker load` replaces `latest`):

```bash
cd /opt/urgentring
sudo ./backup.sh
docker tag urgentring-api:latest urgentring-api:prev
rm -rf app.prev && mv app app.prev && mkdir app && tar -xzf /tmp/urgentring-backend.tgz -C app
diff app/deploy/docker-compose.yml docker-compose.yml        # copy over if it changed
diff app/deploy/ntfy-server.yml ntfy/server.yml
diff <(grep -oE '^[A-Z0-9_]+=' app/deploy/.env.production.example) <(grep -oE '^[A-Z0-9_]+=' .env)   # new variables?
```

Then build the new image off the VM and `docker load` it (step 4, preferred), or as a fallback
`docker compose build api` on the VM with the step 4 memory checks. Then:

```bash
docker compose up -d --no-build api
docker compose ps && curl -s https://ur-api.z88.tech/healthz
docker ps --filter name=hisaab --format '{{.Names}} {{.Status}}'
```

Database migrations run automatically at start and only add things.

## 12. Rollback

```bash
cd /opt/urgentring
docker tag urgentring-api:prev urgentring-api:latest
docker compose up -d --no-build api
rm -rf app && mv app.prev app
```

If the new version had changed data in a way the old one cannot read, restore last night's backup
(step 10). Ending the promo needs no deploy: set `FREE_PROMO_TIER=none` (or a
`FREE_PROMO_UNTIL` date) in `.env` and `docker compose up -d api`.

## 13. Notes for this VM

- Memory: api `mem_limit: 320m` with Node's heap capped at 192 MB (`NODE_OPTIONS`); ntfy 64 MB.
  Each Pro own-number link keeps a WhatsApp socket in memory; `USER_WA_MAX_SESSIONS=5` keeps that
  bounded.
- The local `backend/Dockerfile` and `backend/docker-compose.yml` are for development; production
  uses the files in this folder.
- Do not change `ADMIN_HOST`: the server refuses a non-loopback admin address in production.
- Do not set `OTP_DEV_LOG=true`: the server refuses to start with it in production.
