# Group history sharing - Plan
Status: simple version for event chats built 2026-12-19, the rest is on hold until the end-to-end encryption

## Simple version (user, 2026-12-19)
The chat created for an event gets `historyVisibility = FULL`, so whoever joins reads everything in it.
Nothing else of this plan is built. The choice for normal groups and the parts below are decided again
with the end-to-end encryption, which changes the sync anyway.

Differences to the plan below, until then:
- The setting belongs to the chat, not to the member: it stays `FULL` after the event is detached or
  deleted, so people added later read everything too (decision 1).
- Event chats created before this version stay `SINCE_JOIN`, also for new joiners (decision 5 gave them the history).
- The first time a joiner opens the chat, all old messages are marked as read by them: each one gets a new
  version and goes out to every member again (decision 9).
- The year recap of a joiner counts the old messages (decision 10).
- No line in the chat says that the history is shared (decision 6).

## Goal
Whoever joins an event chat can read everything written in it before. In a normal group the person
who adds someone decides whether the new member sees the old messages.

## Scope / non-goals
- Server part. The app builds its side from the contract below.
- Not part of this: sharing the history later for an existing member, sharing only a part of it, a
  switch for event creators, any change for members who are in a chat already.

## Decisions
All by the user, 2026-12-16.

| # | Question | Decision | Why |
|---|---|---|---|
| 1 | Where is it stored | A flag on the member row | It depends on how someone joins; a chat flag would stay on after an event is detached |
| 2 | Event chats | Always the full history, every visibility, no setting | Reverses 2026-12-05 for event chats. Accepted: every friend of the creator who may join reads all old messages and media |
| 3 | Who decides in a normal group | Whoever may add: admins, members with `membersCanAdd` | "Decided by the user adding" |
| 4 | Switch in the app | Starts off | Sharing is a deliberate choice |
| 5 | Members of existing event chats | Unchanged, only new joins | No migration, no reset in the app |
| 6 | Visible to the group | Yes, the "A added B" line says the history was shared | The others' old messages become readable |
| 7 | Share later | No. Remove and add again | Smallest version |
| 8 | `historyVisibility` at `/chats/create` | Removed. Groups are always `SINCE_JOIN`, DIRECT stays `FULL` | One mechanism; a `FULL` group would ignore the switch |
| 9 | Old messages unread? | No. Only messages from the join on are unread or get a read receipt | Else the first opening re-sends the whole history to every member |
| 10 | Year recap | Counts from the join on | Same numbers as today |

## Reuse
- `ChatAccess.visibleAfter` (`chat/ChatLookupService.kt`) is the only visibility rule. Sync, initial
  load, backfill, media, answers and pushes read it, so they need no change.
- `ChatService.addMember` is the only way into an existing chat (admin add, event join, sign-up
  resolution, event reconnect).
- `MessageLookupService.visibleIn` gets the lower bound as a parameter, so the recap uses the same
  query with another bound instead of a copy.

## Design
**Member row** (`chatmembers`): `seesFullHistory: Boolean = false`. Missing in stored rows = false.

    visibleAfter = null when the chat is FULL or member.seesFullHistory, else member.joinedAtVersion

`joinedAtVersion` stays the real join version; read receipts and the recap use it in every case. It is
0 for DIRECT chats and migrated members, so nothing changes for them.

**Who gets the flag:** `addMember(seesFullHistory)` has no default, so every caller decides.

| Caller | Value |
|---|---|
| `/events/join`, sign-up resolution, event reconnect | true |
| Add in a chat connected to an event (admin) | true, the request field is ignored |
| Add in a normal group | `shareHistory` of the request |
| Member adds in an event chat | unchanged: only an event invite |

A detached or deleted event leaves a normal group: later adds follow the normal rule, members keep what they have.

**API**
- `/chats/changemembers`: new `shareHistory: Boolean`, missing = false, null = 400. Only read for `ADD_USER`.
- System message `GROUP_MEMBER_ADDED`: new `systemEvent.historyShared: Boolean` (false on every other
  type). In an event chat it is true as well.
- `ChatResponse`: new `ownJoinedAtVersion: Long`, the viewer's own. The app counts a message as unread
  only when `createdVersion > ownJoinedAtVersion`, the same rule as the server. `sendDate` is not exact:
  a message written offline can carry a time from before the join.
- `/chats/create`: `historyVisibility` is no longer read, an app that still sends it gets no error.
- `historyVisibility` stays in `ChatResponse`, but does not tell whether older messages exist: page the
  backfill until it ends.

## Compatibility + migration
No migration. Older apps add without `shareHistory`, so since-join as today. They get the full history in
event chats and show it as unread until they know `ownJoinedAtVersion`. Server before or with the app.

## Security + privacy
- Who may add does not change; the caller comes from the token, `requireFriend` stays.
- A removed member loses everything. Added again with the history shared, they also see the time away.
- A reaction on an old message still does not reveal it to a since-join member (`createdVersion` rule).

## Steps
0. Done 2026-12-16: the client session checked the contract against the app code, no objection. It relies on:
   - a page shorter than `limit` means nothing older is visible (`getNewestVisible` filters in the query);
   - `/messages/initial` uses the same visibility as the backfill (same function);
   - `joinedAt` changes on every re-add (`addMember` writes a new row).
   App work left: store `ownJoinedAtVersion`, treat `0 < createdVersion <= ownJoinedAtVersion` as read.
1. Rule: `ChatMember.kt`, `ChatLookupService.kt` (flag, `visibleAfter`), `MessageService.kt`
   (`setMessagesRead` from the join on), `MessageLookupService.kt` (recap bound). Check: compile.
   Nobody has the flag yet.
2. Who gets it: `ChatService.kt`, `EventService.kt`, `ChatController.kt`, `ChatRequest.kt`, `Chat.kt`.
   Check: compile. Risk: a wrong value shows old messages to the wrong person.
3. Chat line: `SystemEvent.kt`, `SystemEventMapper.kt`, `SystemMessageService.kt`, `ChatService.kt`. Check: compile.
4. Response and tests: `ChatResponse.kt`, `ChatMapper.kt`, `api_test.py`,
   `docs/E2E_ROADMAP_SERVER_PLAN.md` (decisions). Check: API test.

Rollback: revert the commits. The stored flag is then ignored and everyone is back to since-join.

## Done criteria + verification
API test (`scripts/docker-test/run.sh api`):
- Added with `shareHistory`: old text, image and poll through initial load, backfill and media route;
  the chat line has `historyShared: true`. Without it or with false: nothing from before, as today.
- Event join, admin add in an event chat, sign-up resolution, event reconnect: full history.
- Add after the event was detached: since-join unless shared.
- A joiner with full history opens the chat: versions and readers of the old messages unchanged, new ones read.
- Recap of that joiner does not count the old messages.
- `/chats/create` with `historyVisibility=FULL` gives a `SINCE_JOIN` group (replaces today's FULL tests).
- Rejoin without sharing: nothing from the time away.

## Open points
None.
