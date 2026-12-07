# Location-based notifications – server plan

Status: built 2026-12-06 (user: build now, ships in 3.1.0; commits 24be02e, 4744866, 2baa1bd, 3c1fe41 + API test). Changes from section 5, server internal only: `NotificationService.notifyMapSighting` still picks the radar receivers itself (through `NotificationAreaService.sightingReceivers`); the APNs radar text names the area ("Police seen in Vorarlberg"). Earlier: plan only, interview done 2026-12-03, nothing built. Client review 2026-12-03: agreed except C1-C3 (C1, C3 taken in; C2 taken in without presets) and Q1-Q7 (answered below); the client must not build before every question is answered (user). Ships in the forced-update release with tags, chat-based and extended onboarding (user, 2026-12-03): no old-app support, no compatibility path.
Client side: `~/Desktop/SchneaggchatV3/plans/Todo.md:45` (plan item), `plans/PRIVACY_SETUP_PLAN.md` (card `NOTIFICATION_AREAS`).
Flow: user reviews this plan → contract to the client → client "agreed" → build in steps.

## 1. Decisions (user, 2026-12-03)

| # | Decision |
|---|---|
| D1 | **Notification areas**: the user sets up to 10 areas (switched-off ones count). Each area is a **freeform shape** (polygon) drawn on the map, with an optional name ("Austria", "Vorarlberg"), an on/off switch and feature ticks (D15). No circle type: a circle is just a polygon the app draws. |
| D2 | **The live position is never used** for any push. `userlocations` stays friend sharing only (foreground, 24h TTL). |
| D3 | An area counts only for the features ticked on it (D15). The feature settings stay global: `mapSightingPush` and `publicEventPush` (D9). |
| D4 | Users of the areas: police / radar sightings, the push for new public events (hobby match and nearby, D8), later "I'm free now" (hook only). |
| D5 | Per feature: **no area ticked for the feature** (enabled or not): it works as today, from everywhere. Radar: every sighting. Events: hobby matches at any distance, no event push without a hobby match. |
| D6 | Per feature: **areas ticked for the feature but all switched off**: nothing for that feature. It works as a pause. Turning a feature off completely stays its global setting. |
| D7 | A place outside every enabled area ticked for the feature: no push. A public event with hobby tags but **no location**: hobby-matched users get the push (as today). |
| D8 | **One push for a new public event** ("New event near you", plus "matches your hobby X" when a hobby matches). Replaces the hobby (tag) push. Never twice; the normal audience (friends + invited, they get the `event` push) does not get it. |
| D9 | **One setting** `publicEventPush`: `OFF` / `HOBBIES` (only hobby matches) / `ALL` (hobby matches + every public event inside an area), default `ALL`. Replaces `tagEventPush`. |
| D10 | Client shows a status line per feature under the area list, e.g. "Radar: from everywhere" / "Events: only Vorarlberg" / "Radar: all areas off" (server unchanged). The onboarding card is designed freely by the client. |
| D11 | No daily push limit for now; add one later if public events get too many. |
| D12 | **No preset areas** (no regions, no templates). The user always draws the shape. |
| D13 | **No size limit** for an area (all of Austria or Europe is allowed, e.g. for radar). |
| D14 | Pushes **name the matching area** when it has a name: "New event in Vorarlberg", radar "in Austria". |
| D15 | **Feature ticks per area**: `RADAR`, `EVENTS` (both on by default). An area only counts for the ticked features. Later features ("I'm free now") get their own value. |

## 2. One rule for "near a place"

`user/notificationareas/NotificationAreaService.kt` (new, used by every feature):

- `reaches(areas: List<NotificationArea>, feature: AreaFeature, place: LatLong?): Boolean` (radar, hobby match)
  - `place == null` → true (D7, only the hobby match passes null)
  - `ticked = areas.filter { feature in it.features }`; `ticked.isEmpty()` → true (D5)
  - else → any of `ticked` with `enabled && inside(place, area.polygon)` (D6: all off = false)
- `matchingAreaName(areas, feature, place): String?`: name of the first enabled area (list order) ticked for `feature` that contains `place` and has a name (D14).
- `filterReached(userIds, feature, place)`: loads the areas of `userIds` (one query, projection) and keeps those that `reaches`.
- `nearbyUserIds(feature, place)` (`ALL` event receivers, later "I'm free now"): users with at least one enabled area ticked for `feature` that contains `place`. Users without such an area never match (D5).
- The hobby candidates (`UserLookupService.findTagPushReceivers`) are full `User`s already, so they need no extra query.

