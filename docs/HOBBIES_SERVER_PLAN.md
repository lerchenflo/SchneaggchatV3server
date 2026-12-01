# Hobbies – server plan

Status: built on beta (2026-11-29 to 2026-12-01), docker test green (unit, e2e, API 0 problems). Contract sent to the client as built. Source: client handover from `schneaggchatv3-70`
(client plan `~/Desktop/SchneaggchatV3/plans/HOBBIES_PLAN.md`, starter list + EventType table approved there).
Flow: user reviews this plan + DTOs → contract proposal to the client → client "agreed" → build in steps.

Breaking release: no compatibility for old apps (`EventType` goes away, `type` on events is removed).

## Package layout

- `hobbies/` new feature package: `HobbyController` (`/hobbies/**`), `HobbyService`, `HobbyLookupService`
  (owns the repository), `HobbySeedService`, `model/` (`Hobby`, `UserHobby`, requests, responses, `HobbyMapper.kt`).
- `repository/HobbyRepository.kt`.
- Seed data: `src/main/resources/seed/hobbies.json` (16 categories, 107 hobbies, de-AT empty).
- Admin: `website/admin/AdminHobbyService.kt`, routes in `AdminController`, new tab in `chefdev.html/js`.

## 1. Mongo documents

```kotlin
/** One catalog entry. Category = no parent. Any depth below a category. Never hard-deleted (sync tombstone). */
@TypeAlias("hobby")
@Document("hobbies")
@CompoundIndexes(
    CompoundIndex(name = "version_idx", def = "{'version': 1}"),
    CompoundIndex(name = "parent_idx", def = "{'parentId': 1}"),
)
data class Hobby(
    @MongoId(FieldType.STRING) val id: String, // never changes, always stored as a string. Seed + admin: English slug ("motorcycling"); user-created: ObjectId hex
    val parentId: String?,              // null = category
    val nameEn: String,                 // always set
    val nameDe: String? = null,
    val nameIt: String? = null,
    val nameDeAt: String? = null,       // only set when nameDe is set
    val forHobbies: Boolean? = null,    // categories only (null on hobbies)
    val forEvents: Boolean? = null,     // categories only (null on hobbies)
    val version: Long,                  // SyncCollection.HOBBIES, new one on every change
    val deleted: Boolean = false,       // tombstone for the sync
    val mergedIntoId: String? = null,   // set with deleted = true by an admin merge
    val createdBy: ObjectId,            // always set: seed = first admin user, fallback testaccount; admin page = that admin, else the creating user
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** On User. List order = order the user added them (client shows favourites first). */
data class UserHobby(
    val hobbyId: String,
    val level: HobbyLevel,
    val note: String? = null,           // max 200, except a merged note (see merge)
    val favourite: Boolean = false,
)

enum class HobbyLevel { PRO, ADVANCED, BEGINNER, WANTS_TO_LEARN, INTERESTED }
```

Changes to existing documents:

```kotlin
// User (+ index {'hobbies.hobbyId': 1} for search and push)
val hobbies: List<UserHobby> = emptyList(),

// PersonalUserSettings
val hobbyVisibility: ProfileVisibility = ProfileVisibility.PUBLIC, // same enum: PUBLIC / FRIENDS_AND_GROUPS / FRIENDS
val hobbyEventPush: Boolean = true,

// Event
val categoryId: String,                                  // replaces `type: EventType`
val hobbyIds: List<String> = emptyList(),                // hobby or category ids (tags)
val targetLevels: List<HobbyLevel> = HobbyLevel.entries, // levels the hobby push is for
```

## 2. Wire DTOs

### Catalog sync – `GET /hobbies/sync?since=0&page_size=500`

Version watermark like `/messages/sync` (bounded by `safeWatermark`). Oldest first. Client loops with
`newVersion` until `moreEntries` is false. `since=0` skips tombstones (nothing to delete yet).

