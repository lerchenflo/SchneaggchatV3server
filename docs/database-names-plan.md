# Database names - Plan
Status: built 2027-01-01, on `beta` since 2027-01-01; open: check the first start on the test server, then production with 3.1.3 (approved 2027-01-01) · Date: 2027-01-01 · Release: 3.1.3

## Goal
Every collection name starts with the feature it is needed for, so the sorted list (mongo-express, drop-downs) groups them. No full class name is stored in the database, and no collection name is typed out in the code a second time. Source: user, 2026-12-21 and 2027-01-01 (`Todo.md`, "Database names").

## Scope / non-goals
- In: 15 collections get a new name, existing data of both servers moves along, full class names on the outer level of old rows become the alias.
- Out: fields, indexes and their names, the ids inside `counters` (`messages`, `tags`, `mapentries`), the style of the aliases, the app (it never sees any of this).

## Names
| Area | Today | New |
|---|---|---|
| users | `users` | stays |
| | `refreshTokens` | `users_refresh_tokens` |
| | `friendships` | `users_friendships` |
| | `friendship_settings` | `users_friendship_settings` |
| | `userlocations` | `users_locations` |
| | `socketconnections` | `users_connections` |
| server | `server_metrics`, `server_warnings` | stay |
| | `app_logs` (requests and errors of the dashboard) | `server_logs` |
| | `logs` (what users did) | `server_user_logs` |
| | `request_counts` | `server_request_counts` |
| | `counters` | `server_counters` |
| chats | `chats` | stays |
| | `chatmembers` | `chats_members` |
| | `chat_extensions` | `chats_extensions` |
| games | `gamescores` | `games_scores` |
| | `games_schneaggguess_photos`, `_dailies`, `_daily_attempts` | stay |
| map | `map_entries` | stays |
| | `map_entry_versions` | `map_entries_versions` |
| website | `faqentries` | `website_faq` |
| | `donations` | `website_donations` |
| others | `messages`, `messages_uploads`, `events`, `tags`, `announcements`, `feedback_entries`, `feedback_comments` | stay |

## Decisions
| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| 1 | Names | The table above. The prefix is the exact name of the main collection | `chats` and `chats_members` stand below each other | user, 2027-01-01 |
| 2 | When | With release 3.1.3 | One backup and one downtime, the test server tries it first | user, 2027-01-01 |
| 3 | How it runs | By itself at server start, removed once it ran on production | Nobody can forget it | user, 2027-01-01 |
| 4 | Way back to the old server | Only the backup, no command that renames back | User's choice. Cost: everything written since the update is lost | user, 2027-01-01 |
| 5 | Full class names in old rows | Replaced on the outer level without a check on production first. Deeper ones are only reported in the log | User's choice | user, 2027-01-01 |
| 6 | Style of the aliases (`chatmember`, `appLog`) | Stays mixed | Changing it means rewriting every row, for looks only | user, 2027-01-01 |
| 7 | Old and new collection both hold data | Not handled, "this does not happen" | No extra code. The rename itself refuses a filled target, so nothing is ever overwritten | user, 2027-01-01 |
| 8 | Keep it tidy | A test checks every collection name and alias | Also covers other sessions | user, 2027-01-01 |
| 9 | Collections no code uses any more | Listed with their row count, the user decides what is deleted | | user, 2027-01-01 |

## Checked (2027-01-01)
- All 30 `@Document` classes have a `@TypeAlias`, and so have the stored sub-types (`LocationData`, `ExtensionItemData`, `ExtensionSettings`). `AttributeValue` has its own short names in `MongoConfig.kt`.
- Mongo 9.0 in a throwaway container: the rights of the app's database user (`readWrite`) are enough to rename, 200,000 rows take no measurable time, indexes and their names move along.
- **Spring creates the new, empty collections with their indexes at startup** (`auto-index-creation=true`). Renaming onto an existing collection fails (`NamespaceExists`), so an empty target is dropped right before.
- **The server itself writes before the migration would run** (found in the trial of step 6): `LoggingService` stores `SERVER_START` while it is created, so `server_user_logs` was filled already and the rename failed. So the migration hangs on the creation of the `MongoTemplate`, before any other bean gets it.
- A missing source is an error too (`NamespaceNotFound`), so only existing ones are renamed. That also makes later starts do nothing.

- Typed-out collection names in the code, found by search: `RecapService.kt` (3), `GamesService.kt` (2), `MonitoringService.kt` (2), `UserLocationService.kt`, `MessageService.kt`, `TagLookupService.kt`, `RequestCountService.kt`, `FeedbackService.kt`. A missed one would not crash but find nothing.
- The same way of renaming ran on both servers once already, for `groups` to `chats` in 3.1.0 (`docs/E2E_ROADMAP_SERVER_PLAN.md`, section on the rename pre-step).

