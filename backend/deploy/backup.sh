#!/usr/bin/env bash
# Nightly backup of the Urgent Ring data. Copy to /opt/urgentring/backup.sh, chmod 700.
# Run as root (the data folders belong to the container users):
#   sudo crontab -e   ->   17 3 * * * /opt/urgentring/backup.sh >> /var/log/urgentring-backup.log 2>&1
#
# What it saves: a consistent online copy of the SQLite database (devices, entitlements, family
# identities, ENCRYPTED WhatsApp sessions) and ntfy's auth.db (users / ACL / tokens).
# What it does NOT save: /opt/urgentring/.env. Keep ENCRYPTION_KEY, FAMILY_PEPPER, ADMIN_TOKEN and
# the ntfy token in a password manager OFF this server; the database is useless without them,
# and storing both together would defeat the encryption at rest.
set -euo pipefail

STACK=/opt/urgentring
DEST=/opt/urgentring-backups
KEEP_DAYS=14
STAMP=$(date -u +%Y%m%dT%H%M%SZ)

mkdir -p "$DEST"
chmod 700 "$DEST"

# Online backup through better-sqlite3 inside the running container (safe while the server writes).
docker exec urgentring-api node --max-old-space-size=64 -e "
const D = require('better-sqlite3');
const db = new D('/data/urgentring.db', { readonly: true, fileMustExist: true });
db.backup('/data/urgentring-backup.db').then(() => { db.close(); process.exit(0); }, (e) => { console.error(e.message); process.exit(1); });
"

tar -czf "$DEST/urgentring-$STAMP.tgz" -C "$STACK" data/urgentring-backup.db ntfy-lib
docker exec urgentring-api rm -f /data/urgentring-backup.db
chmod 600 "$DEST/urgentring-$STAMP.tgz"

find "$DEST" -name 'urgentring-*.tgz' -mtime +"$KEEP_DAYS" -delete
echo "$(date -u +%FT%TZ) backup ok: $DEST/urgentring-$STAMP.tgz"
