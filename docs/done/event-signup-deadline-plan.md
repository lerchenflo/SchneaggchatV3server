# Event sign-up deadline (Anmeldeschluss) - Plan
Status: done · Date: 2026-12-12

## Goal
The host can close sign-up for an event before it starts. After the deadline only the creator and
the going users (ACCEPTED) can access the event; MAYBEs are resolved at the deadline. Requested by the
client session for 3.1.2 (client plan `SchneaggchatV3/plans/event-signup-deadline-plan.md`).

## Scope / non-goals
- In: field, access rule, refusals, resolution job, 1-day reminder push, resolution alert push.
- Not now: new push types, push compatibility with apps before 3.1.2, waiting list, host nudge.

## Decisions
| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| 1 | Field | `signupDeadline` (epoch millis, null = none) in event response + upsert request; `closeDate` stays the end | client, user | 2026-12-12 |
| 2 | Allowed values | Before the start, else 400; host may set, move, remove it any time, also into the past (= close now) | user | 2026-12-12 |
| 3 | Field missing in upsert | Same as null: no deadline. An edit in an app before 3.1.2 removes it (hard cut; replaces the client's "missing = keep") | user | 2026-12-12 |
| 4 | Access after deadline | Creator + ACCEPTED only, every visibility | client, user | 2026-12-12 |
| 5 | Refused after deadline | join, ACCEPTED, MAYBE: 400 "Sign-up is closed"; DISMISSED and SEEN stay. Changed 2026-12-19: without access after the answer the reply is 204 without the event, and a member's invite is refused too (`docs/done/full-event-hiding-plan.md`) | client, user | 2026-12-12 |
| 6 | Resolution | ACCEPTED stay; MAYBEs (earliest `updatedAt` first) become ACCEPTED until full (same rule as "Event is full"), group event: added to the chat; rest of MAYBEs + invitees with no entry or SEEN become DISMISSED | client, user | 2026-12-12 |
| 7 | Deadline moved later after it passed | Re-opens with the normal rules; resolved answers stay; resolution and 1-day push run again for the new deadline | client, user | 2026-12-12 |
| 8 | Admin adds someone to the event's group chat after the deadline | Allowed: becomes ACCEPTED, gets access | user | 2026-12-12 |
| 9 | 1-day push recipients | Invitees with no entry or SEEN, plus every MAYBE user (invited or not); none if the deadline is set less than a day ahead | user | 2026-12-12 |
| 10 | Pushes | Reuse: reminder push/socket + `signupDeadline`; change alert push/socket + kinds `SIGNED_UP` / `NOT_SIGNED_UP`. No compatibility for old apps | client, user | 2026-12-12 |
| 11 | Resolution timing | Scheduled job every 60 s (like reminders): up to ~1 min after the deadline; refusals are exact | design | 2026-12-12 |
| 12 | EventChange audience | Filtered by the access rule; on an edit: whoever could access before or after the save (so a deadline moved into the past reaches the devices that must hide it). Changed 2026-12-19: who has no access gets `deleted = true` with only the event's id, never the event (`docs/done/full-event-hiding-plan.md`) | privacy | 2026-12-12 |
| 13 | MAYBE users between the deadline and the resolution (up to ~1 min) | Keep access (sync, event fetch); join stays refused | client, user: no vanish-and-return | 2026-12-12 |
| 14 | Deadline moved after the 1-day push went out, now less than a day ahead | No new push (same rule as a deadline set less than a day ahead); the app shows the new time through the event update | user | 2026-12-12 |

## Reuse
- `EventReminderScheduler` (60 s job) calls the new resolution and the deadline reminder.
- `EventsLookupService.claimReminders` pattern: atomic claim keyed by the deadline value.
- `isFullFor` / `chatService.addMember(maxMembers)` for "full"; `upsertParticipation` for the answers.
- `notifyEventReminder`, `notifyEventChangeAlert` (actor = creator), `GROUP_MEMBER_JOINED_EVENT` system message.

## Design
- `Event`: `signupDeadline: Instant?`, internal `signupResolvedFor: Instant?`, `signupReminderSentFor: Instant?`
  (the deadline value they were done for; a moved deadline makes them stale). `Event.isSignupClosed(now)`.
- Request: `signupDeadline: Long? = null` (null or missing = none).
- Response: `signupDeadline: Long?`.
- Access: `canAccessEvent` = normal rule, and once closed only creator + ACCEPTED. join / ACCEPTED / MAYBE by a
  user with normal access but not going: "Sign-up is closed"; without normal access: the existing access error.
  Unresolved MAYBEs (`signupResolvedFor` != deadline) keep access until the resolution (decision 13, step 3).
- Validation on every save: deadline >= start → 400 "Sign-up deadline must be before the start" (so moving
  the start before the deadline is refused too). Deadline change: group system message EVENT_CHANGED, no alert push.
- Resolution (per due event, claimed atomically): convert MAYBEs in order (group event: `addMember`, full →
  DISMISSED; groupless: ACCEPTED count < maxUsers), dismiss invitees with no entry/SEEN, bump `updatedAt`,
  one EventChange, alerts `SIGNED_UP` / `NOT_SIGNED_UP` (TTL until the end). Crash after the claim leaves
  the rest MAYBE (logged), accepted.
- 1-day push: due at deadline - 1 day, claimed atomically; deadline saved less than a day ahead = marked done.
  Reminder push + socket get `signupDeadline` (null on start reminders), `leadMinutes` 1440, no chat message.

## Compatibility + migration
- No migration: missing field = no deadline. Old apps remove the deadline on edit (decision 3), can't read the
  new push kinds (accepted). Server goes live with or before 3.1.2.

## Security + privacy
- Access enforced in `canAccessEvent` (sync, every event route) and in the EventChange audience (decision 12).

## Steps
1. [x] Field stored + validation + keep-when-missing - `Event.kt`, `EventCreateRequest.kt`, `EventService.kt`,
   `EventsLookupService.kt` (`updateContent`) - compileKotlin.
2. [x] Response field + access rule + "Sign-up is closed" - `EventResponse.kt`, `EventMapper.kt`, `Event.kt`
   (`isSignupClosed`, `isGoing`), `EventService.kt`, `api_test.py` (steps 1+2, refusal matrix) - compileKotlin + Docker API test.
3. [x] Resolution job + alert kinds + MAYBE access window (decision 13) - `Event.kt` (markers), `EventsLookupService.kt`,
   `EventService.kt`, `EventReminderScheduler.kt`, `EventChangeKind.kt` - compileKotlin.
4. [x] EventChange audience (decision 12) + test for step 3 + scheduler pool test - `NotificationService.kt` (also the
   invite push's copy of the audience rule), `EventService.kt`, `api_test.py` (deadline ~30 s ahead, checked at the end;
   test socket answers pings), `SchedulingPoolTest.kt` - compileKotlin + run.sh unit + Docker API test.
5. [x] 1-day reminder push - `NotificationService.kt`, `NotificationResponse.kt`, `SocketConnectionMessage.kt`,
   `EventService.kt`, `EventsLookupService.kt` - compileKotlin.
6. [x] Test for step 5 + reply to client - `api_test.py` (deadline 1 day + ~20 s ahead) - Docker API test.

## Done criteria + verification
- Docker API test PASS with: validation refusals, keep-when-missing, access + sync removal after the
  deadline, refusals, resolution order and cap (group + groupless), admin add after deadline, re-open,
  1-day push sent once to the right users. Device test by the client.

## Open points
- Client confirmed the contract (2026-12-12).
