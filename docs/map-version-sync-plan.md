# Map version sync - Plan
Status: built 2026-12-18, on `beta`, API test passed. Open: the check by hand with app 3.1.2 (see "Done criteria")

## Goal
The app downloads only the spots that changed. Today it uploads its whole list of spots with every
page (about 60 B per spot) and the server loads all spots for every page, so the cost grows with the
size of the map instead of with the changes. Ships with 3.1.2. App side: `map-2` in the app's `todo/map.md`.

## Scope / non-goals
- Only the saved spots (`map_entries`). The live positions of friends stay as they are.
- The app keeps all spots on the phone, also offline. No loading by area.
- No import of radars or other spots. The user asks again if one is needed.
- gzip: nothing to do, on for JSON answers since the chat release (`application.properties:20`).

## Decisions
By the user, 2026-12-16.

| # | Question | Decision | Why |
|---|---|---|---|
| 1 | Main reason | Less data | |
| 2 | Old route `POST /map/sync` | Removed right away | Hard cut like every release. Apps up to 3.1.1 keep their spots and the live changes, but miss changes made while they were offline |
| 3 | Mark an answer as a full reload | No | After a restored backup old spots can stay on phones |
| 4 | Edit of a deleted spot | 404 "Map entry not found" | Today it reappears on all phones until their next sync |
| 5 | Save without a change | 200 with the unchanged spot, nothing saved or sent | |
| 6 | Edit made on an old copy | Last save wins, as today | Rare; the change log keeps both edits, an admin can restore |
| 7 | Delete of a deleted spot | 200, nothing happens | Same rule as the other resends |
| 8 | Spots added by hand in MongoDB | The server never looks for them | See "Changes by hand" |
| 9 | Spots that exist today | Numbered once, on the first start of the new server | Without a number the app would get an empty map |
| 10 | `docs/radar-warner-plan.md` | Its save protection uses the version now | One shared save function |

## Reuse
- Pattern: `TagService.catalogSync` and `TagLookupService.findChangedSince` (`tags/`): same parameters,
  same answer, same handling of a client that is ahead of the server.
- `VersionCounterService` (`withVersion`, `withVersions`, `safeWatermark`) as it is.
- Save: the rule of `MessageService.saveIfUnchanged` (write only if the version is still the one that was
  read). `withOptimisticRetry` is already around the map writes but never triggers today, because nothing
  checks for a parallel change. With this rule it works.
- **Merged:** four places write spots today (edit, delete, admin revert, seed). All go through one new
  `schneaggmap/MapEntryLookupService.kt`: reads, `findChangedSince`, `saveIfUnchanged`, `insertAll`. The
  radar warner votes use it later.

## Design
**Data:** `MapEntry.version: Long = 0`, indexed. New counter `MAP("mapentries")` in `SyncCollection`. Every
create, edit, delete and revert gets the next number. Deleted spots stay as rows with `deleted: true`.
Not related to `MapEntryVersion`, which is the change log.
A spot without a number counts as 0 when it is saved, so editing or reverting it works and numbers it.

**API**

`GET /map/sync?since=<Long, default 0>&page_size=<1..1000, default 400>`

```
updatedEntries: [MapEntryResponse]   unchanged fields
deletedEntries: [String]             spot ids
newVersion:     Long                 the next `since`
moreEntries:    Boolean              true = call again with newVersion
```

- Oldest change first, only versions above `since`, up to the safe watermark. A spot that changes
  while the app is paging comes again on a later page.
- `since=0` leaves deleted spots out of the first page.
- `since` above the server's number (database reset or restored): the server answers as for 0.
- Refusals: `since` negative 400 "Invalid since version", `page_size` outside 1..1000 400 "Invalid page
  size", no login 401. `POST /map/sync` gives 405.
- `/map/upsert` and `/map/delete`: same fields, new rules from decisions 4, 5 and 7.
- Socket `mapchange`: unchanged.

**What the app has to do**
- Keep `newVersion` and save it together with the rows of the page. Only the sync moves it, never a
  socket frame or the answer of an own save, else changes in between are skipped.
