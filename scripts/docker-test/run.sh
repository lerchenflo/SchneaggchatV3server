#!/usr/bin/env bash
#
# Runs the tests against throwaway Mongo and Redis containers. Never touches ./mongodb_data or the
# docker-compose stack, and removes everything it started when it ends.
#
#   scripts/docker-test/run.sh          unit tests, the end-to-end test, then the API test
#   scripts/docker-test/run.sh unit     only ./gradlew test (contextLoads needs the containers)
#   scripts/docker-test/run.sh e2e      only the end-to-end test
#   scripts/docker-test/run.sh api      only the API test (fills every field, calls every route)
#
# The e2e and API tests run the server in a container built from ./Dockerfile, so /app (images,
# voice messages) exists like in production. The build context holds only the sources, never
# mongodb_data or the push keys.
#
# On macOS it starts Docker Desktop when the daemon is not running, and leaves it running.
#
# COVERAGE=1 scripts/docker-test/run.sh [e2e|api|all]: runs the server with the JaCoCo agent and
# writes which code the e2e and API tests reached to build/docker-test-coverage/ (html/index.html,
# report.xml, uncovered.txt = every line and branch no test reached, per file). A failing test
# still gets its report; the script fails at the end then. The agent and CLI jars are downloaded
# once from Maven Central into that folder.

set -euo pipefail

MODE="${1:-all}"
case "$MODE" in all|unit|e2e|api) ;; *) echo "Usage: $0 [all|unit|e2e|api]" >&2; exit 2 ;; esac

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
HERE="$ROOT/scripts/docker-test"

MONGO_CONTAINER=schneaggchat-test-mongo
REDIS_CONTAINER=schneaggchat-test-redis
SERVER_CONTAINER=schneaggchat-test-server
SERVER_IMAGE=schneaggchat-test-server
TEST_NETWORK=schneaggchat-test-net
MONGO_PORT=27117
REDIS_PORT=6479
SERVER_PORT=18080
SERVER_LOG="$(mktemp -t schneaggchat-e2e.XXXXXX)"
COVERAGE="${COVERAGE:-0}"
JACOCO_VERSION=0.8.16
COV_DIR="$ROOT/build/docker-test-coverage"
COV_NAME=""
TEST_FAILED=false

export SERVER_PORT
export SPRING_DATA_MONGODB_URI="mongodb://127.0.0.1:$MONGO_PORT/db"
export SPRING_DATA_REDIS_HOST=127.0.0.1
export SPRING_DATA_REDIS_PORT="$REDIS_PORT"
export JWT_SECRET='local-test-secret-with-at-least-32-bytes-of-entropy!'
export DEFAULTACCOUNT_PASSWORD='TestPass123!'
export EMAIL=test@test.local
export EMAIL_PASSWORD=unused
export APNS_TEAM_ID=unused
export APNS_KEY_ID=unused
export APNS_BUNDLE_ID=unused
# Debug mode creates the "testaccount" user on startup
export APNS_DEBUG=true

LOG_FOLLOWER=""

cleanup() {
    [[ -n "$LOG_FOLLOWER" ]] && kill "$LOG_FOLLOWER" 2>/dev/null || true
    docker rm -f "$SERVER_CONTAINER" "$MONGO_CONTAINER" "$REDIS_CONTAINER" >/dev/null 2>&1 || true
    docker network rm "$TEST_NETWORK" >/dev/null 2>&1 || true
    rm -f "$SERVER_LOG"
}
trap cleanup EXIT

mongo_eval() {
    docker exec "$MONGO_CONTAINER" mongosh --quiet db --eval "$1"
}

# docker info can hang forever while Docker Desktop is shutting down, so it gets a hard limit
docker_ready() {
    docker info >/dev/null 2>&1 &
    local check=$!
    ( sleep 5; kill -9 "$check" 2>/dev/null ) &
    local limit=$!
    local result=0
    wait "$check" 2>/dev/null || result=1
    kill "$limit" 2>/dev/null || true
    wait "$limit" 2>/dev/null || true
    return "$result"
}

wait_for_docker() {
    docker_ready && return

    if [[ "$(uname)" == Darwin ]]; then
        echo "Starting Docker Desktop..."
        open -a Docker
    fi

    for _ in $(seq 1 60); do
        docker_ready && return
        sleep 2
    done

    echo "Docker does not answer. Restart Docker Desktop and try again." >&2
    exit 1
}