```kotlin
data class HobbySyncResponse(
    val updatedEntries: List<HobbyResponse>,
    val deletedEntries: List<DeletedHobbyResponse>,
    val newVersion: Long,
    val moreEntries: Boolean,
)

data class HobbyResponse(
    val id: String,
    val parentId: String?,
    val nameEn: String,
    val nameDe: String?,
    val nameIt: String?,
    val nameDeAt: String?,
    val forHobbies: Boolean?,   // categories only
    val forEvents: Boolean?,    // categories only
)

data class DeletedHobbyResponse(
    val id: String,
    val mergedIntoId: String?,  // set = re-point local refs to it
)
```

Socket (broadcast to every connected session on any catalog change):

```kotlin
/** `_class: "hobbycatalogchange"`. Client pulls /hobbies/sync when newVersion > its stored version. */
data class HobbyCatalogChange(val newVersion: Long) : SocketConnectionMessage
```

### Create hobby – `POST /hobbies/create`

```kotlin
data class HobbyCreateRequest(
    val parentId: String,        // a category with forHobbies = true ("other" is one)
    val nameEn: String,          // required, trimmed, 1..40 chars, no line breaks
    val nameDe: String? = null,  // same rules, blank = null
    val nameIt: String? = null,
    val nameDeAt: String? = null,// rejected without nameDe
)
// 200 -> HobbyResponse (+ hobbycatalogchange broadcast)
```

- Id = `ObjectId().toHexString()` (user, 2026-11-29: hybrid ids). Seed and admin-created entries use English
  slugs, since the app maps category ids to icons and the seed / migration point at known ids. Wire type is `String` for both.
- Duplicate name (case-insensitive, any of the 4 names): 200 with the existing entry, nothing created.
- Errors (400 unless noted): `Invalid category`, `Name required`, `Name too long`, `Austrian name needs a German name`,
  429 `Too many new hobbies today` (default proposal: 20 per user per day, via `LoggingService`).

### Own hobbies – `POST /hobbies/mine` (online only, full list replaces the stored one)

```kotlin
data class SetUserHobbiesRequest(val hobbies: List<UserHobby>)

/** Request and response shape of one user hobby: the stored UserHobby itself (like PersonalUserSettings). */
data class UserHobby(
    val hobbyId: String,
    val level: HobbyLevel,
    val note: String?,       // trimmed, blank = null
    val favourite: Boolean,
)
// 200 -> List<UserHobby> as stored; bumps User.updatedAt + notifyUserUpdate (own devices + counterparts)
```

- Errors (400 unless noted): `Too many hobbies` (> 120), `Too many favourites` (> 10), `Duplicate hobby`,
  `Note too long` (> 200; a note longer than 200 is accepted only when unchanged from the stored one, i.e. a
  merged note – the user only has to shorten it when they edit that note),
  409 `Catalog outdated` (unknown / deleted / merged id, or a category id → client pulls the catalog, re-points, retries).

### Hobbies on users

New field on `SimpleUserResponse`, `FriendUserResponse` and `SelfUserResponse` (`/users/sync`, `userchange` socket):

```kotlin
val hobbies: List<UserHobby>   // empty when none OR hidden by the owner's hobbyVisibility (client can't tell, on purpose)
```

Visibility rule = the profile picture rule (`ProfileVisibility.allows`): PUBLIC everyone; FRIENDS_AND_GROUPS
accepted friends + shared group; FRIENDS accepted friends; receiver of a pending request sees the sender's.
A changed `hobbyVisibility` bumps `updatedAt` (already done by `/users/settings`), so counterparts re-sync.

### User popup – `GET /hobbies/user/{id}`

Separate route instead of `/users/lookup` (that one resolves up to 100 ids for names and is cached ~1 day;
hobbies there would bloat it and go stale).

```kotlin
data class UserHobbiesResponse(
    val userId: String,
    val hobbies: List<UserHobby>,  // empty when none or hidden
)
// 404 "User not found"
```

### Friend search filter – merged into `GET /users/availableusers` (user + client, 2026-11-29)

`GET /users/availableusers?searchterm=<optional>&hobbyids=<id>&hobbyids=<id>` (repeated param, 0..20; hobbies
and/or categories, each also matching every entry below it; unknown or deleted ids are ignored). Unpaged list as
before; `NewFriendsUserResponse` gets one new field:

