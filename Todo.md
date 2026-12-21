# Todo

Collected follow-ups and checks for the server, so no thought gets lost. Each item names where it came from. Delete an item once it is done or rejected.

---

## Next up (one task at a time)

Source: user 2026-12-06: never two tasks at once. Order: user 2026-12-07.

- [ ] **Next server update** (user): `backup.sh` by hand, merge `beta` into `main`, update. It brings the new default visibility of gender and "Ich suche" (`limitDefaultVisibility` changes user data once) and the privacy policy that describes it, so both go live together.
  - User and chat changes now answer with the changed row (client session 2026-12-17, `sync-4` there). App 3.1.1 very likely shows an error on them although the change worked, and the new app can not read the old empty answers: deploy the server first, together with the forced update to 3.1.2.

---

## New game JASS_COUNTER

Source: client session 2026-12-21, approved by the user (Jass counter, plan `SchneaggchatV3/docs/jass-counter-plan.md`). Release order (user): deploy this before the app version with the Jass counter ships.

- [x] New game id `"JASS_COUNTER"` for the highscore upload, same behaviour as `FOUR_IN_A_ROW`: every member of the winning team (only platform users) submits score `1`, `timeMillis` always `0`, difficulty always `MEDIUM`; the board shows the sum of wins; does not count for the global ranking. One upload carries at most one win per player (a game has one winner team). Older clients never send it. Please check nothing else lists game ids to older clients (they would not know `JASS_COUNTER`), then reply with the contract you built.

---

## New game SCHNEAGGGUESS (geo guesser)

Source: client session 2026-12-21, approved by the user. Full client plan with every decision: `SchneaggchatV3/docs/geoguesser-plan.md` (read it, decisions are settled there). Release order (user): the server ships before app 3.1.3, which brings the game. Field names below are a proposal; design the server side yourself.

