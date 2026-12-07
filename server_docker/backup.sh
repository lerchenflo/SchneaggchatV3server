#!/usr/bin/env bash
#
# Backup of the database and the media volumes, for right before an update. Run it on the host:
#   bash backup.sh        (next to docker-compose.yml and .env, writes ./backup_<date>/)
#
# Stops the app first, so nothing is written meanwhile. It stays stopped after a good backup (update
# next) and is started again if the backup fails. Credentials: MONGODB_ROOT_* from .env.

set -euo pipefail
umask 077
cd "$(dirname "$0")"
DB=schneaggchat_db
APP=schneaggchatv3server

# Read, not sourced: a password may hold characters the shell would expand
env_value() { { grep -E "^$1=" .env || true; } | tail -n 1 | cut -d= -f2- | tr -d '\r' | sed -E "s/^\"(.*)\"\$/\1/; s/^'(.*)'\$/\1/"; }
DB_USER="$(env_value MONGODB_ROOT_USERNAME)"
DB_PASS="$(env_value MONGODB_ROOT_PASSWORD)"
[[ -n "$DB_USER" && -n "$DB_PASS" ]] || { echo "MONGODB_ROOT_USERNAME / MONGODB_ROOT_PASSWORD missing in .env" >&2; exit 1; }

APP_ID="$(docker compose ps -aq "$APP")"
[[ -n "$APP_ID" ]] || { echo "No container for $APP (its volumes are needed)" >&2; exit 1; }

OUT="$PWD/backup_$(date +%Y-%m-%d_%H%M%S)"
mkdir "$OUT"
trap 'echo "BACKUP FAILED, starting the app again. Do not update." >&2; docker compose start "$APP"' ERR
docker compose stop "$APP"

echo "Database..."
docker compose exec -T -e U="$DB_USER" -e P="$DB_PASS" "$DB" sh -c \
    'mongodump --quiet -u "$U" -p "$P" --authenticationDatabase admin --db db --archive --gzip' > "$OUT/db.archive.gz"
gzip -t "$OUT/db.archive.gz"

echo "Media..."
docker run --rm --volumes-from "$APP_ID:ro" redis:7-alpine \
    tar czf - -C /app images images_messages audio_messages > "$OUT/media.tar.gz"
tar tzf "$OUT/media.tar.gz" > /dev/null

ls -lh "$OUT"
echo "BACKUP OK: $OUT"
echo "The app is stopped. Update now, or start it again: docker compose start $APP"