```kotlin
val hobbies: List<UserHobby>   // all of the user's hobbies; empty when none or hidden by their hobbyVisibility
```

- Pool as before: never self, never anyone with a friendship row (any status, so blocked never show).
- Without `hobbyids`: same results and order as before (common friends desc), now with hobbies.
- With `hobbyids`: only users with a matching hobby whose hobbyVisibility lets the viewer see them (no friendship
  row → PUBLIC or a shared group). Order: a matching starred hobby first, then common friends desc, then username.
  Level not filtered.
- Errors: `Search term too long` (as before), `Too many hobby filters`.

### Events (`POST /events/upsert`, `/events/sync`, `eventchange`)

```kotlin
// EventRequest and EventResponse: `type: EventType` removed, new:
val categoryId: String,              // category with forEvents = true
val hobbyIds: List<String> = emptyList(),         // optional, 0..10 tags, hobbies or categories with forHobbies = true
val targetLevels: List<HobbyLevel> = emptyList(),  // optional; not sent or empty = all levels (response: always the stored list)
```

- Errors: `Invalid event category`, `Too many hobby tags`, 409 `Catalog outdated` (unknown/deleted tag).
- Tags and levels are optional (user, 2026-11-29).
- Only the creator sets them (whole upsert is creator-only already). A change of any of the three counts as a content change.
- Migration (one-time, on startup, only docs that still have `type`): table from the client plan
  (BEER → `food` + tag `beer`, HORSE_RIDING → `animals` + `horse-riding`, MOVIE → `culture` + `movies`, rest 1:1),
  `targetLevels` = all, `type` unset, `updatedAt` bumped. Removed again after it ran in production.

### Hobby push (new PUBLIC event with tags, on create only – never on edit or a later switch to PUBLIC)

```kotlin
/** `_class: "hobby_event"` (FCM data / APNs payload, nulls travel as "" like every push). */
data class HobbyEventNotificationResponse(
    val eventId: String,
    val eventTitle: String,
    val creatorId: String,
    val creatorName: String,   // push keeps names (shown before any lookup)
    val hobbyId: String,       // the receiver's matching hobby (a favourite first); client shows its own localized name
    val startDate: Long,       // epoch millis
) : NotificationResponse

/** Socket twin, `_class: "hobbyevent"`: carries the event so the client stores it at once. */
data class HobbyEvent(val event: EventResponse, val hobbyId: String) : SocketConnectionMessage
```

- Receivers: users with a hobby in the tags (or below a tagged category) at one of `targetLevels`,
  `hobbyEventPush` on, not the creator, no BLOCKED row with the creator.
