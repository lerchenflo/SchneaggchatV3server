# Radar warner - Plan
Status: draft, not reviewed yet; next up, not before 2026-12-11 (user, 2026-12-10) · Date: 2026-12-10

## Goal
On police and mobile radar map entries, users see how many others confirmed "still there" during the current sighting, and can report "not here anymore". Two "gone" reports in a row end the sighting. Without reports a sighting ends by itself (police after 5 h, mobile radar after 2 days). The app keeps showing when the spot was last seen ("last seen here 2 weeks ago").

Kept small on purpose: police/radar is a small part of the map, so only the police and radar parts of `locationData` change; the map entry itself stays as it is.

## Scope / non-goals
- In scope: police and mobile radar parts of map entries.
- Not in scope: fixed radars (no last seen), other map types, a push when a sighting ends, showing voter names.
- Recap on kotlinx-datetime: moved to `docs/done/recap-window-plan.md` (built before this plan).
- Last step (user, 2026-12-10): read sightings and votes from a friend's radar warner database every 5-10 min (step 6). Read only: nothing of ours is sent there.
- No support for old app versions (hard cut, see Compatibility).

## Decisions
| # | Question | Decision | Why | Date |
|---|----------|----------|-----|------|
| 1 | What do "gone" reports do | The 2nd report ends the current sighting: last seen is cleared, so the spot is no longer highlighted. The entry stays on the map | Spots recur; name and speed limit stay for next time | 2026-12-10 |
| 2 | Count window | Recent only: the vote list belongs to the current sighting; it is cleared when a new one starts or one ends by "gone" reports | "Still there" means now | 2026-12-10 |
| 3 | Which parts | Police + mobile radar | Only these have sightings | 2026-12-10 |
| 4 | Repeat votes | One vote per user and part; voting again replaces it (new time, or switching still there/gone) | Count = distinct users | 2026-12-10 |
| 5 | Storage | Inside `locationData`: new fields on `LocationData.Police` and `LocationData.Radar`, with defaults. `MapEntry` unchanged | User: keep it in the location data if possible; it is | 2026-12-10 |
| 6 | "Still there" effect | Sets last seen = now and stores the vote; the reporter of a new sighting counts as the first "still there" | Highlight lasts longer | 2026-12-10 |
| 7 | Visibility | Server sends voter ids, the app shows only the count (and the user's own vote) | Own vote shows on every device; ids are already sent (createdBy/updatedBy) | 2026-12-10 |
| 8 | Active rule (app and server) | Police active for 5 h after last seen, mobile radar for 2 days. Replaces today's app rule (3 h / until midnight) | User: auto end is only the fallback now, the buttons are the main way | 2026-12-10 |
| 9 | When 2 "gone" reports count | 2 in a row: only "gone" votes newer than the newest "still there" count | Newest info wins; one mistaken "gone" can't add up with a later one | 2026-12-10 |
| 10 | Change log | Only real changes: "still there" (last seen = now) and the end by "gone" reports are logged; a vote that changes nothing else is not | Admins can undo a troll end; the log stays readable | 2026-12-10 |
| 11 | Entry with police and radar | Votes per part: the vote request names the type (`POLICE` / `RADAR`) | Fits `locationData`; each part has its own sighting | 2026-12-10 |
| 12 | Vienna date | Not needed any more for the map (fixed durations). kotlinx-datetime comes with the Recap change (`docs/done/recap-window-plan.md`) | Project CLAUDE.md forbids `java.time` | 2026-12-10 |
| 13 | "Still there" without an active sighting | Starts a new sighting: votes cleared, voter is first, push | Fits the planned quick "seen now" button | 2026-12-10 |
| 14 | "Gone" without an active sighting | The app hides the "gone" button; the server refuses a stale request with 409 | User: "remove the button then" | 2026-12-10 |
| 15 | Last seen after the end | New field `<type>LastSeenBeforeGone` keeps the last seen when "gone" reports end the sighting; votes are cleared | The app shows "last seen here 2 weeks ago" from last seen, else from this field | 2026-12-10 |
| 16 | Shown on | Police + mobile radar | Fixed radars have no last seen | 2026-12-10 |
| 17 | Recap | Use kotlinx-datetime instead of `java.time` | User request 2026-12-10 | 2026-12-10 |
| 18 | Push | Only when a sighting starts (a part goes from inactive to active). Confirmations of an active sighting never push. The 3 h cooldown, 1 h max age and clock skew rules go | Long sightings (5 h / 2 days) would push again and again otherwise | 2026-12-10 |
| 19 | Who sets last seen | Only the server: the vote endpoint, and creating a police / mobile radar part (create, added on edit, radar switched to mobile) starts a sighting at "now". Last seen leaves the edit form; upsert ignores the client's value | One path, no "edit started a sighting" special case | 2026-12-10 |
| 20 | Friend's radar warner: direction | Read only, polled every 5-10 min; changes update our entry and send the usual map update + push | None of our users' data leaves the server | 2026-12-10 |
| 21 | Friend's users | Their votes are stored in the same vote list with the id `ext:<their id>`; `SightingVote.userId` is therefore a String | Same rules for both ("once per user", "2 in a row") | 2026-12-10 |
| 22 | Linking their spots to our entries | The user imports their spots into our map first; the sync step builds on that link. Their OSM cameras use the id `osm-node-<id>`, the same format as our `MapSeedService.seedKey`, so `seedKey` = their id | User will handle it first; ids checked 2026-12-10 | 2026-12-10 |

## Reuse
- `MapSighting.kt` (`schneaggmap/MapSighting.kt:13-66`): `MapSightingType` and `isMobileRadar` stay; `newSighting` is rewritten to the "inactive to active" rule; the new pure functions (active rule, vote rules, server-owned fields) go in the same file.
- `withoutStaleLastSeen` (`MapSighting.kt:28`): extended so a radar that is not mobile also drops its votes and `radarLastSeenBeforeGone`.
- `SchneaggmapService.upsertMapEntry` (`schneaggmap/SchneaggmapService.kt:132`): save, `recordUpdate`, `notifyMapUpdate` and the push run in the same order for a vote. That part becomes one private function used by both, so it doesn't exist twice.
- `MapEntryVersionService.recordUpdate` (`schneaggmap/MapEntryVersionService.kt:85`): logs last seen changes as today; `diff` compares `locationData` without the vote lists.
- `NotificationService.notifyMapUpdate` / `notifyMapSighting` (`notifications/NotificationService.kt:550`, `:572`): unchanged.
- `MapEntry.seedKey` + `MapSeedService` pattern: likely link for step 6.
- `PollVoter` (`message/messagemodel/PollMessage.kt:167`) has a similar shape but belongs to polls; not shared (a map vote also carries `gone` and an `ext:` id).

## Design

### Data models that change

**1. `LocationData.Police`** - stored inside `map_entries.locationData`, sent to the app as stored, `schneaggmap/LocationData.kt`:
```kotlin
@TypeAlias("police")
data class Police(
    /** LongValue, epoch millis. Server-owned now: set by the vote endpoint and when a police part is created. Same stored type as before. */
    val policeLastSeen: AttributeValue?,
    /** New. Votes of the current sighting only. Server-owned. */
    val policeSightingVotes: List<SightingVote> = emptyList(),
    /** New. Epoch millis: last seen when two "gone" reports ended the sighting. Server-owned. */
    val policeLastSeenBeforeGone: Long? = null,
) : LocationData() {
    override fun schema() = emptyList<AttributeDefinition>()   // POLICE_LAST_SEEN removed: not editable any more
}
```

**2. `LocationData.Radar`** - same file:
```kotlin
@TypeAlias("radar")
data class Radar(
    val radarSpeedLimit: AttributeValue,
    val radarMobile: AttributeValue?,
    val radarRedLight: AttributeValue,
    /** LongValue, epoch millis, only on a mobile radar. Server-owned now. */
    val radarLastSeen: AttributeValue? = null,
    /** New, only on a mobile radar. */
    val radarSightingVotes: List<SightingVote> = emptyList(),
    /** New, only on a mobile radar. */
    val radarLastSeenBeforeGone: Long? = null,
) : LocationData() {
    override fun schema() = listOf(
        AttributeDefinition.IntDef(key = AttributeKey.RADAR_SPEED_LIMIT, required = true, min = 0),
        AttributeDefinition.BoolDef(key = AttributeKey.RADAR_MOBILE,    required = false),
        AttributeDefinition.BoolDef(key = AttributeKey.RADAR_RED_LIGHT,  required = true),
        // RADAR_LAST_SEEN removed: not editable any more
    )
}
```

**3. `SightingVote`** - new, stored inside the two vote lists (no own collection), `schneaggmap/model/SightingVote.kt`:
```kotlin
data class SightingVote(
    /** Our user id as ObjectId hex, or "ext:<id>" for a vote from the friend's radar warner (step 6). At most one vote per userId in a list. */
    val userId: String,
    /** false = "still there", true = "not here anymore". */
    val gone: Boolean,
    /** Epoch millis, like last seen: locationData goes to the app exactly as stored, so no Instant here. */
    val votedAt: Long,
)
```
Stored shape of a mobile radar part:
```json
{
  "_class": "radar",
  "radarSpeedLimit": { "_class": "int", "value": 50 },
  "radarMobile": { "_class": "bool", "value": true },
  "radarRedLight": { "_class": "bool", "value": false },
  "radarLastSeen": { "_class": "long", "value": 1765371600000 },
  "radarSightingVotes": [
    { "userId": "65f0c3...", "gone": false, "votedAt": 1765371600000 },
    { "userId": "ext:4711",  "gone": true,  "votedAt": 1765372200000 }
  ],
  "radarLastSeenBeforeGone": 1764000000000
}
```
Stored police/radar parts without the new fields read as empty list / null: no DB migration. No new index.

**4. `AttributeKey`** (`schneaggmap/model/AttributeKey.kt`) and `getValueByKey` (`schneaggmap/GetValueForKey.kt`): `POLICE_LAST_SEEN` and `RADAR_LAST_SEEN` removed (no longer attributes).

**5. `SightingVoteRequest`** - new, request body of `POST /map/sighting/vote`, in `SchneaggmapController.kt` next to `MapEntryRequest`. No defaults, so a missing field is a 400:
```kotlin
data class SightingVoteRequest(
    val entryId: String,
    val type: MapSightingType,   // POLICE or RADAR, existing enum
    val gone: Boolean,
)
```

**Unchanged (reviewed with "no old app support")**
- `MapEntry`, `MapEntryResponse`, `MapEntryMapper`: nothing to add, everything lives in `locationData`.
- `MapSyncResponse`, `SocketConnectionMessage.MapChange`: carry `locationData`, so they get the new fields by themselves.
- `MapSightingType`: kept; now also the `type` of the vote request. Push payload `MapSightingNotificationResponse` unchanged.
- `MapEntryVersion` / `FieldChange`: model unchanged; only the `diff` logic changes (decision 10).
- Stored type of `policeLastSeen` / `radarLastSeen` stays `AttributeValue?` (LongValue) although they are no longer attributes. Changing it to `Long?` is not needed for the apps, only for tidiness, and would need a migration of every stored police/radar part.
- Recap (step 5): no data model change, only the date types inside the code.

**Step 6 only (later, waits for the open points)**
- Config in `application.properties`: `radarwarner.api-key=${RADAR_WARNER_API_KEY:}` (empty = sync off), `radarwarner.url`, `radarwarner.poll-minutes` (5-10).
- Link to our entries: most likely the existing `MapEntry.seedKey` (`<app>-<id>`), so no new field; decided when the user has imported the spots.
- DTOs for their API response: defined when the API description is there.

### Rules (pure functions in `MapSighting.kt`)
- Active: police part with last seen < 5 h ago; mobile radar part with last seen < 2 days ago.
- Still there (type T): if T's part is not active, clear its votes (new sighting). Remove the voter's old vote, add `{voter, gone=false, now}`, set last seen = now. Push if the part was not active before.
- Gone (type T): if T's part is not active, 409. Remove the voter's old vote, add `{voter, gone=true, now}`. Count the gone votes newer than the newest still-there vote; at 2: `<type>LastSeenBeforeGone` = last seen, clear last seen, clear votes.
- Upsert (create or edit): the client's last seen, votes and "before gone" are ignored. A police / mobile radar part that already existed keeps the stored values. A new one (create, part added, radar switched to mobile) starts a sighting: last seen = now, votes = `[{editor, gone=false, now}]`, push. A radar switched to fixed loses last seen, votes and "before gone".
- Change log diff: compares `locationData` with the vote lists left out.

### API
- `POST /map/sighting/vote`, body `{ "entryId": String, "type": "POLICE" | "RADAR", "gone": Boolean }` → `MapEntryResponse`. The voter gets the entry back; everyone else gets the usual `MapChange`.
- Refusals: invalid id 400; unknown `type` 400; entry missing or deleted 404; entry without a police part (POLICE) or mobile radar part (RADAR) 400; `gone` without an active sighting 409.
- App shows: count = still-there votes of the part; own vote from `userId`; "last seen X ago" = last seen, else `<type>LastSeenBeforeGone`.

### Concurrency
Two saves at the same moment could overwrite each other. Now that votes live inside `locationData`, an edit could also drop a vote made at the same moment. `docs/done/map-version-sync-plan.md` is built first and solves this: every write goes through `MapEntryLookupService.saveIfUnchanged`, which only saves when the spot's `version` is still the one that was read, else `withOptimisticRetry` reloads and tries again. The vote uses the same function.

## Compatibility + migration
- No support for old app versions (hard cut). Server and app are released together.
- During the rollout an old app still sends last seen from its edit form; the server ignores it, so old apps can't report sightings until updated. Old apps also still use the old highlight times (3 h / until midnight).
- DB: no migration. New fields have defaults; stored last seen values keep their type and stay valid.
- Debug server data may be dropped.

## Security + privacy
- Caller only from `requireAuth()`; a vote can only add or replace the caller's own vote.
- Votes, last seen and "before gone" are server-owned: values the app sends in an upsert are ignored, so nobody can fake votes. `ext:` ids only come from the sync job.
- Any logged-in user may vote, like editing the map today.
- Voter ids go to all users (like createdBy/updatedBy today); the app shows no names.
- Friend's API key only in the server config (`${RADAR_WARNER_API_KEY}` env var, empty = sync off), never in the repo or a log. Requests carry only the key, a neutral User-Agent, no user data.
- Abuse: one vote per user; two different users are needed to end a sighting; admins can undo it via the change log. The endpoint is covered by the existing global rate limit.

## Steps
0. Handover to the client (when the user says planning is done): behaviour, endpoint and exact field names above; the client confirms the wire contract before step 3. App side (the client designs it): buttons, count, own vote, "last seen X ago", last seen out of the edit form, active times 5 h / 2 days in `ActiveSighting.kt`, quick "seen now" button uses the vote endpoint.
1. Model - `schneaggmap/LocationData.kt` (new fields, last seen out of `schema()`), new `schneaggmap/model/SightingVote.kt`, `schneaggmap/model/AttributeKey.kt` + `schneaggmap/GetValueForKey.kt` (last seen keys removed) - check: compile - risk: low - rollback: revert.
2. Rules - `schneaggmap/MapSighting.kt` (active 5 h / 2 days, new push rule, vote rules, server-owned fields on upsert, diff without votes, `withoutStaleLastSeen` extended), `src/test/.../MapSightingTest.kt` (5 h / 2 days edges, push only inactive to active, 2 in a row, replace own vote, new sighting clears votes, end fills "before gone", client values ignored on upsert, radar switched to fixed) - check: `run.sh unit` - risk: low - rollback: revert.
3. Endpoint - `SchneaggmapController.kt` (route + request), `SchneaggmapService.kt` (vote, upsert with server-owned fields, saved through `MapEntryLookupService.saveIfUnchanged`), `MapEntryVersionService.kt` (diff without votes) - check: compile + `run.sh unit` - risk: upsert path changes - rollback: revert.
4. Tests + docs - `scripts/docker-test/api_test.py` (radar push section `:2364-2391` moves from upsert last seen to create / vote; still there by 2 users; gone by 2 users ends it; refusal matrix: 400 invalid id, 400 unknown type, 404 missing/deleted, 400 no such part, 409 gone without sighting), `docs/domain-model.html` (Police/Radar fields, police/radar note `:974`) - check: `run.sh api` and `run.sh e2e` - risk: low.
5. Recap on kotlinx-datetime - moved to its own plan `docs/done/recap-window-plan.md` (built first, deadline 15 Dec 2026). Nothing left here.
6. Friend's radar warner sync (last step, after the user imported their spots) - new `schneaggmap/RadarWarnerSyncService.kt` (`@Scheduled`, fetch, compare, write `ext:` votes and last seen through the same vote rules + save/notify function as step 3), `application.properties` (key, URL, interval), tests with a fake API, docs - check: `run.sh` with a fake API answering fixed JSON - risk: their API down or changed (log a warning, keep our data, retry next run) - details wait for the open points.

## Done criteria + verification
- Unit tests for every rule pass; `run.sh` (unit, e2e, api) green, no route uncalled, no 5XX.
- Debug server, two accounts: A creates a police spot → active, count 1, push to B (if in area); B "still there" → 2 on both phones, no new push; A "gone" → nothing ends; B "gone" → highlight off, "last seen X ago" shown; B "still there" later → new sighting, count 1, push. A police spot without reports is no longer active after 5 h, a mobile radar after 2 days.
- Recap for the current and the last year shows the same numbers as before the switch.

## Friend's API - what is known (checked 2026-12-10)
- Full description and a script that fetches all endpoints at once: `~/Desktop/radar-v-api/` (`README.md`, `fetch_json.sh`; the key stays in that script / later in the env var, never here).
- Supabase REST; headers `apikey` + `Authorization: Bearer <key>`.
- Fixed camera list (`/rest/v1/rpc/get_fixed_camera_catalog`): `{ revision: Int, updatedAt: ISO string, cameras: [ { id, label?, curated, latitude, longitude, sourceUrl, maxSpeedKph?, municipality } ] }`. 135 cameras, all in Vorarlberg (36 municipalities); 8 `curated`.
  - 129 ids are `osm-node-<id>`: all 129 are in the client agent's Austria OSM file (`~/Desktop/osm-radars/data/radars_austria.json`, 1506 radars), positions within 5 m, 1 speed limit differs.
  - 6 ids are `rv-camera-<uuid>`: his own community cameras, not in OSM.
  - `revision` allows a cheap poll: skip when unchanged.
- No votes, no police, no mobile radars in this list.
- Live reports (`/rest/v1/active_reports?select=*&order=created_at.desc`): array of `{ id (UUID), type ("radar" seen; police?), title, description, municipality, region, location, street, direction, zone, latitude, longitude, source ("manual"), observed_at, created_at, last_confirmed_at, expires_at (ISO strings), confirmation_count, gone_count }`. Only active ones. **No user ids, votes only as counts.** `expires_at` = `last_confirmed_at` + 90 min in the one report seen.

## Open points
- Step 6: decision 21 (their votes with `ext:<their user id>`) does not fit the API: there are no user ids and no single votes, only `confirmation_count` / `gone_count` per report. Their single votes table (`confirmations`) is not readable and not needed (user, 2026-12-10). How their counts join ours (e.g. numbers per part next to our vote list) is decided in step 6.
- Step 6: their reports are not linked to our entries (live reports have only a UUID and a position): create a new entry per report, or match an existing police/mobile radar entry nearby?
- Step 6: their reports expire 90 min after the last confirmation, ours after 5 h / 2 days. Does their expiry, or their `gone_count`, end our sighting?
- Step 6: values of `type` besides `radar` (police?); ask the friend.
- Step 6: import his 6 own `rv-camera-*` cameras as fixed radars too (seedKey = their id)? And does his fixed list need polling at all, or is it a one-time import next to the OSM import?
- Step 6: which speed limit wins when his and OSM differ (1 case now): his curated value or OSM.
