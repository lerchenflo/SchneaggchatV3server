# Tags (unified "Über mich") – server plan

Status: built on beta 2026-12-03 (steps 1-8, review cleanup with `TagCatalog`), docker test green (unit, e2e 17/17, API 0 problems, 136 routes). Plan approved by the user 2026-12-03 (search entry-level, gender PUBLIC, expired looking-for hidden + renewable), contract agreed by the client and the user (seed names reviewed).
Live with 3.1.0. Changed 2026-12-08 (user): gender and looking-for default to FRIENDS_AND_GROUPS; `TagSeedService.limitDefaultVisibility` changes the stored groups once, and users who already had such tags without an own choice get PUBLIC as their own choice.
Builds on the hobbies feature (`docs/done/HOBBIES_SERVER_PLAN.md`, on beta, never released).
Flow: user reviews this plan + DTOs → contract proposal to the client → client "agreed" → build in steps.

Hard cut: nothing is released, old clients are force-updated. Collection `hobbies` becomes `tags`
(fresh, seeded on start; old test data in `hobbies` and `users.hobbies` is dropped/ignored).

## 0. Rename (hobby → tag everywhere)

| Was | Becomes |
|---|---|
| package `hobbies/`, `Hobby*` classes | `tags/`, `Tag*` (`TagService`, `TagLookupService`, `TagSeedService`, `TagController`, `TagRepository`) |
| collection `hobbies`, `SyncCollection.HOBBIES` | `tags`, `SyncCollection.TAGS` |
| `seed/hobbies.json` | `seed/tags.json` |
| `/hobbies/sync`, `/hobbies/create`, `/hobbies/user/{id}`, `/hobbies/mine` | `/tags/sync`, `/tags/create`, `/tags/user/{id}`, `/tags/mine` |
| `User.hobbies`, row field `hobbies` | `tags` |
| `HobbyLevel` | `TagLevel` (same names on wire + DB, `rank` inside: PRO 5 … INTERESTED 1, used for compare/sort instead of ordinal) |
| event `hobbyIds` | `tagIds` (`categoryId`, `targetLevels` unchanged) |
| setting `hobbyEventPush` | `tagEventPush` |
| setting `hobbyVisibility` | `tagVisibility` (map per group, see 3) |
| socket `hobbycatalogchange`, `hobbyevent` | `tagcatalogchange`, `tagevent` (field `hobbyId` → `tagId`) |
| push `_class` `hobby_event` | `tag_event` (field `hobbyId` → `tagId`) |
| query `hobbyids` on `/users/availableusers` | `tagids` |
| admin `/chefdev/api/hobbies/**`, tab "Hobbys" | `/chefdev/api/tags/**`, tab "Tags" |
| error texts "hobby"/"category" | "tag"/"group" |

## 1. Catalog: groups with rules

Group = today's category (entry with `parentId` null). Its rules are catalog data:

```kotlin
@TypeAlias("tag")
@Document("tags")
data class Tag(
    @MongoId(FieldType.STRING) val id: String,  // slug (seed/admin) or ObjectId hex (user-created)
    val parentId: String?,                       // null = group
    val nameEn: String, val nameDe: String?, val nameIt: String?, val nameDeAt: String?,
    val group: TagGroupRules?,                   // groups only, null on tags
    val version: Long,
    val deleted: Boolean = false,
    val mergedIntoId: String? = null,
    val createdBy: ObjectId, val createdAt: Instant, val updatedAt: Instant,
)

data class TagGroupRules(
    val kind: TagGroupKind,                     // decides server behaviour (partner, links, expiry)
    val selection: TagSelection,                // ONE: at most one tag of this group per user
    val levels: Boolean,                        // true: level required, false: level must be null
    val userCreatable: Boolean,                 // users may "Add X" in this group
    val defaultVisibility: ProfileVisibility,   // used while the user has no own setting for the group
    val forProfile: Boolean,                    // was forHobbies: shown on "Über mich"
    val forEvents: Boolean,                     // event category + event tags from this group
)
enum class TagGroupKind { NORMAL, RELATIONSHIP, LOOKING_FOR, GENDER }
enum class TagSelection { ONE, MANY }
```

Fixed by kind (seed + admin enforce it): RELATIONSHIP, LOOKING_FOR and GENDER are `selection` as below,
`levels` false, `userCreatable` false, `forEvents` false, entries only directly below the group (no depth).
Normal groups nest at most one level: group → branch → tag (2026-12-06, `docs/done/TAG_BRANCHES_PLAN.md`).

