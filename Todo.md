# Todo

Collected follow-ups and checks for the server, so no thought gets lost. Each item names where it came from. Delete an item once it is done or rejected.

---

## Next up (one task at a time)

Source: user 2026-12-06: never two tasks at once. Order: user 2026-12-07.

1. [ ] **Server update script** (#268, see "GitHub issues").
2. [ ] **Email change** (#92, see "Account emails").
3. [ ] **3.1.0 release**: next is the debug server reset + client test (see "3.1.0 release").

---

## 3.1.0 release (chat-based, forced update)

Source: user 2026-12-06. Steps from `docs/E2E_ROADMAP_SERVER_PLAN.md` sections 3 and 4; tag branches, chat extensions and location notifications are built on `beta`.

- [x] Feedback seed: notification areas, tag mentions, radar by area (2ae86a4, 2026-12-06).
- [ ] Debug server: drop the database (the tag catalog changed shape, the seed only adds missing ids), deploy `beta`, the client tests against it (plan section 3, step 4).
- [x] Migration test at full volume (2026-12-06, on 6e79110): `scripts/docker-test/migration_test.sh` with `VOLUME` 200 000, 0 problems; the migration took 10 s on the dev machine for 200 049 messages (production hardware differs).
- [ ] Website privacy policy (`src/main/resources/static/privacypolicy.html`, last updated 26.08.2026): add the "Über mich" tags before 3.1.0 goes live. Missing under "Welche Daten wir verarbeiten": hobbies and other interests (level, note, favourite), languages, relationship (optional partner, shown to others only when both name each other), gender, "Ich suche" entries (linked tags, hidden from others after 30 days). Also say: all of it is optional, who sees it is set per tag group and which groups are public by default, legal basis, deleted with the account. Update the "Zuletzt aktualisiert" date. The start page card (`feature_tags_*`, de/en/Vori) is done. *(client session, user 2026-12-06)*
- [ ] Production: backup, `server_docker/migration_check.sh` read-only (RESULT OK); the client submits Android and iOS and holds both; merge `beta` into `main` and deploy (the migrations run before serving); release both stores and the desktop build at once; `migration_check.sh` again; smoke test with the new client build (plan section 4).
- [ ] GitHub #92 (an email change keeps `emailVerifiedAt`): planned before the release (see "Next up").
- [ ] After the release: remove `reclassifyPushFailureLogs` (see "One-shot startup migrations"); the cleanup release removes `ChatBasedMigration`, `ChatExtensionMigration` and `TagSeedService.retireDroppedGroups` together.

---

## Road to end-to-end encryption

Source: client session 2026-11-12, plan written on the user's request.

- [ ] **Plan: `docs/E2E_ROADMAP_SERVER_PLAN.md`** (client side: `SchneaggchatV3/plans/E2E_ROADMAP_PLAN.md`). Chat-based addressing (stage 2b) is built on `beta` and ships with 3.1.0 (see "3.1.0 release"). Next stage: E2E Phase 0 (key endpoints, share store, backup store), only after stage 2 is live; nothing approved to build yet, the user starts each stage.
- [ ] `docs/UNIFIED_NOTIFICATIONS_PLAN.md` names the client plan `DEVICE_AWARE_PUSH_PLAN.md`, which was deleted on 2026-11-12 (superseded by this server plan; text in the client's git history at `ca7d0ee7`). Drop or reword the reference.

---

## One-shot startup migrations: remove once done

Source: user 2026-11-16. One-shot migrations run in `MainController.onStartup` (no separate migration runner, see E2E plan F24). Each new one goes on this list.

- [ ] `MainController.reclassifyPushFailureLogs` (2026-11-26, recap work): moves old push-failure rows from `EXCEPTION_THROWN` to the new `PUSH_FAILED` log type, so they stop counting toward the recap's beta-tester ranking. Remove once it ran on production.
- [ ] `MainController.deleteOrphanedFriendshipSettings` (2026-12-06): deletes the friendship settings (nickname, sharing, wake permission) that removed friends and deleted accounts left behind. Last step of `onStartup`, after `ChatBasedMigration`. Remove once it ran on production, with its seed in `run.sh` (`OLD_SETTINGS_JS`) and its check in `api_test.py`.

---

## Recap: group extensions next year

Source: user 2026-11-26, while extending the recap. Group extensions (shared text, split, quotes, route planner) only just shipped, so the 2026 recap leaves them out. Add them for the 2027 recap: times the user was quoted (`Quote.saidByUserId`) and their best quote, who they quote most, money paid and their share in split expenses (`SplitExpense.paidBy`/`shares`) with the biggest expense, characters written in shared texts (`SharedText.writers`), route stops planned.

---

## Admin website (chefdev)

- [ ] Content-Security-Policy for the public website too (the admin page has one since 2026-12-03, `ChefdevPageController`). The static pages and templates have inline scripts (index, reset password, delete account, stats) and load Font Awesome from cdnjs and Google Fonts, so they need script hashes (or the scripts moved to `/js`) plus those origins. No XSS sink with user data was found, so this is a second line only. *(user, 2026-12-03, XSS check)*

- [ ] Show the database id of every entry on the admin website (`src/main/resources/chefdev/chefdev.html` + `chefdev.js`), so an entry can be looked up in the database: game scores and results, users and every other list there. Easy to copy (click to copy or selectable text). *(user, 2026-11-21)*

---

## Feedback seed (from the client changelog)

Source: client changelog 3.0.19, 2026-11-16. Seed texts stay German, as in the seed file.

- [ ] Seed update "groups": forking a group is missing (⋮ menu of the group details → "Gruppe forken": a new group with picked members of the old one, friends or not; the old group notices nothing; the fork shows where it comes from) *(client changelog 3.1.1, 2026-12-07)*


---

## GitHub issues

Source: open issues of `lerchenflo/SchneaggchatV3server`, read 2026-11-06. Close an issue on GitHub when its item here is done.

- [ ] #270 Pushes reach every device without a socket: phases 1-4 are built on `beta`, not on `main` yet. The rest is in `docs/UNIFIED_NOTIFICATIONS_PLAN.md`.
- [ ] #268 Server update script: check the Redis key `schneaggchat:deploy:requested` every 5 minutes and run the update. `POST /server/update` in `website/admin/AdminController.kt` sets the key, but nothing in `scripts/` or `server_docker/` reads it.
- [ ] Client repo #917: a new login syncs all messages and the server answers with rate limit errors. No cause found yet, re-check against the current server first (comment of 2026-10-17: wait for the server update).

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

- [ ] **Log in with the email address too** (user, 2026-12-07: many users forget their username). Today `POST /auth/login` only finds the username (`AuthService.login`, `findByUsername`); an email answers like a wrong password.
  - The request stays the same: the `username` field may hold the username or the email. Usernames can't contain `@`, so an input with `@` is an email (`findByEmail`, upper/lower case does not matter).
  - A wrong password and an unknown email answer exactly like today, so nobody can find out which addresses have an account.
  - The limit for failed logins (`loginThrottleKey`) must count per account, not per typed text: otherwise username and email give an attacker twice the attempts.
  - Decide when building: also for an email that is not verified (the password is needed either way)?
  - API test: login by email, other case, wrong password, unknown email, shared limit. README row of `/auth/login`.
  - Client: hint on the login field that the email is allowed too, only after the server part is live (sent to the client session 2026-12-07).
- [ ] GitHub issue #92: changing the email keeps `emailVerifiedAt`, so a new, unproven address counts as verified (login alerts and resets go to it). Reset it on a real change; the released client already handles an unverified account (verification screen). Second in "Next up" (user, 2026-12-07). Decide when building which mails go out: verification to the new address, a notice to the old one (see the `TODO` in `UserService.changeUserProfile`).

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
