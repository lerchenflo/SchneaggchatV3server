# "Already seen" follows the account - Plan
Status: done, seen working in the app (user, 2027-01-01) · Date: 2026-12-19 · Release: 3.1.2

## Goal
A new device does not show the tour, the privacy card, the changelog, the contribute popup and announcements again, and the feedback badge only counts what is really new. The server stores per account what was already seen and tells the app when a feedback entry was done.

Source: `Todo.md`, "Release 3.1.2" (from the app session, user interview done there); app side: `todo/sync.md`, `sync-16`.

## Scope / non-goals
- In: one `seen` block in the own settings with a migration of two existing fields, `doneAt` on feedback entries, fewer `activityAt` moves, private settings no longer sent to friends.
- Not in: badge rules and tour logic (app), filling in values for existing accounts or old feedback entries, a change of the privacy policy.

## Decisions
| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| 1 | Field names, merge rules, defaults, migration | As in `Todo.md` (second version: one `seen` block) | Agreed between the user and the app session | 2026-12-19 |
| 2 | Who gets a settings change | Friends only when `profilePicVisibility` or `tagVisibility` changed; every other setting only reaches the own devices | User: one rule for all private settings | 2026-12-19 |
| 3 | Privacy policy | No change | User | 2026-12-19 |
| 4 | Two devices at once | One lock per user around reading, adding up and saving the settings. Replaces the direct database update of the first version | `User` has no version field, so one save can overwrite the other. The database can't compare app versions by number (`3.10.0` > `3.9.1`). Also protects two normal settings changes at once | 2026-12-19 |
| 5 | Limits | 200 tour tags of 1..60 characters; 20 feedback tabs of 1..40 characters (letters, digits, `_`, `-`); versions 1 to 4 numbers with dots; times and the announcement number >= 0. Otherwise 400 | The app has 10 tags and 4 tabs. Tab names become database keys, and a dot in a key would end in a 500 | 2026-12-19 |
| 6 | Entry set to done, reopened, done again | `doneAt` is the new time | It is news again for whoever waited for it | 2026-12-19 |

## Reuse
- Existing code used:
  - `user/UserService.kt` `updateSettings`: partial update, "nothing changed = no write, no message"
  - `notifications/NotificationService.kt` `notifyOwnUserUpdate`: own devices only
  - `feedback/FeedbackService.kt` `nextStamp`: the same stamp for `updatedAt`, `activityAt` and `doneAt`
  - `chat/ChatLocks.kt`: pattern for the lock per user
  - `core/migration/OldPushTokenCleanup.kt`: pattern for a start-up job that needs no marker
- Duplicates merged: none found.
- New reusable pieces: `User.ownUpdatedAt`, the sync time for changes only the own devices see (later private values use it too); `SeenState.add(...)`, all adding-up rules in one function without database access

## Design

**The `seen` block** (`PersonalUserSettings.seen`, only in the own row; optional `seen` in `POST /users/settings`, and every field in it is optional too)
| Field | Default | Adding up |
|---|---|---|
| `onboardingSeen: Boolean` | false | once true, it stays true |
| `tourTags: List<String>` | empty | sent ones are added |
| `privacySetupVersion: String?` | null | the higher version wins, compared by number |
| `changelogVersion: String?` | null | the higher version wins, compared by number |
| `feedbackTabs: Map<String, Long>` | empty | per tab the higher time wins, a time in the future counts as now |
| `lastContributePopupShown: Long` | 0 | the higher one wins, a time in the future counts as now |
| `lastDismissedAnnouncementId: Long` | 0 | the higher one wins |

The two old top-level fields `lastContributePopupShown` and `lastDismissedAnnouncementId` stay accepted in the request and are added to `seen`. They are no longer part of the answer. `/announcements/latest` and the registration use the values in `seen`.

**Sync time.** New `User.ownUpdatedAt: Instant?`. The own row's `updatedAt` is the newer of `updatedAt` and `ownUpdatedAt`, in `/users/sync`, in answers and on the socket. Rows of other users keep using `updatedAt` only.
- Picture or tag visibility changed: `updatedAt` moves, friends and own devices get their row (as today).
- Any other setting: only `ownUpdatedAt` moves, only the own devices get the row.
- Nothing changed: no write, no message.

**Feedback.** New `FeedbackEntry.doneAt: Instant?`, sent as `doneAt: Long?` (epoch millis) on every entry.
- Becomes `IMPLEMENTED` or `FIXED`: `doneAt` and `activityAt` = now.
- Same status again: both unchanged.
- Any other status, or a changed type: `doneAt` = null, `activityAt` unchanged.
- `updatedAt` moves on every status write, as today, so the change reaches the app with the normal sync.

## Compatibility + migration
- Start-up job `SeenStateMigration`: moves the two stored fields of every account into `seen` in one database update, the higher value wins if both exist, then removes the old ones. Nothing to do on the next start, so it needs no marker. Runs before the server accepts requests.
- Going back to the old server after the migration: it would find neither field, so dismissed announcements appear once more. Nothing else is lost.
- Other missing fields read as their defaults. Entries that are already done keep `doneAt` = null.
- App 3.1.1 ignores unknown fields (checked: `ignoreUnknownKeys` in `AppJson.kt` at `v3.1.1`). It keeps sending the two old fields and only sees fewer "updated" marks. That it copes without getting them back was checked by the app session.
- The server goes out before or with the app 3.1.2.

## Security + privacy
- The user id only comes from the token. The `seen` block is never part of another user's row.
- Changing a feedback status stays admin only.

## Steps
1. [x] Feedback: `doneAt` and fewer `activityAt` moves - `FeedbackEnums.kt`, `FeedbackEntry.kt`, `FeedbackResponse.kt`, `FeedbackService.kt`, `api_test.py`
2. [x] Private settings only reach the own devices - `User.kt`, `UserMapper.kt`, `UserService.kt`, `api_test.py`. Risk: an own row that does not move its time would never reach the second device, so the test covers sync and socket for both cases
3. [x] The `seen` block - `PersonalUserSettings.kt` (with the new `SeenState`), `UserController.kt`, `UserService.kt`, `api_test.py`. The two old fields stay where they are until step 4
4. [x] Move the two old fields - `SeenStateMigration.kt` (new), `PersonalUserSettings.kt`, `UserController.kt`, `UserService.kt`, `AnnouncementService.kt`, `Announcement.kt` (comment), `AuthService.kt`, `run.sh` (old accounts before the first start), `api_test.py`. More than 5 files: the fields can only move everywhere at once
5. [x] Full Docker test, contract to the app session, `Todo.md` (release list, what the first start logs, reminder to remove the migration and the two old request fields)

Every step: compile, diff review, commit on OK. Rollback: revert the commit, the new fields are simply ignored.

## Done criteria + verification
- `api_test.py`: defaults, every adding-up rule (also `3.10.0` against `3.9.1`), two requests at the same time keep both tags, a future time is stored as now, the two old request fields end up in `seen`, the migration on accounts with old fields, with both and with none, accounts already moved (a second start), an unchanged request moves no time and sends no socket message, a friend gets nothing for private settings but still gets visibility changes, every refusal, the `doneAt` and `activityAt` rules.
- Full Docker test passes.
- User: two devices on one account with the new app.

## For the app session (both solved there, 2026-12-19)
- A time in the future is lowered to the server's time. `feedbackTabs` only holds server times; for `lastContributePopupShown` the app takes over the lower time from the answer, else it would send its own again and again.
- A version has to be numbers with dots. The app sends null for anything else (`getVersionName()` on iOS can answer `unknown`).

## Open points
