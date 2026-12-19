# Todo

Collected follow-ups and checks for the server, so no thought gets lost. Each item names where it came from. Delete an item once it is done or rejected.

---

## Next up (one task at a time)

Source: user 2026-12-06: never two tasks at once. Order: user 2026-12-07.

Nothing picked yet besides the release below.

---

## Release 3.1.2

Source: user 2026-12-19: every release gets its own list and goes out only when its features are completely implemented, server and app. App side: "Release 3.1.2" in the app's `todo/Todo.md`. Only the user merges `beta` into `main`.

Release date: open. The app shows the recap button only until 31 December, and the recap data for events, common hobbies and new users is only on `beta`: released later, nobody sees these pages this year.

**Open on the server**

Feedback board entries in `src/main/resources/seed/feedback_features.json` (from the client changelog 3.1.2; texts in German; a changed text also reaches the existing entries at the next start):

- [ ] Seed new "map-style-night-city": new map style "Nachtstadt" (Night city): dark map with grey roads, plain white place symbols (blue for sport, nature and going out) and events as a big letter (the creator's first letter; blue own, green joined, orange others); Einstellungen → Schneaggmap → Kartenstil *(client changelog 3.1.2, 2026-12-10)*
- [ ] Seed new "game-honeycomb": new game Honeycomb puzzle / Wabenrätsel in Games: hex areas, each area holds 1 up to its size, touching cells never share a number; endless random puzzles in 3 sizes, maybe / not-here notes, hints cost 30 s *(client changelog 3.1.2, 2026-12-09)*
- [ ] Seed new "answer-wall": open event invites show as cards above the bottom bar on every tab screen until answered (Beitreten / Ich komme, Vielleicht, Kein Interesse); a Vielleicht comes back 2 days before the start for the final answer; the user wants it as one of the big features. Seed update "events": answers now include Vielleicht (event detail page, participant list); the creator can set an optional sign-up deadline (Anmeldeschluss) in the create / edit popup, after it only people who are going still see the event and open Vielleicht answers get the free places in the order they answered. *(client changelog 3.1.2, 2026-12-12)*
- [ ] Seed update "offline-sending": answers to event invites (Beitreten / Ich komme, Vielleicht, Kein Interesse) also work without internet: the card leaves the answer wall at once and the answer goes out by itself later, like messages (also with the app closed); if the server refuses it later (e.g. sign-up closed, event full) a message says so and the answer is undone. Same for reactions, poll votes, editing and deleting own messages in a chat: they show at once and go out later (a refused edit or delete shows a message and the message is back as before; new poll options still need internet). Also friend requests: sending, accepting, declining and taking one back work offline (an answered request leaves the list at once, the new friend's chat comes once online; removing a friend still needs internet). Also game results: a game played offline is uploaded by itself later and counts for the day it arrives (not the shared-phone games Undercover, Tic-Tac-Toe, Four in a row). *(client changelog 3.1.2, 2026-12-16)*
- [ ] Seed update "image-messages": in the fullscreen picture you can now swipe left / right through all pictures of the chat (a picture not on the phone yet loads by itself); also in chat details → shared content → Images, older not-downloaded pictures now show with a download sign and load on tap. Description does not mention the viewer yet. *(client changelog 3.1.2, 2026-12-11)*

**At the release** (user)

- [ ] Checks with the new app on the test server: `sync-4` in the app's list, the map sync (`docs/map-version-sync-plan.md`, "Done criteria").
- [ ] `backup.sh` by hand, merge `beta` into `main`, update production before or together with the app. At the merge keep the sitemap of `beta` (start page `2026-12-12`).
- [ ] First start: the log shows "Map entry version migration: done" and the two dropped collections "Old push tokens".

**What breaks for apps up to 3.1.1** (accepted, forced update to 3.1.2)

- `POST /map/sync` gives 405: they keep their spots and the live changes, but no longer sync the map.
- `/messages/react` needs `add`, without it 400: reactions fail.
- User and chat changes answer with the changed row: they very likely show an error although the change worked. The new app can not read the old empty answers, so the server goes first.
- One `MAYBE` answer makes their whole events sync unreadable. Editing an event there removes its sign-up deadline.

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

- [ ] `TagSeedService.limitDefaultVisibility` (2026-12-08): gender and "Ich suche" are visible only to friends and group members by default; who already had tags there without an own choice stays visible to everyone (user, 2026-12-08). Runs once (marker `tag_default_visibility_v1` in `migrations`). **Live since the 3.1.1 server (on `main`), remove after 3.1.2** (user, 2026-12-19), with the gender entries and the `old-gender-` users in `run.sh` (`OLD_TAGS_JS`) and their checks in `api_test.py`.
- [ ] `MapEntryVersionMigration` (2026-12-18, `docs/map-version-sync-plan.md`): numbers the map spots stored before the version sync, so `GET /map/sync` hands them out. Runs once (marker `map_entry_version_v1` in `migrations`). Remove once it ran on production, with the old spots in `run.sh` (`OLD_MAP_JS`) and the "map migration" checks in `api_test.py`.
- [ ] `OldPushTokenCleanup` (2026-12-18, `docs/UNIFIED_NOTIFICATIONS_PLAN.md`, phase 7): drops the old collections `firebasetokens` and `apnstokens` at the first start, no marker. Remove once it ran on production.

---

## Recap: group extensions next year

Source: user 2026-11-26, while extending the recap. Group extensions (shared text, split, quotes, route planner) only just shipped, so the 2026 recap leaves them out. Add them for the 2027 recap: times the user was quoted (`Quote.saidByUserId`) and their best quote, who they quote most, money paid and their share in split expenses (`SplitExpense.paidBy`/`shares`) with the biggest expense, characters written in shared texts (`SharedText.writers`), route stops planned.

---

## Admin website (chefdev)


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
