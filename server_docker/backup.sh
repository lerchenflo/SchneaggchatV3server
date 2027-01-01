#!/usr/bin/env bash
#
# Backup of the database and the media volumes, for right before an update. Run it on the host:
#   bash backup.sh        (next to docker-compose.yml and .env, writes ./backups/<date>/)
#
# The app is stopped during the backup, so nothing is written meanwhile, and started again at the end
# (the same container, so no update), also after a failure. A failed backup leaves no folder behind.
# Credentials: MONGODB_ROOT_* from .env.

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

OUT="$PWD/backups/$(date +%Y-%m-%d_%H%M%S)"
mkdir -p backups
mkdir "$OUT"

DONE=false
finish() {
    local status=0
    docker compose start "$APP" || { echo "The app did not start: docker compose logs $APP" >&2; status=1; }
    if [[ "$DONE" == true ]]; then
        echo "BACKUP OK: $OUT"
    else
        rm -rf "$OUT"
        echo "BACKUP FAILED. Do not update." >&2
        status=1
    fi
    exit "$status"
}
trap finish EXIT
docker compose stop "$APP"

echo "Database..."
docker compose exec -T -e U="$DB_USER" -e P="$DB_PASS" "$DB" sh -c \
    'mongodump --quiet -u "$U" -p "$P" --authenticationDatabase admin --db db --archive --gzip' > "$OUT/db.archive.gz"
gzip -t "$OUT/db.archive.gz"

echo "Media..."
# A server from before files in chats has no files_messages yet, the first update to them must not fail here
docker run --rm --volumes-from "$APP_ID:ro" redis:7-alpine sh -c \
    'cd /app && { [ ! -d files_messages ] || files=files_messages; } && exec tar czf - images images_messages audio_messages $files' > "$OUT/media.tar.gz"
tar tzf "$OUT/media.tar.gz" > /dev/null

ls -lh "$OUT"
DONE=true
