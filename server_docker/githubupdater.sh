#!/usr/bin/env bash
#
# Builds and restarts the server when GitHub has a new commit of BRANCH. Run by hand, by cron or by update.sh (admin page).
# To build the same commit again, delete VERSION_FILE first.
#
# Never build with --no-cache and never run "docker builder prune": both delete the Gradle downloads (about 600 MB).

# --- Settings ---
BRANCH="main"                                      # production server: main, test server: beta
GITHUB_REPO="lerchenflo/SchneaggchatV3server"
PROJECT_DIR="/home/schneaggchat/schneaggchatv3"    # the folder with docker-compose.yml and Dockerfile
VERSION_FILE="$PROJECT_DIR/updater/last-commit.txt"
LOG_FILE="$PROJECT_DIR/updater/updatelogs.txt"
APP=schneaggchatv3server

set -uo pipefail
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin # cron starts with a short one
cd "$PROJECT_DIR" || exit 1
mkdir -p "$(dirname "$VERSION_FILE")" "$(dirname "$LOG_FILE")"

log_message() {
    echo "[$(date '+%Y-%m-%d %H:%M:%S')] $1" | tee -a "$LOG_FILE"
}

# One build at a time: a second run waits, and then mostly finds nothing new
exec 9> "$VERSION_FILE.lock"
flock 9

log_message "Checking latest commit for $GITHUB_REPO on branch $BRANCH..."
REMOTE_HASH="$(curl -fsS -H 'Accept: application/vnd.github.sha' "https://api.github.com/repos/$GITHUB_REPO/commits/$BRANCH")"
[[ "$REMOTE_HASH" =~ ^[0-9a-f]{40}$ ]] || { log_message "ERROR: Failed to fetch remote commit hash from GitHub"; exit 1; }

LOCAL_HASH="$(cat "$VERSION_FILE" 2>/dev/null || true)"
log_message "Remote commit: $REMOTE_HASH, last known commit: ${LOCAL_HASH:-none, first run}"

if [[ "$LOCAL_HASH" == "$REMOTE_HASH" ]]; then
    log_message "No updates available. Repository is up to date."
    exit 0
fi

# The Dockerfile gets the commit, so Docker builds the new code and still keeps the downloads
update() {
    docker compose build --build-arg GIT_COMMIT="$REMOTE_HASH" "$APP" && docker compose up -d
}

log_message "New version detected! Building..."
# pipefail: the result is that of the update, not that of tee
if update 2>&1 | tee -a "$LOG_FILE"; then
    # Only after a successful update, so a failed one is tried again
    echo "$REMOTE_HASH" > "$VERSION_FILE"
    log_message "Update completed successfully. Version file updated."
else
    log_message "ERROR: Update failed. Version file NOT updated - will retry next run"
    exit 1
fi
