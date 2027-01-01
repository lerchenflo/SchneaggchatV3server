# Event participation MAYBE - Plan
Status: done · Date: 2026-12-12

## Goal
Client 3.1.2 (answer wall) lets a user answer an event with "maybe". The server stores it as a new
participation status `MAYBE` next to `SEEN`, `ACCEPTED`, `DISMISSED`.

## Scope / non-goals
- In: new enum value, the member refusal, API test coverage, reply to the client with the contract.
- Not: reminder pushes for `MAYBE` (the client brings the invite back 2 days before the start by itself),
  a version filter or separate field for old apps, any change to `/events/join`.

## Decisions
| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| 1 | Wire format | New value `MAYBE` in `EventParticipationStatus`, same field `status` in `participations`, set via `POST /events/participation` `{eventId, status}` | Client request | 2026-12-11 |
| 2 | Who may set it | Any user who may answer the event (same `canAccessEvent` check); can switch to `ACCEPTED`/`DISMISSED` and back | Client request, user decision | 2026-12-11 |
| 3 | Counting | `MAYBE` takes no `maxUsers` place and does not add to the group chat; `/events/join` stays the accept for group events. On a full event `MAYBE` is refused like a join: 400 "Event is full" when `maxUsers` is reached and the user is not going yet (group event: group members, groupless: accepts). A going user may still switch to `MAYBE` (frees the place); a stored `MAYBE` stays when the event fills up, but its user no longer gets the event until a place is free (2026-12-19, `docs/done/full-event-hiding-plan.md`) | User decisions (full rule changed 2026-12-12) | 2026-12-12 |
| 4 | Group chat member | Can not set `MAYBE` (joined = going): 400 "You joined this event, leave the group chat first", same text as for `DISMISSED` | User decision; client reuses its handling | 2026-12-12 |
| 5 | `SEEN` after `MAYBE` | No-op, like for the other answers | User decision | 2026-12-11 |
| 6 | Reminders | Going users only (unchanged) | User decision | 2026-12-11 |
| 7 | Push on change | Same `EventChange` socket message (unchanged path) | User decision | 2026-12-11 |
| 8 | Creator | Refused: 400 "You created this event, you are always going" (changed from "like today") | No stored answer may contradict "the creator is always going"; the client never sends it | 2026-12-12 |
| 9 | Old apps | Accepted risk: apps before 3.1.2 can't read `MAYBE`, their events sync fails until they update; server live before or with 3.1.2 | User decision | 2026-12-11 |
| 10 | Admin adds a `MAYBE` user to the group | Becomes `ACCEPTED` (joined = going, everywhere) | User decision | 2026-12-12 |

## Reuse
- `EventsLookupService.upsertParticipation` (`events/EventsLookupService.kt:299`): already writes any status; `SEEN` only inserts, so it never overwrites `MAYBE`. Unchanged.
- `EventService.setParticipation` (`events/EventService.kt:694`): access check, member rules, `maxUsers` check, push. Only the member refusal grows.
- Everything that counts going users filters on `ACCEPTED` (`EventService.kt:426, 439, 491, 497, 721`), so `MAYBE` counts nowhere without changes.
- Being added to the group (`ChatService.kt:459`, `/events/join` `EventService.kt:668`) writes `ACCEPTED`, which replaces `MAYBE` (joined = going).

## Design
- `EventParticipationStatus`: `MAYBE` added with a short comment.
- `setParticipation`: creator + `MAYBE` refused; member + `DISMISSED`/`MAYBE` refused with the existing message
  (needed because a member whose entry is already `ACCEPTED` keeps the requested status); the cap check runs for
  groupless `ACCEPTED` (as before) and for every `MAYBE`, through the new private `isFullFor` (same "full" as joining).
- No DB change: entries are stored by enum name.

## Compatibility + migration
- No migration: existing entries stay valid.
- Old apps: see decision 9. Deploy the server before or together with client 3.1.2.

## Security + privacy
- No new endpoint; same token-based caller id and `canAccessEvent` check. An uninvited user gets the same 400
  "You can not access this event" for `MAYBE` (added to the API test).

## Steps
1. [x] Enum + member refusal + API test - `events/eventmodel/EventParticipation.kt`, `events/EventService.kt`,
   `scripts/docker-test/api_test.py` - check: `compileKotlin`, Docker API test (`run.sh api`) - risk: low - rollback: revert the commit.
   API test additions: a friend sets `MAYBE` (200), `SEEN` afterwards keeps `MAYBE`, back to `ACCEPTED`;
   full event (group and groupless) refuses `MAYBE`, a stored `MAYBE` stays when the event fills up, a going user may step back;
   `MAYBE` on a group event does not add to the chat, join and admin add turn it into `ACCEPTED`;
   creator, uninvited/stranger and member `MAYBE` refused (refusal matrix lines for creator, member, full).
2. [x] Reply to the client session with the contract; tick the `Todo.md` item.

## Done criteria + verification
- `compileKotlin` OK, Docker API test PASS with the new checks.
- Client session has the contract (enum value, rules, error text).

## Open points