- Start from 0 with an empty spot table after the app update: deleted spots are not sent on a first
  sync, so old rows would stay forever.
- A sync page can be older than a live change that arrived meanwhile. `updatedAt` tells which is newer;
  without that check the next sync repairs it.
- `newVersion` below the `since` it sent means the server started over.

**Existing spots:** new `core/migration/MapEntryVersionMigration.kt`, same form as `ChatExtensionMigration`:
runs before the first request, numbers every spot without a version (deleted ones too), then sets the
marker `map_entry_version_v1` in `migrations` and never runs again. An interrupted run continues with the
spots still missing. Removed with the other migrations in the cleanup release.

**Changes by hand in MongoDB**
- A new spot needs a `version`: raise `seq` of `mapentries` in `counters` by the number of spots, then use
  the new numbers. Without it no app ever gets the spot.
- A change by hand needs a new number the same way.
- Never remove a document: set `deleted: true` with a new number. A removed one stays on the phones
  (the old sync noticed it).

## Compatibility + migration
- Server 3.1.2 goes live before or with app 3.1.2, as already needed for the reactions. `beta` must not
  go to `main` before that: the released apps use the production server. The test server can update any time.
- Rolling the server back: the old code drops `version` when it saves a spot. After that delete the marker
  `map_entry_version_v1`, so the next start of the new server numbers those spots again.

## Security + privacy
- Login required. Every user gets the same spots as today, no new data about users.
- `since` and `page_size` are checked; one call reads at most one page instead of the whole collection.

## Steps
All done 2026-12-18.

0. Done 2026-12-16: the client session checked the contract against the app code, it fits. The app empties its
   spots when it starts from 0 or gets a `newVersion` below its `since`. Its question whether a page can
   pass a save that is still running found a gap in `VersionCounterService.safeWatermark`, which messages
   and tags had too. Fixed on its own, before this plan.
1. Version on edit and delete: `util/SyncCollection.kt`, `schneaggmap/model/MapEntry.kt`, new
   `schneaggmap/MapEntryLookupService.kt`, `schneaggmap/SchneaggmapService.kt` (decisions 4, 5, 7),
   `MapSightingTest.kt` (constructor). Check: compile. Risk: edits that clash are retried, not lost.
2. The other writers and the existing spots: `schneaggmap/MapEntryVersionService.kt`,
   `schneaggmap/MapSeedService.kt`, new `core/migration/MapEntryVersionMigration.kt`,
   `scripts/docker-test/run.sh` (old spots without a version before the start). Check: compile.
   Risk: the migration writes to every spot, but only adds the number.
3. Sync: `schneaggmap/SchneaggmapController.kt`, `schneaggmap/SchneaggmapService.kt`,
   `scripts/docker-test/api_test.py`. Check: API test.
   From here on apps up to 3.1.1 can't sync the map.
4. Comments that name `/map/sync` as the example of the id sync: `FeedbackService.kt`, `ChatExtension.kt`,
   `ChatExtensionService.kt`, `AdminScoreService.kt`; unused query in `repository/MapEntryRepository.kt`.
   Check: compile.
5. Docs: `routes.md` and `persistence-and-entities.md` of the project skill, cleanup item in `Todo.md`.

Rollback: revert the commits, see "Compatibility + migration".

## Done criteria + verification
API test (`scripts/docker-test/run.sh api`):
- Spots stored without a version before the start: all numbered, the live ones arrive with `since=0`, the
  deleted one does not. The marker is set.
- Paging with a small `page_size` gives the same spots as one big page, each once, versions only grow.
- At the newest version: nothing. After one edit: exactly that spot. After a delete: exactly that id.
- Admin revert, restore of a deleted spot and "restore map to a time" arrive with the next sync.
- `since` above the server's number: all live spots.
- Save without a change and a second delete: 200, same `newVersion`, no `mapchange`, no new change log row.
- Edit of a deleted spot: 404, it stays deleted. Two parallel edits: both 200, one final state.
- Refusal matrix: the 400s above, 404, 405 for the old route. `/map/sync` leaves the shared id sync check.

By hand, with app 3.1.2: update from 3.1.1 with spots on the phone, then delete one on a second device.

## Open points
None.
