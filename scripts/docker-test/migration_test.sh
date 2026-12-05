#!/usr/bin/env bash
#
# Migration test for the chat-based startup migration (docs/E2E_ROADMAP_SERVER_PLAN.md, section
# 3.2) on data the OLD server wrote. Throwaway containers only: never touches ./mongodb_data or the
# compose stack, and removes everything it started when it ends.
#
#   scripts/docker-test/migration_test.sh             hand-made data plus 200 000 generated messages
#   VOLUME=0 scripts/docker-test/migration_test.sh    only the hand-made data (fast)
#   OLD_REF=<commit> ...                              the server version that writes the old data
#   DUMP=<dir> [MEDIA=<dir>] ...                      dry run on a copy of real data instead of the seed:
#       DUMP = the output of `mongodump --db db --out <dir>` (plain or --gzip) taken BEFORE the update,
#       MEDIA = optional folder holding images_messages/ and audio_messages/ of the same server.
#       Nothing of them is changed: the test works on copies. Mails and push tokens are removed from
#       the copy; a few real users get the test password for the API checks. No crash test (step 4).
#   KEEP_SEED=<dir> ...                               keeps the seed as <dir>/dump and <dir>/media (to try DUMP= on it)
#
# 1. The old server (built from OLD_REF) starts on an empty database. migration_test.py seed fills
#    it through the old API, adds the edge cases old data has (raw) and the volume, and writes the
#    expected result, computed from the old documents by the old rules. Then a dump of the seed.
# 2. Reference: the new server migrates the seed once (run time per step in the output).
# 3. A second start after done changes nothing.
# 4. Crash test: the seed again, the server killed (docker kill, no shutdown) in the middle of the
#    migration several times, then it finishes. The result must equal the reference.
# 5. The migrated data against the expectation, and the new API on it.
# 6. Without the marker on migrated data, the start refuses.
# 7. A media directory that does not exist (audio_messages not mounted): the migration still finishes
#    and the data equals the reference.

set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
HERE="$ROOT/scripts/docker-test"
OLD_REF="${OLD_REF:-1095740^}"
VOLUME="${VOLUME:-200000}"
DUMP="${DUMP:-}"
MEDIA_COPY="${MEDIA:-}"

P=schneaggchat-mig
MONGO=$P-mongo
REDIS=$P-redis
SERVER=$P-server
NET=$P-net
OLD_IMAGE=$P-old
NEW_IMAGE=$P-new
PORT=18091
WORK="$(mktemp -d -t schneaggchat-mig.XXXXXX)"
LOG="$WORK/server.log"
FAILED=false

export JWT_SECRET='local-test-secret-with-at-least-32-bytes-of-entropy!'
export DEFAULTACCOUNT_PASSWORD='TestPass123!'
export EMAIL=test@test.local EMAIL_PASSWORD=unused APNS_TEAM_ID=unused APNS_KEY_ID=unused APNS_BUNDLE_ID=unused
# Debug mode creates the "testaccount" user on startup
export APNS_DEBUG=true

cleanup() {
    # The server log of every start survives the run
    mkdir -p "$ROOT/build" && cp "$LOG" "$ROOT/build/migration-test-server.log" 2>/dev/null || true
    docker rm -f "$SERVER" "$MONGO" "$REDIS" >/dev/null 2>&1 || true
    docker network rm "$NET" >/dev/null 2>&1 || true
    # Media files belong to the container's root user on Linux
    docker run --rm -v "$WORK:/w" alpine rm -rf /w/media /w/seed-media >/dev/null 2>&1 || true
    rm -rf "$WORK"
}
trap cleanup EXIT

mongo_eval() { docker exec "$MONGO" mongosh --quiet db --eval "$1"; }

fail() { echo "FAIL $1"; FAILED=true; }

if ! docker info >/dev/null 2>&1; then
    [[ "$(uname)" == Darwin ]] && open -a Docker
    for _ in $(seq 1 60); do docker info >/dev/null 2>&1 && break; sleep 2; done
fi

if [[ -z "$DUMP" ]]; then
    echo "== Building the old server ($OLD_REF) and the new one"
    git -C "$ROOT" archive --format=tar "$OLD_REF" Dockerfile gradlew gradle build.gradle.kts settings.gradle.kts src \
        | docker build -q -t "$OLD_IMAGE" - >/dev/null
else
    echo "== Building the new server"
fi
tar -C "$ROOT" -cf - Dockerfile gradlew gradle build.gradle.kts settings.gradle.kts src \
    | docker build -q -t "$NEW_IMAGE" - >/dev/null