start_containers() {
    docker rm -f "$SERVER_CONTAINER" "$MONGO_CONTAINER" "$REDIS_CONTAINER" >/dev/null 2>&1 || true
    docker network rm "$TEST_NETWORK" >/dev/null 2>&1 || true
    docker network create "$TEST_NETWORK" >/dev/null
    docker run -d --name "$MONGO_CONTAINER" --network "$TEST_NETWORK" -p "127.0.0.1:$MONGO_PORT:27017" mongo:latest >/dev/null
    docker run -d --name "$REDIS_CONTAINER" --network "$TEST_NETWORK" -p "127.0.0.1:$REDIS_PORT:6379" redis:7-alpine >/dev/null

    for _ in $(seq 1 60); do
        mongo_eval 'db.runCommand({ping: 1})' >/dev/null 2>&1 && return
        sleep 1
    done

    echo "Mongo did not come up." >&2
    exit 1
}

run_unit_tests() {
    echo "== Unit tests"
    # cleanTest: Gradle would skip an unchanged test run, and the index check below needs the startup
    # that creates the annotated indexes
    "$ROOT/gradlew" -p "$ROOT" cleanTest test --console=plain 2>&1 | grep -E '^e:|FAILED|tests completed|BUILD'
    [[ "${PIPESTATUS[0]}" -eq 0 ]]

    echo "== Unique email index"
    local email_unique
    email_unique="$(mongo_eval 'print(db.users.getIndexes().some(i => i.name === "email" && i.unique === true))')"
    if [[ "$email_unique" != true ]]; then
        echo "FAIL users.email is not unique" >&2
        exit 1
    fi
    echo "PASS users.email is unique"
}

SERVER_IMAGE_BUILT=false

# Only the files the Dockerfile copies go into the build context (no mongodb_data, no push keys)
build_server_image() {
    [[ "$SERVER_IMAGE_BUILT" == true ]] && return
    echo "== Building the server image"
    tar -C "$ROOT" -cf - Dockerfile gradlew gradle build.gradle.kts settings.gradle.kts src \
        | docker build -q -t "$SERVER_IMAGE" - >/dev/null
    SERVER_IMAGE_BUILT=true
}

# A fresh server on an empty database, its log streamed into $SERVER_LOG. Extra arguments are
# passed to docker run (e.g. -e RATE_LIMIT_ENABLED=false).
start_server() {
    build_server_image
    [[ -n "$LOG_FOLLOWER" ]] && kill "$LOG_FOLLOWER" 2>/dev/null || true
    docker rm -f "$SERVER_CONTAINER" >/dev/null 2>&1 || true
    mongo_eval 'db.dropDatabase()' >/dev/null
    docker exec "$REDIS_CONTAINER" redis-cli FLUSHALL >/dev/null
    # Data the server must find at startup (e.g. documents a startup migration rewrites)
    if [[ -n "${BEFORE_START_JS:-}" ]]; then
        mongo_eval "$BEFORE_START_JS" >/dev/null
    fi
    : >"$SERVER_LOG"
    local coverage_args=()
    if [[ "$COVERAGE" == 1 ]]; then
        coverage_args=(-v "$COV_DIR:/jacoco"
            -e "JAVA_TOOL_OPTIONS=-javaagent:/jacoco/agent/jacocoagent.jar=destfile=/jacoco/$COV_NAME.exec,append=true,includes=com.lerchenflo.*")
    fi
    docker run -d --name "$SERVER_CONTAINER" --network "$TEST_NETWORK" -p "127.0.0.1:$SERVER_PORT:8080" \
        ${coverage_args[@]+"${coverage_args[@]}"} \
        -e SERVER_PORT=8080 \
        -e SPRING_DATA_MONGODB_URI="mongodb://$MONGO_CONTAINER:27017/db" \
        -e SPRING_DATA_REDIS_HOST="$REDIS_CONTAINER" -e SPRING_DATA_REDIS_PORT=6379 \
        -e JWT_SECRET -e DEFAULTACCOUNT_PASSWORD -e EMAIL -e EMAIL_PASSWORD \
        -e APNS_TEAM_ID -e APNS_KEY_ID -e APNS_BUNDLE_ID -e APNS_DEBUG \
        -e GITHUB_API_URL=http://127.0.0.1:9 \
        "$@" "$SERVER_IMAGE" >/dev/null
    docker logs -f "$SERVER_CONTAINER" >>"$SERVER_LOG" 2>&1 &
    LOG_FOLLOWER=$!
}

server_failed() {
    echo "Last server log lines:" >&2
    tail -n 20 "$SERVER_LOG" | cut -c1-200 >&2
    exit 1
}