- Users already in the normal audience (invited + creator's friends) get only the existing `event` push, no second one.
- Delivery: `Delivery.Alert` (socket for connected devices, push for the rest). No rate or distance limit.

### Settings – `POST /users/settings` (partial, null = unchanged)

```kotlin
val hobbyVisibility: ProfileVisibility? = null,  // PUBLIC / FRIENDS_AND_GROUPS / FRIENDS
val hobbyEventPush: Boolean? = null,
```

Returned in `SelfUserResponse.settings`.

## 3. Admin page (`/chefdev/api/hobbies`, new "Hobbies" tab)

| Route | Does |
|---|---|
| `GET /hobbies` | Whole catalog as a tree, with how many users / events use each entry, creator username, missing-name filter |
| `POST /hobbies` | Create a category (with both flags) or a hobby under any entry (= split: add sub-hobbies, users keep the old one) |
| `PUT /hobbies/{id}` | Edit the 4 names, flags (categories); `forHobbies` can't be switched off while it has hobbies |
| `POST /hobbies/{id}/move` `{parentId}` | Move a hobby under another category/hobby (no cycles, categories can't move) |
| `POST /hobbies/{id}/merge` `{targetId}` | Merge hobby into hobby, see below |
| `DELETE /hobbies/{id}` | Hobby: removed from users + events, tombstone, children move to its parent. Category: 409 `Category not empty` while it has hobbies or events |

Every change: new version + `hobbycatalogchange` broadcast.

Merge source S into target T:
- User with S only: S → T in place.
- User with both: one entry at the earlier position, notes joined with `\n` (T's first), kept in full even over 200.
  Level: the higher one wins; starred if either was.
- Events: S in `hobbyIds` → T (deduped).
- S's children move to T. S becomes a tombstone (`deleted`, `mergedIntoId = T`).
- Affected users and events get `updatedAt` bumped (normal syncs pick it up).

## 4. Build steps (each: ≤ 5 files, compile, stop for review)

1. Data model: `Hobby.kt`, `UserHobby.kt`, `User.kt`, `PersonalUserSettings.kt`, `HobbyRepository.kt`.
2. Seed: `hobbies.json`, `HobbySeedService`, `HobbyLookupService`, `SyncCollection.HOBBIES`, startup hook.
3. Catalog sync + `hobbycatalogchange` socket.
4. Create hobby.
5. Own hobbies (`/hobbies/mine`) + `hobbies` on the three user responses + settings fields.
6. Popup route + hobby filter in `/users/availableusers`.
7. Events: `categoryId` / `hobbyIds` / `targetLevels`, `EventType` removed, migration.
8. Hobby push.
9. Admin API + page.
10. Extended API test (user, 2026-11-29: must prove the whole feature works before release), `api_test.py`
    + `e2e.py`, then the docker test (on your go):
    - every new route and every error reason above (limits 120 / 10 / 200 / 20 per day, `Catalog outdated`, …);
    - catalog: seed complete (16 + 107, flags, `createdBy` set), sync paging, `since` watermark, tombstones and
      `mergedIntoId`, `hobbycatalogchange` on every change, duplicate name returns the existing entry;
    - privacy: all 3 visibility values × friend / pending / group co-member / stranger on `/users/sync`,
      `userchange`, `/hobbies/user/{id}` and `/users/availableusers` (hidden users never found by hobby);
    - search (`/users/availableusers`): category expands to hobbies below, starred first, pool excludes friendship rows, no filter = old order;
    - events: `categoryId` / `hobbyIds` / `targetLevels` validation, migration of every old `EventType` value;
    - push: right receivers (level filter, setting off, creator, blocked, friends get only the `event` push),
      only on create of a PUBLIC event, `hobby_event` attempted + `hobbyevent` socket (e2e);
    - admin: translate, move (no cycles), split, merge (notes joined, higher level, star, event tags rewritten,
      `updatedAt` bumped), delete hobby (tags removed), category delete rejected while not empty;
    - old `type: 'BEER'` in the test data → `categoryId`.
11. Reply to client with the built contract (only confirms or names deviations).

## Decided (user, 2026-11-29)

1. Create with a name that already exists (case-insensitive, any of the 4 names, non-deleted entries):
   200 with the existing entry, nothing created.
2. Merge, user had both: the higher level wins (PRO > ADVANCED > BEGINNER > WANTS_TO_LEARN > INTERESTED),
   starred if either was (the star count can only drop).
3. Delete a hobby: removed from every user (note lost) and every event, tombstone for the sync, users and
   events get `updatedAt` bumped. Its children move to its parent.
4. Delete a category: rejected (409 `Category not empty`) while it has hobbies or events use it as `categoryId`.
5. Ids: hybrid. Seed + admin entries English slugs, user-created hobbies ObjectId hex strings.
6. Category flags: keep both `forHobbies` and `forEvents` (a hobby-only category later needs no app release);
   both false is rejected. Seed: party, meetup, trip `forHobbies = false`; every other category both true.
7. `createdBy` is always set. Seed entries get the first admin user in the database (`findFirstAdmin`);
   fallback (no admin, e.g. the docker test before it sets one) is the `testaccount` (`ensureTestaccount`).
   The seed is never skipped.
8. No `usageCount` in the catalog (user, 2026-11-29): the picker sorts on the client (by name, or by how many
   friends have it). No nightly usage job.