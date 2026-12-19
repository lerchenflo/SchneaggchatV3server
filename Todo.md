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

**Open on the server:** the item below; everything else is on `beta` (checked 2026-12-19).

- [ ] **"Already seen" follows the account: one `seen` block in the settings, feedback badge** (user, 2026-12-19, from the app session; interview done, plan approved). Goal: a new device does not show the tour, popups and announcements again that the user already saw on another one, and the feedback badge only counts what is really new. Field names below are the ones the app sends and reads; please message the app session the contract you built.
  - **New block `seen`** in the own user's settings, and the same block as an optional field `seen` of `POST /users/settings` (missing = leave unchanged). Never in another user's row. The app always sends its whole block; the server adds it to the stored one, **nothing ever goes back**:
    - `onboardingSeen: Boolean`, default false. Once true it stays true.
    - `tourTags: List<String>`, default empty. Opaque names, sent ones are added to the stored ones.
    - `privacySetupVersion: String?` and `changelogVersion: String?`, default null. App versions like `3.1.2`, the higher one wins (compared by number, `3.10.0` is higher than `3.9.1`), null changes nothing.
    - `feedbackTabs: Map<String, Long>`, default empty. Feedback tab name (opaque, today `REQUESTS`, `BUGS`, `IMPLEMENTED`, `GAMES`) to server time in epoch millis. Per tab the higher time wins, tabs missing in the request stay.
    - `lastContributePopupShown: Long`, default 0, the higher one wins. Moved, see migration.
    - `lastDismissedAnnouncementId: Long`, default 0, the higher one wins. Moved, see migration.
    - A time in the future (`feedbackTabs`, `lastContributePopupShown`) counts as the server's current time, else that account would never see a badge or the popup again.
  - **Migration** (user, 2026-12-19): `lastContributePopupShown` and `lastDismissedAnnouncementId` move from the settings into `seen` with their stored values, for every account, the old fields go away. A new account gets `lastContributePopupShown` = registration time as today, inside `seen`. `/announcements/latest` keeps using the moved number.
  - **Apps up to 3.1.1** still send the two old fields at the top level: please keep accepting them in the request (merged into `seen`) until these versions are gone, else a dismissed announcement comes back there. They don't need to get them back: checked in the 3.1.1 logic, a missing value neither opens the popup nor brings an announcement back, because `/announcements/latest` filters on the server.
  - Nothing else to fill in for existing accounts: the updated app on the old device reports tour, privacy setup, changelog and feedback times (user decision). No feedback time at registration, the app starts it itself.
  - Sensible limits for the number and length of tags, tab names and versions (10 tags today, more with each version).
  - **Who gets woken:** the app sends its block after a sync, and on every visit to the board with something new in it. An update that changes nothing should not wake other devices, else two devices could keep each other busy. And `seen` concerns only the own devices: a settings change today also reaches everyone with a friendship row (`UserService.updateSettings`), friends should get nothing for it.
  - **New field `doneAt: Long?`** (epoch millis) on every feedback entry the app gets (sync, details, answers to writes): the server time the entry became `IMPLEMENTED` or `FIXED`. Same status set again: unchanged. Any other status, or a changed type: null. A change of it must reach the app with the normal feedback sync. Null for everything that was done before this exists, and for seeded entries created as implemented (the app counts them by `createdAt`).
  - **`activityAt` moves less:** only on creation, on a comment by someone else than the creator, and when an entry becomes `IMPLEMENTED` or `FIXED`. No longer on requested, planned, open or confirmed (user: "the stuff in between is not a problem"). 3.1.1 only shows fewer "updated" marks then.
  - Who: only the account itself reads and writes its `seen` block; the status change stays admin only.
  - Needed on `beta` for the two-device test, and in production before or with the app 3.1.2.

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
