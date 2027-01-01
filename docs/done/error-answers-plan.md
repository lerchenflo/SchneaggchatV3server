# Error answers - Plan
Status: done · Date: 2026-12-24

## Goal
The server only explains a refusal when the user ran into a real situation ("Event is full"). Everything malformed or technical answers with the status code and an empty body; the reason goes to the logs only. Source: user 2026-12-24 (security review, R-M1).

Limit of this: the GitHub repository is public, so routes and fields can still be read there.

## Scope / non-goals
- In: every answer of `GlobalExceptionHandler` and Spring's own `/error` answer.
- Out: status codes (none changes), live game frames on `/gamews` (own error codes for the player), the rate limit JSON (`retryAfterSeconds`, the app reads it), app code.

## Decisions
| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| 1 | Which texts stay | Only real user mistakes | Malformed requests explain the API | 2026-12-24 |
| 2 | What a hidden answer looks like | Status code, empty body | The app then shows its own translated text | 2026-12-24 |
| 3 | Limits and format rules ("Name too long") | Hidden | They tell the exact rules | 2026-12-24 |
| 4 | Admin page | Same rule, no exception | User's choice; reasons are in the monitoring | 2026-12-24 |
| 5 | Default for a check without a mark | Hidden | A forgotten mark hides a text instead of leaking one | 2026-12-24 |

## Reuse
- `util/RequireOrLog.kt`: all its texts are "you may not do this" refusals, so it throws the new exception and stays as it is for callers.
- `chat/ChatError.kt`: the `CHAT_*` codes are the contract with the app, they keep their body.
- `RequestLogContext.failureReason` and `AppLogger` already store the reason of every failed request.
- New, for every later feature, in `util/RequireOrLog.kt`: `requireAllowed(condition) { text }` (400) and `refuse(status, text)`. Their exceptions carry the marker `UserMistake` but stay an `IllegalArgumentException` and a `ResponseStatusException`, because four services and many tests catch those types.

## Design
| Case | Status | Body |
|---|---|---|
| `UserMistake` (`requireAllowed`, `refuse`, `requireOrLog`, `CHAT_*`) | as today | the text |
| Wrong login | 401 | `Invalid credentials` (as today) |
| Same entry changed at the same time | 409 | the text (as today) |
| `require`, library `IllegalArgumentException` | 400 | empty |
| `ResponseStatusException` without the mark ("User not found") | as today | empty |
| Broken JSON, validation, wrong or missing parameter or part | 400 | empty |
| Unknown path, wrong method, upload too large | 404, 405, 413 | empty |
| Server error | 5XX | empty |

`spring.web.error.include-message` becomes `never`.

Texts that keep their body (each step's diff shows the final list):
- Chats: not in this group, already in this group, already admin, not an admin, last admin.
- Events: sign-up closed, event full, not the creator, no access, no group to join, delete timer over.
- Messages and polls: poll closed, poll deleted, entry full, no more custom answers or options, pick the parent option first, custom answers or deleting options not allowed, no edit of a deleted message, only the sender or creator.
- Friends and account: already friends, user blocked, not friends, username or email already exists (without repeating the value), wait before the next mail, too many failed logins.
- Schneaggguess daily: day over, already submitted, already guessed, guess the rounds in order.

## Compatibility + migration
- Not breaking: status codes stay, no data changes, any deploy order.
- App 3.1.2 and the current app code show the server's text in two places (year recap, late refusals of the offline queue). Both use the app's own text when the body is empty.
- The admin page shows "Anfrage fehlgeschlagen (400)" instead of a reason.

## Security + privacy
- Library and parser texts can no longer reach a client.
- 404 and 409 still tell that something exists or not; that is the status code and stays.

## Steps
1. ✅ New exceptions and helpers, `requireOrLog` and `chatError` use them, unit test for the handler. 3 files. Check: compile. No visible change.
2. ✅ Mark the texts in `ChatService`, `EventService`, `MessageService`, `FriendsService`. 4 files. Check: compile. No visible change.
3. ✅ Mark the texts in `UserService`, `UserLookupService`, `AuthService`, `EmailService`, `SchneaggguessDailyService`. 5 files. Check: compile.
4. ✅ Turn the default around: `GlobalExceptionHandler`, `application.properties`, handler unit test, `api_test.py`, and the mark for the submitted daily score in `GamesService`. 5 files. `api_test.py` then checks two things per refusal: the empty body, and the reason in the server log. Check: Docker tests (unit, api, e2e). Rollback: revert this one commit.

## Done criteria + verification
- `api_test.py` fails when a 4XX or 5XX body holds a text that is not on the list of user mistakes.
- Every refusal still has its reason in the server log.
- Unit, API and end-to-end tests pass.

## Open points
None.
