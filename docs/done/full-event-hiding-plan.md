# Full and closed events only for people going - Plan
Status: done, seen working in the app (user, 2027-01-01) · Date: 2026-12-19 · Release: 3.1.2

## Goal
Nobody who can't join an event any more sees its place, date and participants, so nobody shows up without
a place. After the sign-up deadline this already works (`docs/done/event-signup-deadline-plan.md`), with three gaps.
A full event (max users reached) is still handed out to everyone.

## How it was before
- `EventsLookupService.canAccess`: visibility, and after the deadline only creator, going, and Maybes until resolved.
- Full: only join, ACCEPTED and MAYBE are refused ("Event is full", `EventService.isFullFor`). Sync and live updates ignore it.
- Gaps after the deadline: a member's invite sends event + push (`ChatService.inviteToEvent`); SEEN / DISMISSED
  are answered with the whole event (`EventService.setParticipation`); a new public event with a past deadline
  still sends the public push (`EventService.sendPublicEventPush`).

## Scope / non-goals
- In: access rule, sync, live updates, pushes, invites, the reply to an answer.
- Not now: waiting list, "a place is free" push, live removal for strangers, hiding an event from people going.

## Decisions
| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| 1 | Full event, people not going | Hidden completely, like after the deadline | user | 2026-12-19 |
| 2 | Maybes on a full event | Hidden too; their Maybe stays stored | user | 2026-12-19 |
| 3 | A place gets free | Event comes back without a notification | user | 2026-12-19 |
| 4 | The three gaps of closed events | Closed, with the same checks for full events | user | 2026-12-19 |
| 5 | Strangers with a public event on the device | Lose it at their next sync, no live message (friends and invited: live) | user | 2026-12-19 |
| 6 | Member invites a friend into a full / closed event | Refused: 400 "Event is full" / "Sign-up is closed". Admin add after the deadline stays allowed | user | 2026-12-19 |
| 7 | SEEN / DISMISSED by someone without access | Saved, reply without the event (changes decision 5 of the deadline plan) | user | 2026-12-19 |
| 8 | Release | 3.1.2 | user | 2026-12-19 |
| 9 | What "full" counts | Same as joining: group event = chat members, groupless = ACCEPTED. One function for all | a second count could hide an event that can still be joined | 2026-12-19 |
| 10 | Change, cancel and sign-up reminder pushes | Only to people who have access | follows from 4 | 2026-12-19 |
| 11 | Accept on a full event with a group, without joining (only by a hand-made request) | Refused: 400 "Event is full", unless the person holds a place. It was saved and brought the hidden event back | user | 2026-12-20 |

## Reuse
- `isFullFor` moves from `EventService` to `EventsLookupService`: one "full" for join answers, sync and pushes.
- `ChatLookupService.getMembersOfChats`: one query for all capped group events of a sync.
- `eventAudience` in `NotificationService` is a second copy of the access rule on `EventResponse`: removed, it uses
  `EventsLookupService` with the `Event`.
- The app already deletes an event on `eventchange` with `deleted = true`, without a notification.

## Design
- **Access** = visibility AND (creator, ACCEPTED or member of the event's chat, OR (not closed AND not full)).
  The Maybes' minute between deadline and resolution stays as it is, unless the event is full.
- **Sync**: no new fields. No access = id in `deletedEvents`. A device without the event gets it again by itself.
- **Live update** (`notifyEventUpdate`, takes the `Event`): friends + invited are split. With access: the event
  as today. Without: `eventchange` with `deleted = true` and an event that holds only its id (all else empty).
  Also for someone an edit takes off the invite list, and for a deleted event.
  Sent on every change of a full or closed event, so no before/after comparison is needed.
- **Leaving an event chat**: the update goes out after the member is removed, else the event still counts as full.
- **Invite**: no-ops first (creator, already invited, member), then the two refusals.
- **Reply to `/events/participation`**: 200 with the event if the user has access after the answer, else 204 without a body.
- **New event that is full or closed at once** (`maxUsers` 1, past deadline): no public push, only the creator sees it.

## Edge cases
- Max users lowered to or below the going count: full, hidden. Raised: back for friends and invited people live.
- Two joins at once: unchanged, checked under the chat's lock.
- Someone going deletes their account: the place is only free after the update went out, so others get the event at their next sync.
- A waiting offline join on an event that filled up: "Event is full" as today, the app shows the stored title.

## Compatibility + migration
- No migration, no new fields.
- 204 on `/events/participation` is new. Apps up to 3.1.1 count it as an unclear error (10 tries, then a message):
  accepted, forced update to 3.1.2. Goes into "What breaks" in `Todo.md`.

## Security + privacy
- The rule is enforced on the server (sync, socket, push, replies); the app only follows.
- Refusals contain the reason, never event data.

## Steps
1. [x] Access rule + sync - `Event.kt`, `EventsLookupService.kt`, `EventService.kt`, `api_test.py` - compileKotlin.
2. [x] Live updates (split, empty event, order on leave) - `EventsLookupService.kt`, `NotificationService.kt`, `EventMapper.kt`,
   `EventService.kt`, `ChatService.kt` - compileKotlin.
3. [x] Invites, public push, alerts, reminder + tests of steps 2 and 3 - `ChatService.kt`, `EventService.kt`, `api_test.py`
   (refusal matrix) - Docker API test.
4. [x] Reply without event - `EventsController.kt`, `EventService.kt`, `api_test.py` - compileKotlin.
5. [x] `Todo.md`, notes in the two older event plans, full Docker test, contract to the app session.

Rollback: every step is its own commit, no stored data changes.

## Done criteria + verification
- API test: full group and groupless event gone from sync for invited, Maybe, friend and stranger; creator, going and
  chat members keep it; back after leave, admin removal, step out and a higher limit; live removal holds no event data;
  invites refused; no push for full / closed events; 204 without a body.
- Two devices with the new app: event fills up, disappears on the other phone, comes back when a place is free.

## Open points
- None. App session confirmed 204 on 2026-12-19 (built in the app for 3.1.2; 3.1.1 shows an error in that rare case,
  accepted by the user). The removed event of `eventchange` stays decodable: every field there, valid enum values.