| Group (id) | kind | selection | levels | userCreatable | defaultVisibility | forProfile | forEvents |
|---|---|---|---|---|---|---|---|
| 12 hobby groups (sport … work; `winter-sports` is a Sport branch since 2026-12-06) | NORMAL | MANY | on | yes | PUBLIC | yes | yes |
| trip (event-only; until 2026-12-07 also party and meetup) | NORMAL | MANY | on | no | PUBLIC | no | yes |
| `languages` (new) | NORMAL | MANY | on | yes | PUBLIC | yes | yes |
| `relationship` (new) | RELATIONSHIP | ONE | off | no | FRIENDS | yes | no |
| `looking-for` (new) | LOOKING_FOR | MANY | off | no | FRIENDS_AND_GROUPS (PUBLIC until 2026-12-08) | yes | no |
| `gender` (new) | GENDER | ONE | off | no | FRIENDS_AND_GROUPS (PUBLIC until 2026-12-08) | yes | no |

The hobby `languages` (below culture) leaves the seed; the id becomes the new group.
Levels (client follow-up 2026-12-03): one shared scale for all groups (`TagLevel`, no per-group texts or subsets).
A group has levels (one required on every tag) or none (tags carry `level` null, event `targetLevels` never apply).
Which seed groups get levels off is open (food likes for sure); all NORMAL groups start with levels on, food included,
and the admin can switch `levels` per NORMAL group.

### Wire (`GET /tags/sync`, unchanged paging/tombstones)

```kotlin
data class TagSyncResponse(val updatedEntries: List<TagResponse>, val deletedEntries: List<DeletedTagResponse>,
                           val newVersion: Long, val moreEntries: Boolean)
data class TagResponse(
    val id: String, val parentId: String?,
    val nameEn: String, val nameDe: String?, val nameIt: String?, val nameDeAt: String?,
    val group: TagGroupRules?,                  // groups only (same fields as above, enums as strings)
)
data class DeletedTagResponse(val id: String, val mergedIntoId: String?)
```

### Seed proposal for the new groups (en / de / it, Vori from the client)

- `languages` Languages / Sprachen / Lingue (user review: most spoken EU languages + Latin + dialect, users create the rest):
  `english` English/Englisch/Inglese, `german` German/Deutsch/Tedesco, `french` French/Französisch/Francese,
  `italian` Italian/Italienisch/Italiano, `spanish` Spanish/Spanisch/Spagnolo, `polish` Polish/Polnisch/Polacco,
  `romanian` Romanian/Rumänisch/Rumeno, `dutch` Dutch/Niederländisch/Olandese, `portuguese` Portuguese/Portugiesisch/Portoghese,
  `latin` Latin/Latein/Latino, `vorarlbergerisch` Vorarlberg dialect/Vorarlbergerisch/Dialetto del Vorarlberg
- `relationship` Relationship / Beziehung / Relazione: `single` Single/Single/Single,
  `in-relationship` In a relationship/Vergeben/Impegnato/a, `married` Married/Verheiratet/Sposato/a,
  `complicated` It's complicated/Kompliziert/È complicato
- `looking-for` Looking for / Ich suche / Cerco: `new-friends` New friends/Neue Freunde/Nuovi amici,
  `sports-partner` Sports partner/Sportpartner/Compagni di sport, `party-people` People to party with/Leute zum Feiern/Gente per fare festa,
  `carpool` Carpool/Fahrgemeinschaft/Carpooling, `travel-buddy` Travel buddy/Reisebegleitung/Compagni di viaggio,
  `language-exchange` Language exchange/Sprachtandem/Tandem linguistico, `study-group` Study group/Lerngruppe/Gruppo di studio,
  `band-members` Band members/Bandmitglieder/Membri per una band, `gaming-buddies` Gaming buddies/Mitspieler/Compagni di gioco
