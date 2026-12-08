#!/usr/bin/env bash
#
# Runs the update script when an admin pressed "Update anfordern" on the admin page (that sets a key in
# Redis). It lives next to docker-compose.yml. Cron starts it every 5 minutes (crontab -e):
#   */5 * * * * bash /path/to/update.sh
#
# Without a request it does nothing. How the server is updated is up to UPDATE_SCRIPT. That script must end
# on its own and ask nothing (no `logs -f`, no password prompt), and exit with an error if the update failed.
# Everything it prints goes to update.log, and so does whether the app answers afterwards.

set -euo pipefail
umask 077

# --- Settings ---
UPDATE_SCRIPT="${UPDATE_SCRIPT:-./speedupdate.sh}" # the script to run, relative to this folder or absolute
START_LIMIT="${START_LIMIT:-900}"                  # seconds the app may take to answer (startup migrations)
APP=schneaggchatv3server
REDIS=schneaggchat_redis
KEY=schneaggchat:deploy:requested                  # SERVER_UPDATE_KEY in AdminController.kt

PATH="$PATH:/usr/local/bin:/usr/bin:/bin" # cron starts with a short one
cd "$(dirname "$0")"
[[ -f "$UPDATE_SCRIPT" ]] || { echo "Update script not found: $UPDATE_SCRIPT" >&2; exit 1; }

# One run at a time. A request made during an update stays in Redis for the next run.
exec 9> .update.lock
flock -n 9 || exit 0

# Read and cleared in one step, so a failed update is not tried again every 5 minutes
REQUEST="$(docker compose exec -T "$REDIS" redis-cli GETDEL "$KEY" < /dev/null)"
[[ -n "$REQUEST" ]] || exit 0
[[ "$REQUEST" == 1 ]] || { echo "Unexpected answer from Redis: $REQUEST" >&2; exit 1; }

exec >> update.log 2>&1
log() { echo "[$(date '+%Y-%m-%d %H:%M:%S')] $*"; }
ready() { docker compose exec -T "$APP" wget -q -T 5 -O /dev/null http://127.0.0.1:8080/public/test < /dev/null > /dev/null 2>&1; }

log "Update requested, running $UPDATE_SCRIPT"
bash "$UPDATE_SCRIPT" < /dev/null 9>&- || { log "UPDATE FAILED: $UPDATE_SCRIPT ended with error $?"; exit 1; }

DEADLINE=$((SECONDS + START_LIMIT))
until ready; do
    if (( SECONDS >= DEADLINE )); then
        docker compose logs --no-color --tail 100 "$APP" || true
        log "UPDATE FAILED: the app does not answer after $START_LIMIT seconds, nothing was rolled back"
        exit 1
    fi
    sleep 5
done
log "UPDATE OK"