Queries through `MongoTemplate` with a small projection class (`_id`, `settings.notificationAreas`, `settings.publicEventPush`), not a repository projection (that built a full `User` from the partial document and failed, see `UserLookupService.findMapSightingPushUserIds`).

### Point in polygon (shared with the client, same answer on both sides)

Planar on lat/long (x = `long`, y = `lat`), polygon closed implicitly (last point → first), no antimeridian handling (Austria). A point on an edge counts as inside. Self-intersecting shapes follow the even-odd rule.

```
EPS = 1e-12
onSegment(p, a, b) =
    abs((b.long - a.long) * (p.lat - a.lat) - (b.lat - a.lat) * (p.long - a.long)) <= EPS
    && min(a.long, b.long) - EPS <= p.long <= max(a.long, b.long) + EPS
    && min(a.lat,  b.lat)  - EPS <= p.lat  <= max(a.lat,  b.lat)  + EPS

inside(p, poly):
    for each edge (poly[j], poly[i]), j = i - 1 (j = n - 1 for i = 0):
        if onSegment(p, poly[j], poly[i]) return true
    result = false
    j = n - 1
    for i in 0 until n:
        if ((poly[i].lat > p.lat) != (poly[j].lat > p.lat)) &&
           (p.long < (poly[j].long - poly[i].long) * (p.lat - poly[i].lat) / (poly[j].lat - poly[i].lat) + poly[i].long):
            result = !result
        j = i
    return result
```

## 3. Data

Stored in the user's `PersonalUserSettings`: synced to the own devices like every other setting, never part of another user's row.

```kotlin
// user/usermodel/NotificationArea.kt
data class NotificationArea(
    val id: String,                 // client-generated UUID, ≤ 36 chars, unique in the list, kept across edits
    val name: String? = null,       // ≤ 40 chars, trimmed, blank = null
    val polygon: List<LatLong>,     // 3..100 points, closed implicitly, non-zero area
    val enabled: Boolean = true,
    val features: Set<AreaFeature> = setOf(AreaFeature.RADAR, AreaFeature.EVENTS), // empty = counts for nothing
)

enum class AreaFeature { RADAR, EVENTS }

// PersonalUserSettings
val notificationAreas: List<NotificationArea> = emptyList(), // ≤ 10, switched-off ones count
val publicEventPush: PublicEventPush = PublicEventPush.ALL,   // replaces tagEventPush

enum class PublicEventPush { OFF, HOBBIES, ALL }
```

- Documents without the fields read as "no area" and `ALL` (defaults), so no data migration is needed. `tagEventPush` is only on beta and ships in the same release, so no production value is lost when it goes away.
- 100 points (not 200): the areas travel in every own-user sync and socket update; 10 × 100 points stay under ~45 KB. The client simplifies drawn lines before sending.
- Non-zero area: shoelace `abs(sum) / 2 > 1e-10` (deg², about 1 m²).
- `nearbyUserIds` today: query `settings.notificationAreas` with `$elemMatch: {enabled: true, features: <feature>}`, then the polygon check in memory. Fine for the current user count. If users grow past ~50k: own `notificationareas` collection with a 2dsphere index on a GeoJSON polygon (`$geoIntersects` with the place), wire format unchanged.
- Privacy: the server only stores shapes the user drew, never where they are. Coordinates are never logged (`AppLogger` lines name the user only). Deleted with the account (they sit in the user document).

## 4. Contract (client review 2026-12-03)

- `POST /users/settings`: new optional fields
  - `notificationAreas: [{id, name?, polygon: [{lat, long}], enabled, features: ["RADAR", "EVENTS"]}]`: `null` = keep, a list = replace all, `[]` = remove all (back to D5).
  - `publicEventPush: "OFF" | "HOBBIES" | "ALL"`; `tagEventPush` is removed.
  - 400 on: more than 10 areas, missing / duplicate / over-long `id`, fewer than 3 or more than 100 points, invalid lat/long (`ValidationUtils.validateLatLong`), zero area, name over 40 chars, unknown feature value.
  - Answer and sync to the own other devices as for every setting: `settings.notificationAreas`, `settings.publicEventPush` on the own user.