- `partner` Partner/Partner*in/Partner and `date` Date/Date/Date in `looking-for` (user 2026-12-06, via the client session; first as an own group `love` with FRIENDS default on 2026-12-05, dropped again: the entries share the looking-for visibility. `TagSeedService` moves them and tombstones a stored `love` group at startup, and removes `settings.tagVisibility.love`)
- `gender` Gender / Geschlecht / Genere: `male` Male/Männlich/Maschile, `female` Female/Weiblich/Femminile, `non-binary` Non-binary/Divers/Non binario (2026-12-07)
- `sport` gets 5 branches (2026-12-06, `docs/done/TAG_BRANCHES_PLAN.md`): `ball-sports`, `winter-sports` (the former group),
  `water-sports`, `mountain-sports`, `fitness-endurance`; `outdoor` keeps the nature tags. Seed: 19 groups, 140 tags, 159 entries (reworked 2026-12-07, see `docs/done/TAG_BRANCHES_PLAN.md`).

## 2. User tags

Stored in `User.tags` (index `tags.tagId` + `tags.linkedTagIds`).

```kotlin
data class UserTag(
    val tagId: String,
    val level: TagLevel? = null,                // required in a group with levels, else null
    val note: String? = null,                   // ≤200, every kind except GENDER
    val favourite: Boolean = false,             // NORMAL groups only, ≤10
    val partnerId: ObjectId? = null,            // RELATIONSHIP only, a friend when saved, not the user
    val linkedTagIds: List<String> = emptyList(), // LOOKING_FOR only, ≤5, from NORMAL or GENDER groups
    val expiresAt: Instant? = null,             // LOOKING_FOR only, set by the server
)
```

### `POST /tags/mine` (whole list, replaced wholesale)

```kotlin
data class SetUserTagsRequest(val tags: List<UserTagRequest>)
data class UserTagRequest(
    val tagId: String,
    val level: TagLevel? = null,
    val note: String? = null,
    val favourite: Boolean = false,
    val partnerId: String? = null,
    val linkedTagIds: List<String> = emptyList(),
    val renew: Boolean = false,                 // LOOKING_FOR: start a new 30 days
)
// reply: List<UserTagResponse> (own view, see below)
```

Checks (400 unless noted): ≤120 tags, no duplicate tagId, ≤10 favourites; unknown/deleted tag, a group id itself or
a tag outside a `forProfile` group → 409 "Catalog outdated"; `selection` ONE with two tags → "Only one tag allowed in group";
level missing in a levels group / level set in a no-levels group → "Invalid level"; favourite outside NORMAL → "Invalid favourite";
note on GENDER, note >200 (unless unchanged) → "Invalid note"; `partnerId` outside RELATIONSHIP, own id, bad hex → "Invalid partner",
not an accepted friend (only checked when changed) → 409 "Partner must be a friend"; `linkedTagIds` outside LOOKING_FOR, >5, duplicates,
a group id or a tag of RELATIONSHIP/LOOKING_FOR → "Invalid linked tag", unknown/deleted → 409 "Catalog outdated".

Expiry (server time decides): `expiresAt` = now + 30 days when the entry is new (tagId not stored yet; a stored expired
entry counts as stored) or `renew` is true; otherwise the stored `expiresAt` is kept. So an offline client that sends an
old list back never revives an expired entry; only an explicit renew or remove + add does.

### Response shape (rows, popup, search results)

```kotlin
data class UserTagResponse(
    val tagId: String,
    val level: TagLevel?,
    val note: String?,
    val favourite: Boolean,
    val partnerId: String?,                     // others: only when the link is mutual
    val linkedTagIds: List<String>,
    val expiresAt: Long?,                       // epoch millis, LOOKING_FOR only
)
data class UserTagsResponse(val userId: String, val tags: List<UserTagResponse>)  // GET /tags/user/{id}
```

