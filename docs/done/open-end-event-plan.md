# Events without an end date stay for 8 hours - Plan
Status: done, seen working in the app (user, 2027-01-01) · Date: 2026-12-20 · Release: 3.1.3 · App item: `event-6` (app's `todo/events.md`)

## Goal
An event without an end date counted as over the moment it started: it vanished from the list and the map while
people were still on their way. Now it stays until 8 hours after its start.

## Scope / non-goals
- Events with an end date: unchanged.
- The group's delete timer: unchanged (end date, or start when there is none, plus the chosen delay).
- Sign-up deadline and full events: same rules, also during the 8 hours.
- No new field, no new push type, no data migration.

## Decisions
| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| 1 | When is an event without an end date over | 8 hours after its start, server and app (first 12, changed the same day) | user | 2026-12-20 |
| 2 | Timer "1 hour": the group goes before the event is over | Accepted: the event stays, without a chat | user, via the app session | 2026-12-20 |
| 3 | Creator deletes it after the start | No "cancelled" alert and no system message, as before | user | 2026-12-20 |
| 4 | Recap: deleted after the start | Took place, as before (the 1-hour timer already deleted such events since 3.1.2) | user | 2026-12-20 |
| 5 | Leaving the group after the start | Stays "going", as before | user | 2026-12-20 |
| 6 | Group turned on in an edit although its timer is already over | Refused with 400 before anything is saved | user | 2026-12-20 |
| 7 | Same for a new event | Refused too, one check for both | the app only offers a start in the future, so it never gets there | 2026-12-20 |
| 8 | Place of someone who leaves the group after the start | Stays taken, they can join again. Before the start it gets free as before | user, after the app session found that the app counts everyone going | 2026-12-20 |

## Reuse
- `Event.hasEnded` (`events/eventmodel/Event.kt:124`) stays the one rule for "over".
- Duplicates merged: the same rule written as a query in `EventsLookupService.getActiveEvents` (`:88`) and
  `getEventsDueForSignupResolution` (`:380`) becomes one private criteria function there.
- New in `Event.kt`: the 8 hours as a constant, `endsAt()` (end date, or start + 8 hours; used by `hasEnded` and the
  alert pushes) and the old rule under its own name (end date, or start) for decisions 3 to 5.

## Design
| Place | Rule | Effect in the 8 hours |
|---|---|---|
| `getActiveEvents`: `/events/sync`, tag usage in the admin panel | over | still synced, its category can't be deleted |
| `getEventsDueForSignupResolution` | over | a deadline that is still unresolved (server was down, or set into the past by an edit) is resolved |
| `EventService` change alert (`:296`) | over | moved / new location still alerts |
| `ChatService.inviteToEvent` (`:640`) | over | the invite still alerts |
| `ChatService.deleteExpiredChats` (`:789`) | over | the event is detached instead of deleted |
| `EventService.detachEvent` cancelled alert (`:727`) | old rule | no alert (decision 3) |
| `Event.tookPlace` (recap) | old rule | counts (decision 4) |
| `ChatService` leaving / removed (`:504`) | old rule | the accept and the place stay (decisions 5 and 8) |
| `Event.placesTaken`: full, joining, access | old rule | chat members and everyone going hold a place (decision 8) |

- Alert pushes expire at `endsAt()` (`EventService.kt:303`, `:672`, `:734`). They expired at the start, so after the start a
  phone without a connection would not get them.
- Refusal (decision 6): `POST /events/upsert` with `createGroup = true` for an event without a chat, when end date (or start)
  plus `groupDeleteDelay` is not after now: 400 "The group's delete timer is already over". Also when the old chat would be
  reconnected: it would be deleted with all its messages. `NEVER` is never refused. `createGroup` on an event that has a chat
  is still ignored.

## Compatibility + migration
- App 3.1.2 shows what the sync sends, so it profits without an update. Its badge and answer wall still use the start.
- App 3.1.2 has no text of its own for the new 400.
- Server and app can go out in any order.
- Right after the update, events without an end date that started less than 8 hours ago come back with the next sync.

## Security + privacy
No new data and no new route. Who gets an event is still decided by `accessibleEvents`, only for 8 hours longer.

## Steps
1. [x] Rule, queries, alerts, leaving, refusal, unit tests - `Event.kt`, `EventsLookupService.kt`, `EventService.kt`,
   `ChatService.kt`, `RecapEventsTest.kt` - compile - risk: a place left on the wrong rule - rollback: revert the commit
2. [x] API test: every row of the table, 9 hours = gone, the refusal in the refusal matrix - `api_test.py`, `Todo.md`,
   this plan - `scripts/docker-test/run.sh`
3. [x] Contract to the app session: the rule, decisions 3 to 7, the new 400
4. [x] Decision 8 - `Event.kt`, `EventsLookupService.kt`, `EventService.kt`, `ChatService.kt`, `api_test.py` - `run.sh api`,
   then the correction to the app session

## Done criteria + verification
- `run.sh` green.
- By hand with app 3.1.2 on the test server: an event without an end date is still in the list and on the map after its start.

## Open points
None.