- [x] **Plan first, interview the user** (user, 2026-12-21; done 2026-12-21: `docs/schneaggguess-plan.md` approved, contract sent to the client session): before any code, plan the server side with the `planning` skill and interview the user (AskUserQuestion) on every open server point until the feature is completely planned (e.g. photo picking and caching, Mapillary rate limits, region data script and storage, board key, daily storage, endpoint shapes, limits). Implementation is planned for 2026-12-22. Then reply to the client with the contract you built (live session via `SendMessage`, else `SchneaggchatV3/todo/games.md` item `game-12`).
- [ ] **What the game is:** single player, 5 rounds: the app shows a street photo, the player guesses on a map where it was taken; points `5000 · e^(−10 · d / D)` (d = guess distance, D = diagonal of the region's bounding box, 5000 within 25 m), max 25,000 per game, time (ms, only while the photo is visible) as tiebreaker. The app computes the score itself and gets the real positions with the photos (accepted by the user: cheatable). Reject scores above 25,000.
- [ ] **Mapillary:** photos come from the Mapillary API v4 (`graph.mapillary.com`, any photo, not only 360°). The access token lives **only on the server** (config/env, never sent to clients). Photo URLs (`thumb_1024_url` / `thumb_2048_url`) are signed `fbcdn.net` URLs that load without the token (checked 2026-12-21), refuse changed URLs, and expire after about 30 days (`oe` param): hand out fresh URLs on every game start, never store URLs long-term. Phones load the photos directly from `fbcdn.net` (user accepted, privacy note in the app). Credit: photographer name (CC-BY-SA).
- [ ] **Regions:** fixed regions, outlines generated once by a script from OpenStreetMap admin boundaries (ODbL), simplified, stored on the server. Levels: WORLD, CONTINENT, COUNTRY, STATE, DISTRICT, MUNICIPALITY. First set: World, Europe, Austria, Vorarlberg, its 4 districts (Bregenz, Dornbirn, Feldkirch, Bludenz), about 10 bigger municipalities (Dornbirn, Bregenz, Feldkirch, Lustenau, Hohenems, Bludenz, Hard, Rankweil, Götzis, Mäder). More regions get added later without an app release. Only list regions where Mapillary coverage was checked and photos can be found. Client needs per region: `id`, `parentId`, `level`, names (en / de / it), simplified outline (polygon or multipolygon), `diagonalMeters`.
- [ ] **Start game:** input region id or daily; output 5 photos, each `imageId`, `url`, `lat`, `long`, `photographer`, `mapillaryUrl`, `urlExpiresAt`. Photo picking: random point inside the outline, Mapillary search around it, retry until the photo's position (`computed_geometry`, else `geometry`) is inside the outline. Unchecked: how often `computed_geometry` is filled.
- [ ] **Daily challenge:** the same 5 Vorarlberg photos for everyone per day, day starts 00:00 Europe/Vienna. Starting the daily uses it up for that user on every device; a later start returns the same attempt to resume, including which rounds are already done and their guesses. Each daily guess is uploaded right after its round: `round`, `lat`, `long`, `points`, `timeMillis`. Daily total = sum of the rounds, unplayed rounds count 0 (also after midnight). Daily ranking: today's daily results of all players (client highlights friends).
- [ ] **Friends' pins (daily only):** fetch friends' guesses for a daily round, only accepted friends who already guessed that round, and only once the caller has guessed it too (caller id only from the token).
- [ ] **Leaderboards:** new game id `"SCHNEAGGGUESS"`. One board per region, all time only. A daily result also counts on the Vorarlberg board. Region overview for the selector map: per region the caller's best score (conquest colour: bronze ≥ 10,000, silver ≥ 17,500, gold ≥ 22,500, computed in the app) and the all-time #1 (`userId`, `score`). The shared leaderboard dialog and the global ranking see Schneaggguess as **one** board: each player's best game from any region or the daily, with the usual periods (DAILY / WEEKLY / YEARLY / ALL_TIME), so many region boards can't dominate the global ranking.
- [ ] **Compatibility:** older clients don't know `SCHNEAGGGUESS` and never send it; leaderboard and global ranking calls of older clients must keep working (new board field optional with a default). Check nothing lists game ids to older clients in a way that breaks them.

---

## New map style value NIGHT_CITY

Source: client session 2026-12-10, approved by the user ("tell the server about the new enum").

- [ ] Info, no code change expected: the client gets a sixth map style, sent in `mapStyle` (settings sync, `PUT` user settings) as the enum name `"NIGHT_CITY"`. Existing values stay `LIBERTY`, `BRIGHT`, `POSITRON`, `DARK`, `FIORD`; default stays `"LIBERTY"`. The server keeps treating `mapStyle` as an opaque string (`PersonalUserSettings.mapStyle`): store and return it unchanged, no validation against a list. Older clients that receive `"NIGHT_CITY"` fall back to Liberty locally and only upload `mapStyle` when their user picks a style, so they don't overwrite it. Check only: nothing on the server (website, admin, docs/domain-model.html) lists the allowed values; if something does, add `NIGHT_CITY`. Reply to the client with what you found.

---

## 3.1.0 is live: cleanup

Source: user 2026-12-08: 3.1.0 (chat-based, forced update) runs on production.

- [ ] Cleanup release, after some weeks in production (`docs/E2E_ROADMAP_SERVER_PLAN.md`): remove `ChatBasedMigration`, `ChatExtensionMigration` and `TagSeedService.retireDroppedGroups` together.

---

## Road to end-to-end encryption

Source: client session 2026-11-12, plan written on the user's request.

- [ ] **Plan: `docs/E2E_ROADMAP_SERVER_PLAN.md`** (client side: `SchneaggchatV3/plans/E2E_ROADMAP_PLAN.md`). Chat-based addressing (stage 2b) is live with 3.1.0 (2026-12). Next stage: E2E Phase 0 (key endpoints, share store, backup store), possible now that stage 2 is live; nothing approved to build yet, the user starts each stage.

---

## One-shot startup migrations: remove once done

Source: user 2026-11-16. One-shot migrations run in `MainController.onStartup` (no separate migration runner, see E2E plan F24). Each new one goes on this list.

- [ ] `TagSeedService.limitDefaultVisibility` (2026-12-08): gender and "Ich suche" are visible only to friends and group members by default; who already had tags there without an own choice stays visible to everyone (user, 2026-12-08). Runs once (marker `tag_default_visibility_v1` in `migrations`). Remove once it ran on production, with the gender entries and the `old-gender-` users in `run.sh` (`OLD_TAGS_JS`) and their checks in `api_test.py`.

---

## Recap: group extensions next year

Source: user 2026-11-26, while extending the recap. Group extensions (shared text, split, quotes, route planner) only just shipped, so the 2026 recap leaves them out. Add them for the 2027 recap: times the user was quoted (`Quote.saidByUserId`) and their best quote, who they quote most, money paid and their share in split expenses (`SplitExpense.paidBy`/`shares`) with the biggest expense, characters written in shared texts (`SharedText.writers`), route stops planned.

---

## Admin website (chefdev)


---

## Feedback seed (from the client changelog)

- [ ] Seed new "map-style-night-city": new map style "Nachtstadt" (Night city): dark map with grey roads, plain white place symbols (blue for sport, nature and going out) and events as a big letter (the creator's first letter; blue own, green joined, orange others); Einstellungen → Schneaggmap → Kartenstil *(client changelog 3.1.2, 2026-12-10)*
- [ ] Seed new "game-honeycomb": new game Honeycomb puzzle / Wabenrätsel in Games: hex areas, each area holds 1 up to its size, touching cells never share a number; endless random puzzles in 3 sizes, maybe / not-here notes, hints cost 30 s *(client changelog 3.1.2, 2026-12-09)*
- [ ] Seed update "image-messages": in the fullscreen picture you can now swipe left / right through all pictures of the chat (a picture not on the phone yet loads by itself); also in chat details → shared content → Images, older not-downloaded pictures now show with a download sign and load on tap. Description does not mention the viewer yet. *(client changelog 3.1.2, 2026-12-11)*
Source: client changelog 3.0.19, 2026-11-16. Seed texts stay German, as in the seed file.

- [ ] Release 3.1.1: the server has the new feedback tag `ABOUT_ME` (agreed with the client 2026-12-08) and the seed entry "about-me-tags" already uses it (user 2026-12-08). App 3.1.0 can not read an unknown tag, so its feedback list should fail to load once production runs this version: update production right when 3.1.1 is released. App 3.1.1 ignores unknown tags. Remove this line after the release.


---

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

- [ ] Friendship settings are never deleted (E2E plan F13): `FriendsService.deleteFriendship` and `UserService.deleteAccount` call `deleteFriendshipSettingById(friendship.id)`, but a setting has its own `_id` and keeps the friendship in `friendshipId`, so nothing goes. Cascade delete by `friendshipId` wherever a friendship row is deleted. *(user, 2026-12-03: after the chat-based work)*
- [ ] Account deletion (`UserService.deleteAccount`) does not touch events: the user's participation rows and the events they created stay. A normal group leave takes the participation back (`GroupService.performUserAction`, `REMOVE_USER`).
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

## Event reminders

Source: user request (2026-10-18), decided in the interview of 2026-11-05 and 2026-11-08 (client plan `SchneaggchatV3/plans/EVENT_NOTIFICATIONS_PLAN.md`).

Server part built 2026-11-08 (on `beta`): `Event.reminderMinutes` + `sentReminders`, `EventReminderScheduler` (every 60 s), push `event_reminder` / socket `eventreminder`, change alert push `event_update` / socket `eventupdatealert` (START, LOCATION, CANCELLED), system messages `EVENT_START_CHANGED` / `EVENT_LOCATION_CHANGED` / `EVENT_CANCELLED`, participant names (removed again on 2026-11-15 by "User names by id": the client resolves the user ids).

- [ ] Client: reminder picker, showing reminders and change alerts, the new system message texts, names in the participant list (client agent, see the plan).

---

## Account emails: one account per address

Source: user bug report (2026-10-21): two accounts with the same email, password reset then threw (`findByEmail` is a single-result query).

- [ ] Login by email (built 2026-12-08, `AuthService.login`): after the deploy the client shows the hint that the email is allowed too (its own to-do is in the client's `plans/Todo.md`).
- [ ] GitHub issue #92: changing the email keeps `emailVerifiedAt`, so a new, unproven address counts as verified (login alerts and resets go to it). Reset it on a real change; the released client already handles an unverified account (verification screen). Skipped for now (user, 2026-12-08). When building: the app's verification screen calls `/users/verificationemail` itself after a change, so a mail the server has just sent must not make that call answer 429. Decide when building which mails go out: verification to the new address, a notice to the old one (see the `TODO` in `UserService.changeUserProfile`).

---

## FCM: Firebase Installation ID

Source: firebase-admin update check (2026-10-30). firebase-admin 9.10.0 deprecated sending to an FCM token (`Message.Builder.setToken`, `MulticastMessage` tokens) in favor of the Firebase Installation ID (`setFid`). Tokens still work and the release notes give no removal date (still true in 9.12.0, checked 2026-11-16). The client part is tracked in the client `plans/Todo.md` (P3).

- [ ] Accept and store the FID (`/users/setnotificationtoken` in `user/UserController.kt:51`, `notifications/firebase/model/FirebaseToken.kt`, `ValidationUtils.validateNotificationToken` - an FID has a different format than a token) and send with `setFid` in `FirebaseService.constructMessage`. Keep `setToken` for the released clients until none of them is left. The token cleanup on FCM "unregistered" errors has to cover FIDs too. Done before the client starts sending FIDs.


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