- Push for a new public event (D8), replaces `tag_event` / `tagevent`:
  - Push `_class: "public_event"`: `eventId`, `eventTitle`, `creatorId`, `creatorName`, `startDate` (epoch ms `Long`, as in `tag_event`), `tagId?`, `tagNameEn?`, `tagNameDe?`, `tagNameIt?`, `tagNameDeAt?` (names of `tagId` for the iOS extension, which has no catalog), `areaName?` (D14).
  - `tagId` set = hobby match ("matches your hobby X"); null = only near. Several matches: as today, the receiver's favourite matching tag, else the first matching tag in the receiver's own tag order.
  - `areaName`: first enabled named `EVENTS` area of the receiver that contains the event location; null without location, without a named matching area, or for a receiver without areas.
  - APNs fallback body: "New event near you" / "New event in {areaName}".
  - Socket `publicevent`: `event` (EventResponse), `tagId?`, `areaName?` (no tag names, the app has the catalog).
  - Delivery `Delivery.Alert` (socket for connected devices, push for the rest).
- Radar sighting push: same fields plus `areaName?` (first enabled named `RADAR` area containing the sighting, D14), only fewer receivers.

## 5. Code changes (build steps, ≤ 5 files each)

1. Data + settings: `NotificationArea.kt`, `PersonalUserSettings.kt` (`notificationAreas`, `publicEventPush` instead of `tagEventPush`), `UserController.kt:274/:302` (settings request), `UserService.kt:530` (validate + store), `ValidationUtils.kt` (`validateNotificationAreas`).
2. Rule: `NotificationAreaService.kt` (`inside`, `reaches`, `matchingAreaName`, queries), `UserLookupService.kt` (area projection queries; `findTagPushReceivers:132` filters `publicEventPush != OFF` instead of `tagEventPush`), unit tests for `inside` (edge, vertex, concave, self-crossing) and `reaches` (no ticked area, ticked but all off, other feature only, null place).
3. Radar filter: `SchneaggmapService.kt:180` picks the receivers (`findMapSightingPushUserIds` → `filterReached(RADAR, entry.coordinates)`, with `areaName` per receiver) and passes them to `NotificationService.notifyMapSighting` (`:516`, takes the receivers instead of querying them); `MapSightingNotificationResponse` gets `areaName?`.
4. Public event push (D8), `EventService.sendTagPush:333` becomes `sendPublicEventPush`, on create of a `PUBLIC` event only:
   - Hobby receivers: as today (`publicEventPush` `HOBBIES` or `ALL`), then `reaches(areas, EVENTS, event.location)`; they get `tagId` + names.
   - Near receivers: when the event has a location, `nearbyUserIds(EVENTS, location)` with `publicEventPush == ALL`; `tagId` null.
   - Union, minus creator, audience (invited + creator's friends), blocked rows with the creator. One push per receiver, `areaName` per receiver.
   - `NotificationService.notifyTagEvent` → `notifyPublicEvent`, `TagEventNotificationResponse` → `PublicEventNotificationResponse`, `SocketConnectionMessage.TagEvent` → `PublicEvent` (sealed type **and** `@JsonSubTypes`), APNs texts.
   - A failing push never fails the create request (as today).
5. `api_test.py`: settings with areas (every 400 case), `publicEventPush` values, sighting inside / outside an area, hobby match filtered by area, `ALL` reaches an area owner without a hobby match, audience skipped, all-off pause, radar-only area ignored for events, `areaName` in the payload.

## 6. Open

- Only on create, never on an edit (like the hobby push today): an event moved into an area later sends nothing.
- No daily limit (D11).
- "I'm free now" uses `nearbyUserIds` once that feature is planned (user, 2026-12-03: later, not this release; new feature value then).
- Extra uses decided (user, 2026-12-03): no push for new map places, no region for announcements, no "near me" friend search (areas stay fully private). Yes: an event list filter "only in my areas" (`EVENTS` areas), client only, server unchanged.
- Client plan: `~/Desktop/SchneaggchatV3/plans/LOCATION_NOTIFICATIONS_PLAN.md`, accepted the final contract (2026-12-03). The app simplifies drawn areas to about 30 points.
