# CLAUDE.md

## Repository scope

- Change code only in this repository (the server). Never edit code in the client repository `SchneaggchatV3` (usually `~/Desktop/SchneaggchatV3`). This covers subagents too.
- Reading the client repository is allowed: research may search it, and `flow-stability` may trace a flow across both repositories.
- When a server change the user approved needs a client change: if a `SchneaggchatV3` session is live (`ListAgents`), send it with `SendMessage`; otherwise add it to the client repository's `plans/Todo.md`. That is the only client file agents may write to.
- A handover describes the functionality and the exact field names, not the client's structure; the client agent designs its side. Requests from the client work the same way: they name what the server must do and the fields the client sends or reads, and this side decides the server structure and replies with the contract it built. See "Client and server projects" in the global `~/.claude/CLAUDE.md`.

## Website i18n (`src/main/resources/static/i18n/`)

- When adding new `data-i18n` strings, only translate them into `strings-de.xml` and `strings-en.xml`. Skip `strings-de-at.xml` (Vorarlbergerisch) for new strings — the loader already falls back to the inline German text in the HTML when a key is missing from a locale file, so this is safe.
- Only touch `strings-de-at.xml` when a key is being deleted from `strings-de.xml`/`strings-en.xml` — remove its `de-at` entry too, so no orphaned keys are left behind.

## Time values

- Always use `kotlin.time.Instant` / `kotlin.time.Clock` (or plain `Long` epoch millis, e.g. in API responses). Never `java.time.*`, `java.util.Date`, BSON Date or time strings.
- Spring Data stores `kotlin.time.Instant` as an `{epochSeconds, nanosecondsOfSecond}` sub-document. Mongo indexes, range filters, sorts and aggregations on time fields therefore use `<field>.epochSeconds` (e.g. `timestamp.epochSeconds`), not the field itself. Do not register a global Instant↔Date converter — it would break reading all existing data.

## Local Docker test

- `scripts/docker-test/run.sh` runs `./gradlew test`, an end-to-end delivery test (`e2e.py`: sockets, pushes) and an API test (`api_test.py`: fills every field, calls every controller route, fails on 5XX, on unexpected `ERROR` log lines and on routes it never calls) against throwaway containers. `run.sh unit`, `run.sh e2e` and `run.sh api` run one part. Both end-to-end parts run the server in a container built from `./Dockerfile` (so `/app` media paths exist); the build context holds only the sources. It never touches `mongodb_data` or the compose stack.
- A new endpoint must be added to `api_test.py`, or the API test fails with "route never called". It must also answer 2XX there at least once: the wrong-value pass at the end replays the first 2XX call of every route with one value changed at a time (null, missing, wrong JSON type, too big, invalid id, bad query parameter, broken multipart part). A field without `?` and without a default, a required `@RequestParam` and a value of the wrong JSON shape must get 400; nothing may get a 5XX. Inbound socket frames get the same treatment.
- Every refusal of a route (each `require`, `ResponseStatusException` and `CHAT_*` code) belongs in a refusal matrix section of `api_test.py`, with its status and its reason. A new refusal gets its line there.
- `scripts/docker-test/migration_test.sh` tests the chat-based startup migration (`ChatBasedMigration`) on data the old server wrote: the server of `OLD_REF` (default: the last commit before the migration) fills a database through its API, raw edge cases and `VOLUME` generated messages (default 200 000, `VOLUME=0` for a fast run) are added, then the new server migrates it. It checks the result against an expectation computed by the old rules, a second start, kills during the migration (the result must equal a clean run), the new API on the migrated data, the refusal without the marker and a missing media directory. Run it after every change to the migration. `DUMP=<mongodump folder> [MEDIA=<folder with images_messages/ and audio_messages/>]` is the dry run on a copy of real data taken before the update (plan 3.2 "Production copy"): the same checks without the crash test, with mails and push tokens removed from the copy and a few real users given the test password for the API checks; the run time per step it prints is the maintenance window. The server log of every start ends up in `build/migration-test-server.log`.
- `contextLoads` only passes with Mongo running, so use this script instead of a plain `./gradlew test` when the Spring wiring changed.
- Firebase and APNs are not configured there, so `e2e.py` proves that a push was attempted, not that it arrived.