# After a test: with COVERAGE=1 the server stops gently, so the agent writes its data, and a failed
# test only fails the script at the end (the report is written first)
finish_test() {
    local status="$1"
    if [[ "$COVERAGE" == 1 ]]; then
        docker stop -t 60 "$SERVER_CONTAINER" >/dev/null 2>&1 || true
        if [[ "$status" -ne 0 ]]; then
            echo "Last server log lines:" >&2
            tail -n 20 "$SERVER_LOG" | cut -c1-200 >&2
            TEST_FAILED=true
        fi
        return 0
    fi
    [[ "$status" -eq 0 ]] || server_failed
}

prepare_coverage() {
    mkdir -p "$COV_DIR/agent"
    rm -f "$COV_DIR"/*.exec
    local base=https://repo1.maven.org/maven2/org/jacoco
    [[ -f "$COV_DIR/agent/jacocoagent.jar" ]] ||
        curl -fsSL -o "$COV_DIR/agent/jacocoagent.jar" "$base/org.jacoco.agent/$JACOCO_VERSION/org.jacoco.agent-$JACOCO_VERSION-runtime.jar"
    [[ -f "$COV_DIR/agent/jacococli.jar" ]] ||
        curl -fsSL -o "$COV_DIR/agent/jacococli.jar" "$base/org.jacoco.cli/$JACOCO_VERSION/org.jacoco.cli-$JACOCO_VERSION-nodeps.jar"
}

# The report runs on the class files of the image that ran, read from its jar
coverage_report() {
    echo "== Coverage report"
    local classes="$COV_DIR/classes"
    rm -rf "$classes" "$COV_DIR/html"
    mkdir -p "$classes"
    docker rm -f schneaggchat-test-cov >/dev/null 2>&1 || true
    docker create --name schneaggchat-test-cov "$SERVER_IMAGE" >/dev/null
    docker cp -q schneaggchat-test-cov:/app/app.jar "$COV_DIR/app.jar"
    docker rm schneaggchat-test-cov >/dev/null
    (cd "$classes" && unzip -q -o "$COV_DIR/app.jar" 'BOOT-INF/classes/*')
    java -jar "$COV_DIR/agent/jacococli.jar" report "$COV_DIR"/*.exec --quiet \
        --classfiles "$classes/BOOT-INF/classes" --sourcefiles "$ROOT/src/main/kotlin" \
        --html "$COV_DIR/html" --xml "$COV_DIR/report.xml"
    python3 -I "$HERE/coverage_gaps.py" "$COV_DIR/report.xml" "$COV_DIR/uncovered.txt"
}

run_e2e_test() {
    echo "== End-to-end test"
    COV_NAME=e2e start_server
    local status=0
    python3 -I "$HERE/e2e.py" "$SERVER_LOG" "$MONGO_CONTAINER" "$SERVER_PORT" "$DEFAULTACCOUNT_PASSWORD" || status=$?
    finish_test "$status"
}

# Rate limiting is off here: the test sends hundreds of requests in seconds from one address.
# The media retention job runs every 2 seconds instead of daily, the test moves sendDate back.

# Tags stored before the seed had all translations: the startup must fill the missing names of "chess" and
# "beekeeping" (its own Vori name stays) and leave "aquariums" alone, renamed in German by an admin
# (checked in api_test.py). The stored group "gender" is still visible to everyone by default: the startup must
# limit it to friends and group members, and keep it public for "old-gender-kept", who has a gender tag and never chose
OLD_TAGS_JS='
const at = (s) => ({epochSeconds: NumberLong(s), nanosecondsOfSecond: NumberInt(0)});
const tagCreator = new ObjectId();
db.tags.insertMany([
    {_id: "chess", parentId: "games", nameEn: "Chess", nameDe: "Schach", nameIt: "Scacchi"},
    {_id: "aquariums", parentId: "animals", nameEn: "Aquariums", nameDe: "Aquarien", nameIt: "Acquariofilia"},
    {_id: "beekeeping", parentId: "animals", nameEn: "Beekeeping", nameDe: "Imkern", nameDeAt: "Bienla"},
    {_id: "gender", parentId: null, nameEn: "Gender", nameDe: "Geschlecht", nameIt: "Genere", nameDeAt: "Gschleacht",
        group: {kind: "GENDER", selection: "ONE", levels: false, userCreatable: false, defaultVisibility: "PUBLIC", forProfile: true, forEvents: false}},
    {_id: "female", parentId: "gender", nameEn: "Female", nameDe: "Weiblich", nameIt: "Femminile", nameDeAt: "Weiblich"},
].map((tag, i) => ({...tag, _class: "tag", version: NumberLong(i + 1), deleted: false, createdBy: tagCreator, createdAt: at(1000), updatedAt: at(1000)})));
db.counters.insertOne({_id: "tags", seq: NumberLong(5)});
db.users.insertMany([["old-gender-kept", "female", {}], ["old-gender-chosen", "female", {gender: "FRIENDS"}], ["old-gender-none", "chess", {}]].map(([username, tagId, tagVisibility]) => ({
    _class: "user", username, hashedPassword: "x", email: username + "@test.local", userDescription: "", userStatus: "", birthDate: "2000-01-01",
    createdAt: at(1000), updatedAt: at(1000), profilePicUpdatedAt: at(1000), lastSeen: at(1000), allowWakeGlobal: false, role: "USER",
    settings: {tagVisibility}, tags: [{tagId, favourite: false, linkedTagIds: []}],
})));
'

# Map entries stored before the version sync, the last one deleted: the startup must number them and change
# nothing else (checked in api_test.py). Runs after OLD_TAGS_JS, which defines "at"
OLD_MAP_JS='
db.map_entries.insertMany([
    {name: "Alter Ort 1", locationData: [{_class: "food_greek"}]},
    {name: "Alter Ort 2", locationData: [{_class: "viewpoint", viewpointLieDownFriendly: {_class: "bool", value: true}}]},
    {name: "Alter Ort 3", locationData: [{_class: "food_greek"}], deleted: true},
].map((entry, i) => ({_class: "mapentry", coordinates: {lat: 47.6, long: 9.8 + i / 100}, description: "", createdBy: tagCreator, createdAt: at(1000),
    updatedBy: tagCreator, updatedAt: at(1000), deleted: false, ...entry})));
'

# Accounts from before settings.seen: the startup must move the two old fields into it, keep the higher value where
# both exist, and leave accounts without them alone (checked in api_test.py). Runs after OLD_TAGS_JS, which defines "at"
OLD_SEEN_JS='
db.users.insertMany([
    ["both", {theme: "OLD", lastContributePopupShown: NumberLong(5000), lastDismissedAnnouncementId: NumberLong(7)}],
    ["one", {lastDismissedAnnouncementId: NumberLong(4)}],
    ["mixed", {lastContributePopupShown: NumberLong(5000), lastDismissedAnnouncementId: NumberLong(7),
        seen: {onboardingSeen: true, tourTags: ["chat"], lastContributePopupShown: NumberLong(9000), lastDismissedAnnouncementId: NumberLong(3)}}],
    ["moved", {seen: {onboardingSeen: true, lastContributePopupShown: NumberLong(9000), lastDismissedAnnouncementId: NumberLong(3)}}],
    ["none", {theme: "OLD"}],
].map(([name, settings]) => ({
    _class: "user", username: "old-seen-" + name, hashedPassword: "x", email: "old-seen-" + name + "@test.local", userDescription: "", userStatus: "", birthDate: "2000-01-01",
    createdAt: at(1000), updatedAt: at(1000), profilePicUpdatedAt: at(1000), lastSeen: at(1000), allowWakeGlobal: false, role: "USER", settings, tags: [],
})));
'

run_api_test() {
    echo "== API test"
    COV_NAME=api BEFORE_START_JS="$OLD_TAGS_JS$OLD_MAP_JS$OLD_SEEN_JS" start_server -e RATE_LIMIT_ENABLED=false -e MEDIA_RETENTION_CRON='*/2 * * * * *'
    local status=0
    python3 -I "$HERE/api_test.py" "$SERVER_LOG" "$MONGO_CONTAINER" "$SERVER_PORT" "$DEFAULTACCOUNT_PASSWORD" "$ROOT" "$SERVER_CONTAINER" || status=$?
    finish_test "$status"
}

wait_for_docker
start_containers
[[ "$COVERAGE" == 1 ]] && prepare_coverage

[[ "$MODE" == all || "$MODE" == unit ]] && run_unit_tests
[[ "$MODE" == all || "$MODE" == e2e ]] && run_e2e_test
[[ "$MODE" == all || "$MODE" == api ]] && run_api_test

[[ "$COVERAGE" == 1 && "$MODE" != unit ]] && coverage_report
if [[ "$TEST_FAILED" == true ]]; then
    echo "A test failed (see above)." >&2
    exit 1
fi
echo "All done."
