# Todo

Collected follow-ups and checks for the server, so no thought gets lost. Each item names where it came from. Delete an item once it is done or rejected.

---

## Next up (one task at a time)

Source: user 2026-12-06: never two tasks at once. Order: user 2026-12-07.

In work: trained computer players, Jass (`docs/jass-bot-rules-plan.md`) and now Tarock (`docs/tarock-agent-plan.md`).

- [ ] **Right after Jass** (user, 2026-12-24): a trained agent for the Tarock computer player too, with its own short plan and arena. Today: one level (`TarockBrain`), which deals the hidden cards 12 to 24 times for every decision and plays the rounds out with `TarockTactics`. Reuse the net and the training of Jass, the tarocks are a fifth suit. New for it: six kinds of decisions (bid, king, talon, lay away, announce, play), the secret partner, an own score for each player instead of two sides, very different stakes (10 to over 1000 points a round). It replaces today's bot only when the arena shows it is clearly better. Goal (user, 2026-12-24): really good, professional players shall be astonished by it, so hard is as strong as possible and gets a long training. Beating today's bot says little about professionals: let them play test matches and collect the rounds where the bot did something they find wrong.

- [x] **Assigned to the other session** (user, 2026-12-24): full test run (`scripts/docker-test/run.sh`) on the newest `beta`. Not run yet since joining a running match (`docs/join-running-game-plan.md`) was pushed. Never run so far: the part `join_match` in `live_test.py`, and its Boom Grid part since the game has rounds and turns. The trained computer players come later as commits of their own. *(Done 2026-12-24: unit, e2e 29 of 29, live 549 of 549 and api all green on the newest `beta` including free movement, vents and messy pile. `join_match` and Boom Grid run; what failed at first was in the test scripts.)*

---

## New game JASS_COUNTER

Source: client session 2026-12-21, approved by the user (Jass counter, plan `SchneaggchatV3/docs/jass-counter-plan.md`). Release order (user): deploy this before the app version with the Jass counter ships.

- [x] New game id `"JASS_COUNTER"` for the highscore upload, same behaviour as `FOUR_IN_A_ROW`: every member of the winning team (only platform users) submits score `1`, `timeMillis` always `0`, difficulty always `MEDIUM`; the board shows the sum of wins; does not count for the global ranking. One upload carries at most one win per player (a game has one winner team). Older clients never send it. Please check nothing else lists game ids to older clients (they would not know `JASS_COUNTER`), then reply with the contract you built.

---

## Releases: one section per version

Source: user 2026-12-19 and 2026-12-20. Every version gets its own section, newest first, and goes out only when its features are completely implemented, server and app. Only the user merges `beta` into `main`.

Every section starts with **Breaking**: does the change break the newest released app? Older apps don't count, there is no backwards compatibility (user, 2026-12-20: nobody uses an app before 3.1.2).

- **NO**: the server can be updated alone, before the app.
- **YES**: don't update production before the new app is out or goes out with it. What breaks is listed with the first app version that works.

Every change that breaks a released app goes into the list in the same commit.

### Release 3.1.3 (in work)

**Breaking: NO** (checked 2026-12-22 against the code of app 3.1.2). The server can be updated without the app.

App side: "Release 3.1.3" in the app's `todo/Todo.md`.

| Change | Breaks app 3.1.2? | What 3.1.2 does |
|---|---|---|
| An event without an end date stays until 8 hours after its start | No | Shows it in the list and on the map. Its badge and answer wall still stop at the start |
| `POST /events/upsert`: 400 "The group's delete timer is already over" | No | Shows its general error, the edit window stays open. Rare |
| Leaving an event's chat after the start keeps the place | No | Counts the same way already |
| `POST /events/participation`: "going" on a full event with a group gets 400 "Event is full" | No | Joins such events instead of only answering |
| Old startup migrations removed | No | Nothing changes for the app |
| Old message fields `receiverId`, `groupMessage`, `legacySenderId` deleted from the database at the first start | No | Never got them, it uses `chatId` |
| `POST /users/settings` ignores `lastContributePopupShown` and `lastDismissedAnnouncementId` outside of `seen` | No | Sends both only inside `seen` |
| New game `SCHNEAGGGUESS` (own routes, optional `regionId` / `dailyDay` on the score routes) | No | Never calls it, its own game scores work as before. The global ranking counts the new game too, so points and places in it can move |
| New game `JASS_COUNTER` | No | Never calls it, not in the global ranking |
| `WhatsApp` comparison gone from the website, 300 instead of 200 requests per minute per IP | No | Nothing changes for the app |
| `chat-35` send documents | Not built, open | Find out in the plan what 3.1.2 does with an unknown message type |
| `chat-29` view-once messages | Not built, open | Decided so far: old apps show them as normal messages |