## Reuse
- `core/migration/OldMessageFieldsCleanup.kt`: same pattern (while the server starts, no marker), but earlier, see above. The new class stands next to it.
- `mongoTemplate.getCollectionName<Message>()`, used already in `MediaRetentionService.kt` and `UserLookupService.kt`: replaces the typed-out names.
- `scripts/docker-test/run.sh` already fills the database with old data before the server starts (tags, a message with old fields, counters). The old collection names go in there too.
- New and reusable: the guard test.

## Design
`core/migration/CollectionRenames.kt`, one list of old name to entity class (the new name comes from `@Document`). At the start of the server:

1. Nothing of the list exists under its old name: done, nothing else runs.
2. In all collections: rows whose `_class` starts with `com.lerchenflo.` get the alias of the collection's type. Then every row is read once, and full class names deeper inside are logged as a warning: collection, field, class name and count, never content.
3. Rename one after the other: drop the new collection if it is empty, rename, then create the indexes of the class again (one that is new in this version was only on the dropped collection). This comes after step 2, so that an interrupted start repeats everything that is missing.
4. Delete what earlier versions left over (user, 2027-01-01, seen at the first start on the test server): `migrations`, the markers of removed startup migrations, and `map_subtypes`, only when empty. Runs at every start, also when nothing is renamed, and only after the renames: until then server 3.1.2 can come back and needs the markers.
5. Log what was renamed, and every collection no class belongs to, with its row count.

An error stops the start of the server: running on with empty collections would log everybody out and hide friends and scores.

## Compatibility + migration
- App: no change, any version.
- Both servers get it with the normal update. Backup first (`backup.sh`), as for every release. It is the only way back.
- Look right after the update whether login, friends, chats and scores are there. The later somebody goes back to the backup, the more is lost.
- Names used by hand change too: commands in the README and in notes of the user, e.g. `db.refreshTokens`.

## Security + privacy
No new route, no new rights. The log holds only names and counts, no content of users.

## Steps
All done 2027-01-01.

Never deployed in between: between steps 3 and 6 the code compiles, but only step 7 runs the Docker tests again.

1. Typed-out names come from the class - `RecapService.kt`, `GamesService.kt`, `UserLocationService.kt`, `MessageService.kt`, `GamesSchneaggguessScoreTest.kt` - affected unit tests - risk: none, same names
2. The same for `TagLookupService.kt`, `RequestCountService.kt`, `MonitoringService.kt` and `FeedbackService.kt`
3. New names for users - `RefreshToken.kt`, `Friendship.kt`, `FriendshipSetting.kt`, `UserLocation.kt`, `ConnectionLogEntry.kt`
4. New names for server and the rest, one line each (10 files in one batch, user 2027-01-01) - `AppLog.kt`, `LoggingService.kt`, `RequestCount.kt`, `VersionCounter.kt`, `ChatMember.kt`, `ChatExtension.kt`, `GameScore.kt`, `MapEntryVersion.kt`, `FaqEntry.kt`, `Donation.kt`
5. (part of step 4)
6. Migration and guard test - `CollectionRenames.kt` (new), `DatabaseNamesTest.kt` (new), `Todo.md` (one-shot list, release table) - risk: a missing pair in the list would leave data behind. So step 7 fills every old collection
7. Docker tests - `run.sh` (old collections with rows before the start, one with a full class name, one with a deeper one), `api_test.py` (every row arrived, old names gone, indexes there), `e2e.py`, `live_test.py` - `run.sh` complete
8. Comments that name an old collection link the class instead (`[RefreshToken]`), so the next rename finds them - about 15 files, comments only, in batches of 5
9. Docs - `README.md`, `docs/domain-model.html`, `docs/UNIFIED_NOTIFICATIONS_PLAN.md`, `docs/schneaggguess-plan.md`, project skill. Finished parts of old plans keep the old names, they describe what was true then

Rollback of every step: revert the commit, nothing is deployed before the release.

## Done criteria + verification
- `run.sh` is green except for the known race tests, including the start on a database with the old names.
- A second start of the server renames nothing.
- No old collection name is left in `src/` (except the migration), `scripts/` (except the old data for the migration test) and `README.md`.
- Test server: log of the update read, login, friends, chats and scores are there.
- Production: the same at the release. Afterwards remove `CollectionRenames.kt`.

## Open points
None.