docker rm -f "$SERVER" "$MONGO" "$REDIS" >/dev/null 2>&1 || true
docker network rm "$NET" >/dev/null 2>&1 || true
docker network create "$NET" >/dev/null
docker run -d --name "$MONGO" --network "$NET" mongo:latest >/dev/null
docker run -d --name "$REDIS" --network "$NET" redis:7-alpine >/dev/null
for _ in $(seq 1 60); do mongo_eval 'db.runCommand({ping: 1})' >/dev/null 2>&1 && break; sleep 1; done
mkdir -p "$WORK/media/images" "$WORK/media/images_messages" "$WORK/media/audio_messages"

# start_server IMAGE [DIR]: DIR (e.g. audio_messages) is not mounted, so it does not exist in the container
start_server() {
    local mounts=()
    for d in images images_messages audio_messages; do
        [[ "$d" == "${2:-}" ]] || mounts+=(-v "$WORK/media/$d:/app/$d")
    done
    docker rm -f "$SERVER" >/dev/null 2>&1 || true
    docker run -d --name "$SERVER" --network "$NET" -p "127.0.0.1:$PORT:8080" "${mounts[@]}" \
        -e SERVER_PORT=8080 -e SPRING_DATA_MONGODB_URI="mongodb://$MONGO:27017/db" \
        -e SPRING_DATA_REDIS_HOST="$REDIS" -e SPRING_DATA_REDIS_PORT=6379 -e RATE_LIMIT_ENABLED=false \
        -e JWT_SECRET -e DEFAULTACCOUNT_PASSWORD -e EMAIL -e EMAIL_PASSWORD \
        -e APNS_TEAM_ID -e APNS_KEY_ID -e APNS_BUNDLE_ID -e APNS_DEBUG \
        "$1" >/dev/null
}

# Ready = answers HTTP; fails when the container stopped first
wait_ready() {
    for _ in $(seq 1 600); do
        curl -fs "http://127.0.0.1:$PORT/public/donations" >/dev/null 2>&1 && return 0
        [[ "$(docker inspect -f '{{.State.Running}}' "$SERVER" 2>/dev/null)" == true ]] || return 1
        sleep 1
    done
    return 1
}

server_log() { docker logs "$SERVER" 2>&1 | sed 's/\x1b\[[0-9;]*m//g'; }

stop_server() {
    server_log >>"$LOG"
    docker rm -f "$SERVER" >/dev/null 2>&1 || true
}

# Empty (not a failure) for a start that does not migrate
migration_lines() { { server_log | grep -a "Chat migration" || true; } | sed -E 's/^.*(Chat migration)/\1/' | cut -c1-220; }

show_failure() {
    echo "Last server log lines:"
    server_log | tail -n 25 | cut -c1-240
}

restore_seed() {
    mongo_eval 'db.dropDatabase()' >/dev/null
    docker exec "$MONGO" mongorestore --quiet --nsInclude 'db.*' /seed
    docker run --rm -v "$WORK:/w" alpine sh -c 'rm -rf /w/media/images /w/media/images_messages /w/media/audio_messages && cp -a /w/seed-media/. /w/media/'
}

py() { python3 -I "$HERE/migration_test.py" "$@"; }

# ─── 1. Old data ───
if [[ -z "$DUMP" ]]; then
    echo "== Old server writes the data (volume $VOLUME)"
    start_server "$OLD_IMAGE"
    wait_ready || { show_failure; exit 1; }
    py seed "$PORT" "$MONGO" "$WORK/media" "$DEFAULTACCOUNT_PASSWORD" "$VOLUME" "$WORK/expected.json" || { show_failure; exit 1; }
    stop_server