**Open on the server**

- [ ] `event-6` (app's `todo/events.md`; `docs/open-end-event-plan.md`): an event without an end date stays until 8 hours after its start. Built on the server. Open in the app: its own rule, the text for the new 400, no Join after a passed sign-up deadline for someone who left.
- [ ] `chat-35` (app's `todo/chat.md`; user, 2026-12-20): send documents. New message type for files, plan and interview first, contract with the app session before building.
- [ ] `chat-29` (app's `todo/chat.md`; user, 2026-12-20): view-once messages and media, the server deletes the content once seen. Interview first, contract with the app session before building.
- [ ] **Database names: short and movable** (user, 2026-12-21; later, plan and interview first). Two parts:
  - Every stored type gets a short name, never the full class name, so classes can move to other packages without breaking stored data. Already done for all 26 top-level `@Document` classes (each has `@TypeAlias`, checked 2026-12-21). Still to check: rows stored before an alias existed and nested sub-documents, whose `_class` may hold the full name (read-only `distinct("_class")` per collection on production, only the summary leaves it); give them aliases and rewrite the stored values once at the release.
  - Collections renamed to short names with a feature prefix (e.g. `games_scores`, `games_schneaggguess_photos`, `chat_messages`), so mongo-express groups them. Existing collections need a one-time `renameCollection` on production at the release (backup first, server stopped); the Schneaggguess collections only exist on beta and can get their name before.
  - Not breaking for the app (server-internal); deploy order and the rename go into "At the release".

**At the release** (user)

- [ ] Before the app beta, not only in January (user, 2026-12-22; the recap answers are unchanged, app 3.1.2 shows it as before). First on the debug server with the real `MAPILLARY_TOKEN`: collection `games_schneaggguess_photos` dropped, log line "Schneaggguess photo pools finished / incomplete / FAILED" checked (which regions stay below 50 photos). Then production.
- [ ] Set `MAPILLARY_TOKEN` in the `.env` of the production server, else Schneaggguess lists no region.
- [x] (user, 2026-12-24: done on both) Both servers: the app gets its own MongoDB user, the database page is off (`docs/compose-hardening-plan.md`). Steps in the README, "MongoDB user of the app"; the test server first.
- [x] (user, 2026-12-24: done on both) Both servers: MongoDB 8.2 (no security fixes since 2026-07-31) to 9.0 through 8.3. Steps in the README, "MongoDB version"; the test server first.
- [ ] **From 2027-01-07** (user, 2026-12-24): switch the MongoDB data format to 9.0 on both servers, `setFeatureCompatibilityVersion: "9.0"` (README, "MongoDB version", step 5). Only where 9.0 has run about two weeks without problems; moved later: count from that day. Backup first, afterwards there is no easy way back to 8.3.
- [ ] **From 2027-01-23** (JWT secret changed on both servers 2026-12-24): empty `JWT_SECRET_OLD` in the `.env` of both servers, then `docker compose up -d schneaggchatv3server`. Until then the old secret still keeps people logged in; refresh tokens signed with it have run out after 30 days.
- [ ] `backup.sh` by hand, merge `beta` into `main`, update production. Before that look at "Breaking" above.

### Release 3.1.2 (shipped 2026-12-20)

**Breaking: YES** for apps up to 3.1.1, done: nobody uses them any more (user, 2026-12-20).

---

## New game SCHNEAGGGUESS (geo guesser)

Source: client session 2026-12-21, approved by the user. Full client plan with every decision: `SchneaggchatV3/docs/geoguesser-plan.md` (read it, decisions are settled there). Release order (user): the server ships before app 3.1.3, which brings the game. Field names below are a proposal; design the server side yourself.

- [x] **Plan first, interview the user** (user, 2026-12-21; done 2026-12-21: `docs/schneaggguess-plan.md` approved, contract sent to the client session): before any code, plan the server side with the `planning` skill and interview the user (AskUserQuestion) on every open server point until the feature is completely planned (e.g. photo picking and caching, Mapillary rate limits, region data script and storage, board key, daily storage, endpoint shapes, limits). Implementation is planned for 2026-12-22. Then reply to the client with the contract you built (live session via `SendMessage`, else `SchneaggchatV3/todo/games.md` item `game-12`).
- [ ] **What the game is:** single player, 5 rounds: the app shows a street photo, the player guesses on a map where it was taken; points `5000 · e^(−10 · d / D)` (d = guess distance, D = diagonal of the region's bounding box, 5000 within 25 m), max 25,000 per game, time (ms, only while the photo is visible) as tiebreaker. The app computes the score itself and gets the real positions with the photos (accepted by the user: cheatable). Reject scores above 25,000.
- [ ] **Mapillary:** photos come from the Mapillary API v4 (`graph.mapillary.com`, any photo, not only 360°). The access token lives **only on the server** (config/env, never sent to clients). Photo URLs (`thumb_1024_url` / `thumb_2048_url`) are signed `fbcdn.net` URLs that load without the token (checked 2026-12-21), refuse changed URLs, and expire after about 30 days (`oe` param): hand out fresh URLs on every game start, never store URLs long-term. Phones load the photos directly from `fbcdn.net` (user accepted, privacy note in the app). Credit: photographer name (CC-BY-SA).
- [ ] **Regions:** fixed regions, outlines generated once by a script from OpenStreetMap admin boundaries (ODbL), simplified, stored on the server. Levels: WORLD, CONTINENT, COUNTRY, STATE, DISTRICT, MUNICIPALITY. First set: World, Europe, Austria, Vorarlberg, its 4 districts (Bregenz, Dornbirn, Feldkirch, Bludenz), about 10 bigger municipalities (Dornbirn, Bregenz, Feldkirch, Lustenau, Hohenems, Bludenz, Hard, Rankweil, Götzis, Mäder). More regions get added later without an app release. Only list regions where Mapillary coverage was checked and photos can be found. Client needs per region: `id`, `parentId`, `level`, names (en / de / it), simplified outline (polygon or multipolygon), `diagonalMeters`.
- [ ] **Start game:** input region id or daily; output 5 photos, each `imageId`, `url`, `lat`, `long`, `photographer`, `mapillaryUrl`, `urlExpiresAt`. Photo picking: random point inside the outline, Mapillary search around it, retry until the photo's position (`computed_geometry`, else `geometry`) is inside the outline. Unchecked: how often `computed_geometry` is filled.
- [ ] **Daily challenge:** the same 5 Vorarlberg photos for everyone per day, day starts 00:00 Europe/Vienna. Starting the daily uses it up for that user on every device; a later start returns the same attempt to resume, including which rounds are already done and their guesses. Each daily guess is uploaded right after its round: `round`, `lat`, `long`, `points`, `timeMillis`. Daily total = sum of the rounds, unplayed rounds count 0 (also after midnight). Daily ranking: today's daily results of all players (client highlights friends).
- [ ] **Pins (daily only):** fetch the guesses of a daily round of every player who already guessed it (friends first, at most 50; user 2026-12-22, before: only accepted friends), and only once the caller has guessed it too (caller id only from the token).
- [ ] **Leaderboards:** new game id `"SCHNEAGGGUESS"`. One board per region, all time only. A daily result also counts on the Vorarlberg board. Region overview for the selector map: per region the caller's best score (conquest colour: bronze ≥ 10,000, silver ≥ 17,500, gold ≥ 22,500, computed in the app) and the all-time #1 (`userId`, `score`). The shared leaderboard dialog and the global ranking see Schneaggguess as **one** board: each player's best game from any region or the daily, with the usual periods (DAILY / WEEKLY / YEARLY / ALL_TIME), so many region boards can't dominate the global ranking.
- [ ] **Compatibility:** older clients don't know `SCHNEAGGGUESS` and never send it; leaderboard and global ranking calls of older clients must keep working (new board field optional with a default). Check nothing lists game ids to older clients in a way that breaks them.

---

## Road to end-to-end encryption

Source: client session 2026-11-12, plan written on the user's request.

- [ ] **Plan: `docs/E2E_ROADMAP_SERVER_PLAN.md`** (client side: `SchneaggchatV3/plans/E2E_ROADMAP_PLAN.md`). Chat-based addressing (stage 2b) is live with 3.1.0 (2026-12). Next stage: E2E Phase 0 (key endpoints, share store, backup store), possible now that stage 2 is live; nothing approved to build yet, the user starts each stage.

---

## One-shot startup migrations: remove once done

Source: user 2026-11-16. One-shot migrations run in `MainController.onStartup` (no separate migration runner, see E2E plan F24). Each new one goes on this list.

- [ ] `OldMessageFieldsCleanup` (3.1.3, user 2026-12-20): removes `receiverId`, `groupMessage` and `legacySenderId` from the messages. Remove after 3.1.3 ran on production.

The older ones all ran on production and on the test server and were removed for 3.1.3 (user, 2026-12-20).

A backup from before 3.1.2 has the old data shape. To restore one, start server 3.1.2 (commit `6ef2c8f`) on it once, then the current server.

---

## Recap: rebuild

Source: user 2026-12-20.

- [ ] **Due January 2027**: rebuild the recap. With the end-to-end encryption the server can't read the messages any more, so everything taken from their text has to come from somewhere else or go: longest message, words and characters, top emoji, conversation openers, most reacted message. Interview and plan first, together with the app. The app shows the recap again from 15 December 2027.

---

## Recap: group extensions next year

Source: user 2026-11-26, while extending the recap. Group extensions (shared text, split, quotes, route planner) only just shipped, so the 2026 recap leaves them out. Add them for the 2027 recap: times the user was quoted (`Quote.saidByUserId`) and their best quote, who they quote most, money paid and their share in split expenses (`SplitExpense.paidBy`/`shares`) with the biggest expense, characters written in shared texts (`SharedText.writers`), route stops planned.

---

## Auth checks: one central place instead of a call per endpoint

Source: user 2026-12-24 (security review), for later. Today every handler calls `requireAuth()` / `requireAdmin()` itself; a forgotten admin call opens the route to every logged-in user.

- [ ] Admin: one rule for `/chefdev/api/**` in `SecurityConfig` that checks the role in the database (a removed admin right must still count at once), and an `@AdminOnly` annotation for admin routes elsewhere (announcements, feedback). Non-admins must still get 404, not 403. The live stream of connected users must keep working.
- [ ] User id: a `@CurrentUser userId: ObjectId` controller parameter, filled from the token, replaces `val requestingUserId = requireAuth()`. Same answers as today (401 without a valid token).

---

## Admin website (chefdev)


---

## Feedback seed (from the client changelog)
- [ ] Seed update "image-messages": pictures (and voice messages, seedKey "voice-messages") stay on the device for good, also after the server deletes them after 60 days and across app updates; on Wi-Fi the whole chat history and the media of the last 60 days load by themselves while the app is open, on mobile data only the last 7 days (older ones with a tap); saving a picture says "Picture saved" or why it failed; on iPhone with full photo access pictures go into the album "Schneaggchat". Outdated now: nothing wrong, but the description does not say pictures are kept *(client changelog 3.1.3, 2026-12-21)*
- [ ] Seed new: Schneaggguess, geo guesser in Spiele: guess where a street photo (Mapillary) was taken, 5 rounds, points by distance; the region is picked on a map that starts at Vorarlberg (zoom out for Austria, Europe, World, zoom in for districts and municipalities); a daily challenge with the same 5 Vorarlberg photos for everyone comes first each day; region outlines turn bronze / silver / gold with your best game *(client changelog 3.1.3, 2026-12-21)*
- [ ] Seed update "group-extensions": the description says the quotes collection is coming soon; it is built now: collect quotes with who said it, date and context, filter by person, show a random one *(client changelog 3.1.3, 2026-12-24)*

## GitHub issues

Source: open issues of `lerchenflo/SchneaggchatV3server`, read 2026-11-06. Close an issue on GitHub when its item here is done.

- [ ] #270 Pushes reach every device without a socket: phases 1-4 are live with 3.1.0. The rest is in `docs/UNIFIED_NOTIFICATIONS_PLAN.md`.
- [ ] #268 Server update script: `server_docker/update.sh` is built (2026-12-07), it runs the `speedupdate.sh` of the server. Left: copy it to the server and add the cron line (README, "Update from the admin page"), then close the issue.

---

## Push notifications: none may get lost

Source: Android push audit in the client repo (2026-10-21) and the Android notification review (2026-10-16). The user's top priority: no case where a notification is swallowed and the user is never told. Retrying transient FCM errors was rejected (user, 2026-10-21: not the cause in nearly any case; the SDK already retries HTTP 503 four times).

Older app versions are not supported on any release (user, 2026-11-05): Play forces the update on Android, a popup on iOS. Changes to what the client sends or receives still need the deploy order in `docs/UNIFIED_NOTIFICATIONS_PLAN.md`. Per-device delivery is built on `beta` (2026-11-06, phases 1-4 of that plan). Phases 5-8 are open.
- [ ] **Confirm-or-push for reactions, friend requests and events** (`Delivery.Alert.awaitAck`, phase 5 of the plan). They count as delivered once the socket write succeeds; new messages already wait for the client's ack (`PendingPushRegistry`). A socket that is closing (app going to the background, signal lost) loses them. The client has to ack these too.
- [ ] **`setMessagesRead` marks every unread message of the chat read** (`MessageService.setMessagesRead`). The client's timestamp is only used as `readAt`. So "Mark as read" / "Reply" on a notification also marks a message read that arrived after the notification was shown, and the user never sees it. Needs the client first: v3.0.17 sends its own clock's "now" (chat screen and notification action) and marks every local message read, so filtering on `sendDate <= timestamp` now would leave fresh messages unread on the server whenever the phone's clock is behind (they come back as unread on the next sync). Compatible way: a new optional parameter (e.g. the newest shown message id) that the server only filters on when it is present, sent by the notification actions of a new client.
- [ ] **APNs sends that fail are lost.** `ApnsService.onSendFailed` and rejections with 5XX or `TooManyRequests` only log, and Pushy leaves the re-send to the caller. The decision of 2026-10-21 against retries was about FCM, whose SDK retries itself. Apple allows a retry of 5XX after 15 minutes and of `TooManyRequests` after a delay (iOS push check, 2026-11-06).
- [ ] Client follow-up together with this refactor: the Android push path skips a push when its message is already stored (`AppFirebaseMessagingService.kt:137-142`), and a sync (e.g. the one behind "Mark as read") stores other chats' messages before their pushes arrive. To be replaced by "skip only what this device already notified" when the server side above is reworked (user, 2026-10-21). Tracked in the client `plans/Todo.md` (P1).

---

## Found during the socket push work

Source: check of the user and group socket pushes (2026-10-17).

- [ ] `/users/sharelocation` now pushes the actor's own row when `locationShared` flips (2026-10-21), but `/users/sync` still misses it on the actor's other devices that were offline: the own row only counts as changed through `User.updatedAt`, which a friendship setting does not bump.

---

## Map setting: pinned friends first

Source: user request (2026-11-05), GitHub issue #946.

The app's Schneaggmap settings have a new synced setting `sortMapUsersByPinned` (default `true`).

- [ ] Client follow-up after the deploy: make the field non-null in the client's `PersonalUserSettings` and `SyncedSettings`. It is nullable there so that a server without the field can't reset the local value on each sync.

---

## Feedback board: pinning and cleanup

Source: user request (2026-11-06), GitHub issue #947. The client items are in the app repo's `plans/Todo.md`.

- [ ] Pinned requests: a `pinned` field on `FeedbackEntry`, an admin endpoint guarded by `AdminGuard` like `/feedback/status`, and the field in the entry response. Old clients ignore it.

---

## Account emails: one account per address

Source: user bug report (2026-10-21): two accounts with the same email, password reset then threw (`findByEmail` is a single-result query).

- [ ] GitHub issue #92: changing the email keeps `emailVerifiedAt`, so a new, unproven address counts as verified (login alerts and resets go to it). Reset it on a real change; the released client already handles an unverified account (verification screen). Skipped for now (user, 2026-12-08). When building: the app's verification screen calls `/users/verificationemail` itself after a change, so a mail the server has just sent must not make that call answer 429. Decide when building which mails go out: verification to the new address, a notice to the old one (see the `TODO` in `UserService.changeUserProfile`).

---

## FCM: Firebase Installation ID

Source: firebase-admin update check (2026-10-30). firebase-admin 9.10.0 deprecated sending to an FCM token (`Message.Builder.setToken`, `MulticastMessage` tokens) in favor of the Firebase Installation ID (`setFid`). Tokens still work and the release notes give no removal date (still true in 9.12.0, checked 2026-11-16). Update (client session, 2026-12-11): from 3.1.2 on, the Android client sends its FID instead of the FCM token through the same `/users/setnotificationtoken` field, with no server change. The FCM HTTP v1 docs say the deprecated `token` field "also accepts a Firebase Installation ID (FID)" during the transition period (no end date given), and `validateFirebaseToken` already accepts it (non-blank, at most 500 characters).

- [ ] **Due July 2027** (user, 2026-12-11): switch to `setFid` in `FirebaseService.constructMessage` before the transition period ends. Android clients up to 3.1.1 still send a real FCM token, so tell a FID apart from a token (different format, `ValidationUtils.validateNotificationToken`; or a flag the client sends) and keep `setToken` for tokens until no such client is left. The token cleanup on FCM "unregistered" errors has to cover FIDs too.


## Feedback: push to voters when their wish is done

- [ ] **Push when a feature is implemented or a bug is fixed** (user, 2026-12-04, from the client session). When an admin sets a feature entry to `IMPLEMENTED` or a bug entry to `FIXED` (`FeedbackService.setStatus`), every user who voted thumbs up / "me too" (`FeedbackVote.UP`) on it, plus the entry's creator, gets a push right away. Text says it is done and comes with the next update, e.g. "Your wish „<title>“ is implemented – comes with the next update" / bugs "„<title>“ is fixed – comes with the next update". Rules: only when the status really changes to that value (setting the same status again, or the seed `FeedbackSeedService` creating implemented entries, sends nothing); never to the admin who set it; respect a per-user opt-out (new synced setting, name to agree with the client). The push needs a new `_class`; the client must handle it (decode, texts in en/de/it/Austrian on iOS too, tap opens the entry), so propose the contract (push `_class`, fields: entry id, title, entry type, new status; setting field name) and send it to the client before building. Older clients must not show an empty push. *(client session 2026-12-04)*

## Tags: one tag in several categories

- [ ] **Optional extra places for a tag** (user, 2026-12-07; after the tag list is final, needs the client too). A tag keeps one main place (`parentId`) and gets an optional list of extra places, e.g. `alsoBelow: ["ball-sports"]` on `table-football` (main place `games`). Other cases: horse riding (animals + sport), dancing (art + sport). Not two tags with the same name: users who picked different copies would not match.
  - The picker shows the tag in every place; it is one tag, picked once and counted once.
  - Level, visibility and the other group rules come from the main group only.
  - Filters, event tags and the event push match it from every place (an event for "Ballsport" also reaches table football).
  - Extra places only in NORMAL profile groups with the same `levels` rule as the main group, never in relationship, looking-for or gender; the depth limit (group → branch → tag) applies to each place.
  - Admin move, merge and delete must keep the list valid (a deleted or merged place is removed or replaced).
  - Parts: `Tag`, `TagResponse`, `TagCatalog` (subtree), `TagSeedService` + `seed/tags.json`, admin page, `scripts/tag_seed_editor.py` ("Also below" field), tests; then hand the contract to the client (picker, filters, local database). The field is optional, so clients without it keep showing the main place.
