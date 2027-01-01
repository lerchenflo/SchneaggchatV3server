# Tag branches (sport tree) – plan

Status: built on beta 2026-12-06 (steps 1-3), contract confirmed by the client 2026-12-06. Decisions 2026-12-06 (user).
Beyond the plan: an admin merge is refused with the same "Too deep" message when the source's sub-tags would end up too deep.
Context: `docs/done/TAGS_SERVER_PLAN.md` (catalog, groups, rules). The catalog is not on production yet (ships with 3.1.0).

## 1. Decisions (user, 2026-12-06)

| # | Decision |
|---|---|
| B1 | **At most one sub-level**: group → branch → tag. A branch is an entry directly below a group that has entries below it. Nothing deeper (today the server allows 20 levels). |
| B2 | Branches only where a group gets big (more than about 12 tags). Today only **Sport**; every other group stays flat. |
| B3 | **Sport layout** below. Wintersport stops being a group, Outdoor keeps only nature things. |
| B4 | **Branches are pickable** like every tag: on a profile ("anything winter") and as an event tag; an event tag on a branch matches every tag below it (existing subtree rule, no new server rule). |
| B5 | Events: Wintersport is no event category any more; such events use category Sport + tag Wintersport. |
| B6 | **Seed only**, no startup code: the debug server's catalog is reset (section 4). |
| B7 | The client designs the picker; the server only sends the catalog as today. User ideas for the client (mock-up by the client agent later): (a) the scrollable group bar as today, and in a group with branches a second bar below it to pick the branch; or, preferred, (b) big buttons on the screen (about 3 per row) for the branches of the open group, then its tags. |

## 2. Starting layout

```
Sport (group)
├─ Ballsport            ball-sports        Fußball, Basketball, Volleyball, Handball, Tennis, Tischtennis
├─ Wintersport          winter-sports      Skifahren, Snowboarden, Skitouren, Langlaufen, Eislaufen, Rodeln, Eishockey
├─ Wassersport          water-sports       Schwimmen, Segeln, Tauchen, Stand-up-Paddeln
├─ Bergsport            mountain-sports    Klettern, Bouldern, Mountainbiken, Paragleiten
└─ Fitness & Ausdauer   fitness-endurance  Laufen, Fitness, Yoga, Rennradfahren, Kampfsport
Outdoor & Natur (group): Wandern, Camping, Fischen, Jagen, Gärtnern
All other groups unchanged and flat.
```

New branch names (Vori falls back to German):

| id | en | de | it |
|---|---|---|---|
| `ball-sports` | Ball sports | Ballsport | Sport con la palla |
| `winter-sports` | Winter sports | Wintersport | Sport invernali (unchanged, the former group, same id) |
| `water-sports` | Water sports | Wassersport | Sport acquatici |
| `mountain-sports` | Mountain sports | Bergsport | Sport di montagna |
| `fitness-endurance` | Fitness & endurance | Fitness & Ausdauer | Fitness e resistenza |

Counts: 19 groups (was 20), 140 tags (was 135: 4 new branches + `winter-sports` now a tag), 159 entries.

### Update 2026-12-07 (user): the seed was reworked

`seed/tags.json` is the current list (edit it with `scripts/tag_seed_editor.py`); the layout above is the start of 2026-12-06. Counts now: 20 groups, 156 tags, 176 entries. Every entry has its Vori name (`nameDeAt`); a name added to the seed later is filled in on stored entries at the next start, unless an admin renamed the entry.

- B2 is relaxed: a branch also where a tag is the parent of its neighbours. New branches: `cycling` (sport), `motorcycling` (motor), `making-music` (music), `trades` (work).
- Groups: `games-tech` split into `games` and `tech`; new `media` (movies, series, anime, reading, from `culture`); `party` is a profile group with tags now, still an event type; `meetup` removed. `trip` is the only event-only group.
- Tags: `painting` merged into `drawing`, `fitness` renamed to `strength-training`, `dancing` moved to `music`, `theatre` to `culture`, `partying` to `party`.
- Gender has a third value: `non-binary` Non-binary / Divers / Non binario, Vori "Irgendwas dazwüscha".
- Old event types: GAMING → `games`, MOVIE → `media` + `movies`, MEETUP → `other`.

## 3. Server changes

1. `seed/tags.json`: the layout above. `winter-sports` keeps its id, gets `parentId: "sport"` and no `group`; the moved tags get their branch as `parentId`.
2. Depth rule (B1), one helper in `TagCatalog` (`depthOf(id)`: group 0, branch 1, tag 2):
   - Users (`POST /tags/create`): parent is a profile group with `userCreatable`, **or a branch** of such a group (an entry with children); never a leaf tag. Else 400 "Tags can't be created here" (as today).
   - Admin create / move (`AdminTagService`): parent depth 0 or 1, and an entry with children can only move directly below a group. Else 400 "Too deep: one sub-level at most".
   - Seed: entries deeper than 2 are skipped and logged, like other invalid seeds.
3. No wire change: same `/tags/sync` rows. A client tells a branch by "parent is a group and it has children".
4. `api_test.py`: counts, branch picks (profile + event tag matches below), refusals for too deep (user create below a leaf, admin create / move below depth 2). `TagCatalog` unit test for the depth helper.
5. Docs: `TAGS_SERVER_PLAN.md` seed list, README tag section.

## 4. Debug server reset (B6, before the deploy)

Production has no catalog, so nothing to migrate there. On the debug server, one of:
- whole database dropped (simplest), or
- `tags` dropped (re-seeded at start), every user's `tags` emptied and `settings.tagVisibility.winter-sports` removed, events with `categoryId: "winter-sports"` set to `sport` (or deleted).

## 5. Client proposal (labels, to send after review)

- Catalog: same rows. `winter-sports` changes from a group to a tag below `sport`; event categories lose Wintersport.
- Branch = entry whose parent is a group and that has children. Picker (user ideas, B7): a second bar below the group bar for the branches, or preferred big branch buttons (about 3 per row), then the branch's tags; a way to pick the branch itself ("all of Wintersport"). The client makes a mock-up first.
- A picked branch is a normal user tag: profiles and badges show its own name ("Wintersport"); an event tagged with it reaches users with any tag below it.
- Search already matches a tag by the name of an entry above it ("Wintersport" finds Skifahren); suggested: show where a hit sits ("Skifahren · Wintersport").
- "Add X" inside a branch section sends `parentId` = the branch; directly in a flat group the group, as today. A leaf tag is never a parent (400).
- Fallbacks unchanged: Vori → German → English, Italian → English.