What a viewer gets of user A's tags (self row: everything, expired entries and own `partnerId` included):
- only groups A shows to the viewer (`tagVisibility[group] ?: group.defaultVisibility`, same rule as today:
  PUBLIC / FRIENDS_AND_GROUPS / FRIENDS, pending receiver sees the sender's);
- no expired LOOKING_FOR entries; the owner keeps them, marked by a past `expiresAt`, to renew or remove (clients also hide an entry locally once its `expiresAt` passes, no socket at expiry);
- `partnerId` only when A's relationship tag names B and B's names A; one-sided: null.

## 3. Privacy setting per group

`PersonalUserSettings.tagVisibility: Map<String, ProfileVisibility> = emptyMap()` (only the user's own choices;
missing group = group default). Settings request: `tagVisibility: Map<String, ProfileVisibility>?`, replaced wholesale
like `pinnedChats`, null = unchanged; a key that is not a live group → 400 "Invalid tag group". Self row settings carry the
map. A change sends the usual user update so other devices get the new rows.

## 4. Partner link lifecycle

- Saved only towards an accepted friend. Unfriend, block (either side) and account deletion clear the `partnerId`
  that points at the other user on both sides (updatedAt bump + user update), so the shown link breaks and a re-friend
  does not bring it back silently.
- When A sets, changes or clears a partner and that changes whether a link is mutual, B's row is bumped and sent too
  (others' cached B row shows/hides the partner).

## 5. Friend search `GET /users/availableusers?searchterm=&tagids=…`

Filter ids expand to their subtree (a group or parent tag matches everything below), ≤20 ids, no paging (as today).
Decided (user 2026-12-03): ids of different groups combine with AND, ids of the same group with OR.
A user matches when either their own visible tags cover every filter group, or one of their non-expired, visible
LOOKING_FOR entries covers them (the entry tag plus its linked tags), e.g. "Skifahren AND Autos" finds
somebody with both tags and a "Sportpartner · Skifahren, Autos" entry, but not "skis" + an unrelated entry "Neue Freunde · Autos".
Decided (user 2026-12-11): a GENDER filter is covered only by the user's own visible gender tag, never by a gender linked
to an entry. "Date AND Weiblich" finds a woman with a "Date" entry, not a man with "Date · Weiblich".
A group hidden from the viewer never matches. Sort unchanged (favourite match first, common friends, username).

## 6. Create, events, push, admin

- `POST /tags/create` (`TagCreateRequest(parentId, nameEn, nameDe?, nameIt?, nameDeAt?)`): parent's group must be
  `forProfile` and `userCreatable`, else 400 "Tags can't be created here". Duplicate name → the existing tag (unchanged).
- Events: `categoryId` must be a group with `forEvents`; `tagIds` (≤10) must be tags of `forEvents` groups (never relationship,
  looking for, gender). Push `tag_event` unchanged otherwise; a tag of a no-levels group matches every target level.
  LOOKING_FOR links do not trigger the push.
- Admin: new groups are NORMAL with all rules chosen at creation; `kind` and `selection` never change afterwards
  (stored user tags depend on them); names, `levels` (NORMAL only), `userCreatable`, `defaultVisibility`, `forProfile`,
  `forEvents` stay editable (`forEvents` stays off for fixed kinds). Levels off → every user's level in that group is
  removed; levels on → users' tags there get INTERESTED (lowest, the client may ask the user to pick); affected users
  get updatedAt bumped so the next sync carries it, the catalog change is broadcast as usual. Gender group and its entries: names only (no add, move, merge, delete).
  Relationship / looking-for: entries can be added, renamed, merged, deleted, but stay directly below their group.
  Move and merge only between groups of the same kind and levels rule (else 409 "Groups not compatible").
  Merge/delete also rewrite LOOKING_FOR `linkedTagIds` (merge → target, deduplicated; delete → dropped), like event tags.

Server decided (review): favourite only in NORMAL groups; notes everywhere except GENDER; limits unchanged
(120 / 10 / 200 / 10 event tags, 5 links per looking-for entry); a group default change by the admin is not pushed to
cached rows (rare, next sync of the row).

## Built differently from the proposal

- Too many event tags: 400 "Too many event tags" (proposal: "Too many tags").
- An event tag may also be a whole group that is on the profile and has `forEvents` (matches every tag below it, as before).
- Admin: a new group sends all its rules as `group`; edits send the full `group` too (kind and selection unchanged).
- Shared code: `tags/TagCatalog.kt` (live snapshot: `groupOf`, `profileGroupOf`, `subtreeIds`, `children`) is the only place
  that walks the tree; `TagService.cleanNames` cleans names for users, the admin page and the seed.

## 7. Steps (≤5 files each unless noted)

1. Rename hobby → tag (mechanical, ~30 files in one go like the ProfileVisibility rename).
2. Group rules model + seed (rules, 4 new groups, `languages` hobby out) + seed validation.
3. `UserTag` fields + `/tags/mine` validation, expiry/renew.
4. Per-group visibility + partner/expiry filtering on every way out (rows, userchange, popup).
5. Partner cleanup on unfriend / block / account deletion, mutual-change bump.
6. Friend search (groups AND, OR inside, looking-for entries).
7. Create rule, event tags/push rules, admin service rules + link rewrite.
8. Admin tab UI ("Tags", group rules).
9. Extended `api_test.py` + full docker run.
10. Contract as built to the client.