else
    echo "== Copy of real data: $DUMP"
    # The database folder itself, or the --out folder with exactly one database in it
    src="$DUMP"
    if ! ls "$src"/*.bson "$src"/*.bson.gz >/dev/null 2>&1; then
        dbs=("$src"/*/)
        [[ ${#dbs[@]} -eq 1 && -d "${dbs[0]}" ]] || { echo "DUMP: no .bson files and not exactly one database folder in $DUMP"; exit 1; }
        src="${dbs[0]}"
    fi
    gz=(); ls "$src"/*.bson.gz >/dev/null 2>&1 && gz=(--gzip)
    docker exec "$MONGO" mkdir -p /copy/db
    docker cp "$src/." "$MONGO:/copy/db"
    docker exec "$MONGO" mongorestore --quiet ${gz[@]+"${gz[@]}"} --nsInclude 'db.*' /copy
    if [[ -n "$MEDIA_COPY" ]]; then
        for d in images_messages audio_messages; do
            if [[ -d "$MEDIA_COPY/$d" ]]; then cp -R "$MEDIA_COPY/$d/." "$WORK/media/$d/"; else echo "MEDIA: no $d folder, it stays empty"; fi
        done
    fi
    py prep "$MONGO" "$WORK/media" "$WORK/expected.json" || exit 1
fi
docker exec "$MONGO" mongodump --quiet --db db --out /seed
docker run --rm -v "$WORK:/w" alpine cp -a /w/media /w/seed-media
if [[ -n "${KEEP_SEED:-}" && -z "$DUMP" ]]; then
    mkdir -p "$KEEP_SEED/dump" "$KEEP_SEED/media"
    docker cp "$MONGO:/seed/db" "$KEEP_SEED/dump/"
    cp -R "$WORK/seed-media/images_messages" "$WORK/seed-media/audio_messages" "$KEEP_SEED/media/"
fi

# ─── 2. Reference run ───
echo "== Reference: the new server migrates the seed once"
restore_seed
start_server "$NEW_IMAGE"
started=$(date +%s)
wait_ready || { show_failure; exit 1; }
echo "ready after $(( $(date +%s) - started )) s"
migration_lines
py snap "$MONGO" "$WORK/media" "$WORK/ref.json"
stop_server

# ─── 3. Second start after done ───
echo "== Second start after done"
start_server "$NEW_IMAGE"
wait_ready || { show_failure; exit 1; }
if migration_lines | grep -q "start"; then fail "the second start ran the migration again"; else echo "ok   the second start does not run the migration"; fi
py snap "$MONGO" "$WORK/media" "$WORK/rerun.json"
py same "$WORK/ref.json" "$WORK/rerun.json" "second start" || FAILED=true
stop_server

# ─── 4. Crash test ───
if [[ -n "$DUMP" ]]; then
    # Checks on the reference result
    start_server "$NEW_IMAGE"
    wait_ready || { show_failure; exit 1; }
else
    echo "== Crash test: killed during the migration, then it finishes"
    restore_seed
    # Each start resumes after the last finished step; the kill comes at a random moment after it began
    for round in 1 2 3 4 5 6 7 8 9 10; do
        # Once done, a start does not migrate any more: nothing left to interrupt
        [[ "$(mongo_eval "print((db.migrations.findOne({_id: 'chat_based_v1'}) || {}).done === true)")" == true ]] && break
        start_server "$NEW_IMAGE"
        for _ in $(seq 1 3000); do
            server_log | grep -aq "Chat migration: start" && break
            [[ "$(docker inspect -f '{{.State.Running}}' "$SERVER")" == true ]] || break
            sleep 0.1
        done
        sleep "$(( RANDOM % 3 )).$(( RANDOM % 10 ))"
        docker kill "$SERVER" >/dev/null 2>&1 || true
        echo "kill $round: began '$(migration_lines | head -n 1 | cut -c1-60)', last line: '$(migration_lines | tail -n 1)'"
        server_log >>"$LOG"
        docker rm -f "$SERVER" >/dev/null 2>&1 || true
    done
    start_server "$NEW_IMAGE"
    wait_ready || { show_failure; exit 1; }
    migration_lines | tail -n 3
    py snap "$MONGO" "$WORK/media" "$WORK/crash.json"
    py same "$WORK/ref.json" "$WORK/crash.json" "killed runs vs one clean run" || FAILED=true
fi

# ─── 5. Checks and the new API ───
echo "== Migrated data against the expectation, then the new API on it"
py check "$PORT" "$MONGO" "$WORK/media" "$DEFAULTACCOUNT_PASSWORD" "$WORK/expected.json" || FAILED=true
if server_log | grep -a " ERROR " | grep -avE "init_apns|init_firebase|send_fcm|send_apns" | head -5 | grep -q .; then
    fail "ERROR lines in the server log:"
    server_log | grep -a " ERROR " | grep -avE "init_apns|init_firebase|send_fcm|send_apns" | head -5 | cut -c1-240
fi
stop_server

# ─── 6. Marker removed on migrated data ───
echo "== Without the marker on migrated data the start refuses"
mongo_eval "db.migrations.deleteOne({_id: 'chat_based_v1'})" >/dev/null
start_server "$NEW_IMAGE"
if wait_ready; then
    fail "the server started without the marker on migrated data"
elif server_log | grep -aq "holds documents but no marker exists"; then
    echo "ok   refused: $(server_log | grep -a 'holds documents but no marker' | head -1 | sed -E 's/^.*(Chat migration)/\1/' | cut -c1-160)"
else
    fail "the server stopped, but not with the marker check"; show_failure
fi
stop_server

# ─── 7. A media directory that does not exist ───
echo "== Without the audio_messages directory the migration still finishes"
restore_seed
start_server "$NEW_IMAGE" audio_messages
wait_ready || { fail "the server did not start without the audio_messages directory"; show_failure; }
migration_lines | grep -aE "media files|migration: done in" 
py snap "$MONGO" "$WORK/media" "$WORK/nodir.json"
# The audio files on the host were never seen by the server, so they keep their old names
py same "$WORK/ref.json" "$WORK/nodir.json" "no audio directory vs the reference" files.audio_messages || FAILED=true
stop_server

if [[ "$FAILED" == true ]]; then
    echo "RESULT FAIL (server log of every start: build/migration-test-server.log)"
    exit 1
fi
echo "RESULT PASS"
