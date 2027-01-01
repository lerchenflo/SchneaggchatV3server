# E2E Roadmap Plan (server)

Server side of the road to end-to-end encryption. Written 2026-11-12 from the client repo on the user's request (user, 2026-11-12: "also write the plan for the server side and move it into the server side folder"). All code references verified that day on branch `beta` at `3b7b349`; re-checked on 2026-12-03 at `45258dd` (line numbers in 1.1 and 1.3 refreshed, flaw table 1.5 re-checked, features built since then added).

Client side and the shared design: `SchneaggchatV3/plans/E2E_ROADMAP_PLAN.md`. It replaces the old client plans `CHAT_BASED_MIGRATION_PLAN.md` and `E2E_ENCRYPTION_PLAN_V2.md` (deleted, in the client's git history at `ca7d0ee7`).

Paths: `S/` = `src/main/kotlin/com/lerchenflo/schneaggchatv3server/`.

---

## 0. Order (fixed)

| Stage | What | Server work |
|---|---|---|
| 1a-1c, 2a | Client only: stored sync cursor, one inbound handler, one notifier, `chatId` inside the client on today's wire format | **none** |
| 2b | Chat-based addressing: `chatId` replaces `receiverId` + `groupMessage` | sections 1-5 of this file. Same release as client phase 2b. Runs on the test server first (its own data, migrated); the client is built against that. No copy of production data leaves the production server (user 2026-12-05). |
| 3 | End-to-end encryption | section 6 (Phase 0) first and alone; later phases are client work |

Rules for the agent that executes this:

1. Stage 2 server and client phase 2b ship together. No backwards compatibility, no dual-format endpoints. Old app versions are not supported (user, 2026-11-05).
2. Sections 1.2-1.5 describe what is needed. The package, class and service layout is a suggestion; decide it with the server skills (`spring-boot-architecture`, the project skills in `.claude/skills/`). The **field names and endpoint paths in section 2 are the contract with the client**: if one changes, tell the client (`SendMessage` to a live `SchneaggchatV3` session, else an entry in `SchneaggchatV3/plans/Todo.md`).
3. Line numbers are from 2026-12-03. If one does not match, find the place by the function name. Never guess; if the code does not look like this file says, stop and ask the user.
4. When stage 2 is built, reply to the client with the contract as built (endpoints, field names, changed names).
5. Run `spring-endpoint-security-check` on every new or changed endpoint, and `schneaggchat-flow-stability` on send, sync and backfill.
6. Keep the big release small (review 2026-11-13): everything in section 1.5 that does not need the new data model ships before stage 2b as its own small release (list below the table there).
7. Extend the Docker API test (commit `3b7b349`) to the contract of section 2 before the client starts phase 2b; it is the proof that the contract is built as written. Since 2026-12-03 (`e0b21b9`) every message call in `scripts/docker-test/api_test.py` goes through the chat helpers (`dm()`, `group_chat()`, `message_body()`, `send_text()`, `mark_read()`, `synced_messages()`): switch them to `chatId` and the attacker tests (outsiders, removed members, spoofed senders, sockets and sync checked for foreign content) run unchanged against the new model.

---

## 1. Stage 2: chat-based addressing

### 1.1 Current state (verified 2026-11-12, re-checked 2026-12-03, branch `beta`)

- `S/message/messagemodel/Message.kt`: `senderId` (`:44`, the group id for group SYSTEM messages), `receiverId` (`:46`), `groupMessage` (`:47`), `version` (`:76`, bumped by every change), `mediaExpired` (since 2026-11-27: image and audio files are deleted 60 days after `sendDate` by `MediaRetentionService`, the message stays). Indexes `senderId_version_idx`, `receiverId_version_idx`, unique partial `sender_client_message_idx` (`:16-31`).
- Requests `S/message/messagemodel/MessageRequest.kt` and `MessageResponse.kt` carry `receiverId` + `groupMessage`.
- Access checks: `MessageService.canUserAccessMessage` (`S/message/MessageService.kt:882` per message: a direct message only checks sender or receiver, no friendship; `:912` for a send): group membership, or friendship for direct messages.
- Sync: `MessageLookupService.getMessagesSince` (`S/message/MessageLookupService.kt:90-133`): visibility = direct messages I sent or received, or group messages of my groups; plus `fullHistoryGroups` (`:92`, `:115-121`) that replays the whole history of a group joined after the cursor. `MessageService.messageSync` (`:856-877`).
- Groups: `S/group/` (`GroupService`, `GroupLookupService`, `GroupController` under `/groups`, `model/Group.kt`, `model/GroupMember.kt`). `Group.membersCanAdd` (since 2026-11-27): members may add their own friends; in an event's group that only puts the friend on the event's invite list. Admins add anyone, without a friendship check (F5). Group extensions in `S/group/groupextensions/`, keyed by `ownerType = GROUP` + `ownerId`.
- Friendship: `S/user/friends/FriendsService.kt`: `acceptFriendRequest` (`:120`), `declineFriendRequest` (`:165`), `removeFriend` (`:188`), `blockUser` (`:204`), `unblockUser` (`:227`), `deleteFriendship` (`:240`, hard delete), `onSharedGroupChanged` (`:342`).
- `/users/sync`: `UserService.userIdSync` (`S/user/UserService.kt:110`) covers only users with a friendship row (`FriendsLookupService.getAllInteractions`, `S/user/friends/FriendsLookupService.kt:74`). Since 2026-11-15 `POST /users/lookup` (`UserService.lookupUsers`, `:293`) returns name and visible picture timestamp for any user id, so the client resolves co-members that way.
- Profile privacy (since 2026-11-15 pictures, 2026-12-03 tags): `ProfileVisibility.FRIENDS_AND_GROUPS` counts "shares a group" through `GroupLookupService.getCoMemberIds` (`S/user/ProfileAccessService.kt`, `UserService.kt:151`). Every member-set change calls `FriendsService.onSharedGroupChanged`, which bumps the non-accepted friendship rows so the new visibility reaches `/users/sync`.
- Events: `Event.groupId` is nullable (event without a chat), `previousGroupId` keeps a detached event's chat so a later `createGroup` reconnects it (2026-11-20). `EventResponse.groupId` / `previousGroupId`.
- Delivery: `NotificationService.notifyMessageUpdate` (`S/notifications/NotificationService.kt:66`) builds one `Delivery` per recipient through `DeliveryService.sendAll`; a new message is a `Delivery.Alert` with `awaitAck = true` (push only if the client does not ack, `PendingPushRegistry`). Push model `MessageNotificationResponse` (`S/notifications/firebase/model/NotificationResponse.kt:29`) has `receiverId`, `groupMessage`, `groupName`, `groupId` and plaintext `content` (`NotificationService.kt:101`). `notifySystemMessage` (`:135`), `notifyGroupUpdate` (`:290`).
- Socket messages: `S/notifications/websocket/model/SocketConnectionMessage.kt` (`groupchange` at `:24`, `:47`).
- System messages: `S/message/system/SystemMessageService.kt`: `groupEvent` (`:47`), `friendshipAccepted` (`:92`), `wakeSentToUser` (`:113`), `wakeSentToGroup` (`:135`), `emit` (`:144`). Event system messages (incl. `EVENT_REMINDER`, 2026-11-17) go into the event's group chat.
- Startup migrations run on `ApplicationReadyEvent` (`S/core/MainController.kt:141`), which is after the web server accepts requests. No startup helper reads `Group::class` or the old `Message` shape any more (one-shots removed 2026-11-21).
- Recap: `RecapService`, `RecapChatHabits` (conversation partners by `receiverId`) and `RecapLogStats` (wakes) read `receiverId` / `groupMessage`.

### 1.2 Target collections

The `groups` collection is renamed to `chats` and `groupmembers` to `chatmembers` (user, 2026-12-03): the group documents stay as they are and become the GROUP chats, DIRECT chats are new documents in the same collection. The classes are renamed too (`Group` -> `Chat`, `GroupMember` -> `ChatMember`), so the compiler points at every place that reads them; each query is reviewed for a `type: GROUP` filter where only groups are meant (co-member lookup for profile privacy, group sync, expiry job, events, recap, admin stats, leave-all on account deletion).

```
chats                           renamed from groups
  _id                ObjectId   GROUP: the old group id, unchanged. DIRECT: new id.
  type               DIRECT | GROUP
  pairKey            String?    DIRECT only: "<smallerHex>:<largerHex>" (lowercase hex, same order as
                                Friendship.userId1/2). Unique partial index.
  name, description, profilePicUpdatedAt, expiresAt, creatorId,
  membersCanAdd                                                    GROUP only (nullable)
  createdAt, updatedAt, deleted
  membershipVersion  Long       +1 on every member-set change (join, leave, remove, account deletion
                                in GROUP chats); friendship changes do not touch it
  historyVisibility  FULL | SINCE_JOIN   picked at create (default SINCE_JOIN), never changed;
                                         migrated groups SINCE_JOIN (members at join version 0),
                                         DIRECT chats FULL (user 2026-12-05); the chat created
                                         for an event FULL (user 2026-12-19)

chatmembers                     renamed from groupmembers (userid -> userId, groupId -> chatId,
                                admin -> role); unique {chatId, userId}, index {userId}
  chatId, userId, joinedAt, joinedAtVersion
  role               MEMBER | ADMIN      DIRECT: always MEMBER
  color              Int                 GROUP only
  muted              Boolean             private: only returned to the member itself. Replaces
                                         FriendshipSetting.muted for DIRECT chats

messages
  _id, chatId (ObjectId), senderId (ObjectId?, null = SYSTEM message of the chat),
  createdVersion (Long, immutable, = version at insert; migrated messages: rank by sendDate),
  msgType, answerId, content, poll, systemEvent, sendDate, lastChanged, deleted, edited,
  version, readers, reactions, clientMessageId, mediaExpired
  removed: receiverId, groupMessage
  deleted message = tombstone (user 2026-12-04): the row stays with deleted = true and a new version;
  content emptied, poll and reactions cleared, media file deleted as today. A response never
  carries the content of a deleted message.
```

Indexes on `messages`: `{chatId: 1, version: 1}` (sync), `{chatId: 1, createdVersion: 1}` (backfill and visibility), and `sender_client_message_idx` kept byte-identical in name and definition (a changed definition under the same name aborts the startup with an index conflict).

Fixed rules:
- GROUP chat id = old group id. Events, group pictures and group extensions keep their keys. Group extensions are not re-keyed (user, 2026-11-12): `ownerType = GROUP`, `ownerId` = chat id. Superseded 2026-12-05: they became chat extensions with `chatId` (same value), also in DIRECT chats, see `docs/done/CHAT_EXTENSIONS_PLAN.md`.
- DIRECT chats are created only by the server, idempotent by `pairKey`, at friendship accept and by the migration. A pair of the same user is rejected.
- All SYSTEM messages (group and direct) get `senderId = null`; the actor stays in `systemEvent.actorId`.
- `chatId` is an `ObjectId` everywhere in Mongo, never a hex string.
- A DIRECT chat outlives the friendship. Removed / declined / blocked: the chat and both members stay, sending and mutating is refused. Re-accept reuses the same chat. The friendship status (from `/users/sync`) is the only source for "may write": friendship changes do not touch the chat (no `membershipVersion` bump, no `chatchange`; user 2026-12-04).
- A DIRECT chat always has exactly two member rows, also after an account deletion (user 2026-12-04).
- `historyVisibility` is fixed at create, never changed (user 2026-12-04).

### 1.3 What the server must do

**Chats (absorbs `S/group/`)**
- One lookup for membership that also checks `chat.deleted` (as `GroupLookupService.isUserInGroup`, `S/group/GroupLookupService.kt:97`, does since 2026-11-16).
- `canSend(userId, chatId)` = member and (GROUP, or the friendship is ACCEPTED).
- Everything `GroupService` does today (create, name, description, picture, expiry, `membersCanAdd`, `performUserAction` `:358`, `leaveAllGroups` `:604`, delete `:719`, `deleteExpiredGroups` `:792`) works on chats; every member-set change bumps `membershipVersion` and `updatedAt`.
- Adding a member (F5, user 2026-12-04): admins and members add only their own friends (ACCEPTED friendship, user exists), else `CHAT_NOT_FRIENDS`. Event join stays the one way a non-friend enters a GROUP chat.
- Every join (create, add, event join): write the member row with `joinedAtVersion` = the current message version **before** the system message about the join, so the new member sees that message also with `SINCE_JOIN`.
- `/chats/sync`: same id + timestamp diff as `/groups/sync` (`GroupService.syncGroups`, `:167`), over all my chats including DIRECT. It answers three lists: changed chats, chats I left or was removed from (the client keeps them read-only), deleted chats (the client wipes them).
- `/users/sync` also returns every user who shares a chat with me, in the simple user shape (name, picture timestamp; later the key fields of section 6). Without this, co-members of event groups and ex-friends have no name on the client and no reachable keys.
- Friendship accept: get or create the DIRECT chat, tell both sides about the chat **first**, then write the "friendship accepted" system message into it. Remove / block / unblock: only the relation change as today; the chat is not touched (user 2026-12-04).
- "Shares a group" for `ProfileVisibility.FRIENDS_AND_GROUPS` (pictures, tags, `/users/lookup`) counts **GROUP chats only**. A DIRECT chat outlives the friendship, so counting it would let an ex-friend or a blocked user keep seeing what `FRIENDS_AND_GROUPS` hides. Keep calling `onSharedGroupChanged` on every GROUP member-set change.
- New per-member setting: mute (private). A mute change bumps `chat.updatedAt` (so the user's other devices get the new `ownMuted` through `/chats/sync`) and sends `chatchange` to the muting user's devices only. `historyVisibility` is set at create only.

**Messages**
- Every request takes `chatId` instead of `receiverId` + `groupMessage` (`MessageController.kt:22-130`, `MessageRequest.kt`).
- Access rule replaces `canUserAccessMessage`:
  - send: `canSend(sender, chatId)`;
  - read (media fetch, sync, backfill): member and visible-to-member;
  - mutate (react, vote, edit, delete, set read): `canSend` and visible-to-member;
  - **visible-to-member** = `historyVisibility == FULL` or `message.createdVersion > member.joinedAtVersion`. Use the immutable `createdVersion`, never `version` (a reaction on an old message would leak it).
- Send (`MessageService.sendMessage`, `:114`, unchanged): set `createdVersion = version`; every later change (readers, reaction, vote, edit, poll edit, tombstone) gets a new, higher `version`, so `version == createdVersion` only for an unchanged new message (the client tells new from changed by it); check that `answerId` is a message of the same chat and visible to the sender.
- Set read (`setMessagesRead`, `:741`): by `chatId`; the changed rows go out as `messageschange` frames (full rows, at most 200 per frame, user 2026-12-04) instead of one `notifyMessageUpdate` per message (`:824`, F16), to every member's devices, the reader's own devices included (their unread badges, F12).
- Delete: tombstone (see `messages` in 1.2); the HTTP answer and the socket `messagechange` carry the tombstone row.
- Every write answer (send, edit, react, vote, poll edit, delete poll option, delete) is the full `MessageResponse` with `version` and `createdVersion`.
- Every change to an existing message is guarded by the `version` it was read with (single writes and bulk writes such as setread and account deletion): a row's version never goes down, so 'higher version wins' on the client never drops a change. AUDIO `content` is `""` (it held the server file name).
- System messages: every event by `chatId`, `senderId = null`.
- Account deletion (`UserService.deleteAccount`, `:668`): leave every GROUP chat through the chat service (admin promotion, empty-group deletion, notifications, `membershipVersion`); delete all friendships of the user, not only accepted ones; messages become tombstones (version bump, sent as `messageschange` frames to online members) so other clients learn about it. DIRECT chats keep both member rows: the partner keeps a read-only chat (no friendship, so nobody can write). Events the user created are deleted (their chat stays a normal GROUP chat); the user is removed from the participant and invite lists of other events (F8).

**Sync and backfill** (meant as the last redesign of message sync; user 2026-12-04: "rock solid")
- One rule for every message row the client gets (initial load, sync, backfill, socket): upsert by id, the higher `version` wins, an equal version keeps the stored row. A deleted message is a row too (tombstone), so a stale copy can never bring it back.
- `getMessagesSince`: `chatId IN myChats AND version > since AND version <= watermark AND visible-to-member`, the watermark read **before** the member list (as in the initial load), tombstones included, oldest version first. Remove `fullHistoryGroups` from the stream (flaw F10 below). The response loses `deletedMessages`: tombstones are rows in `updatedMessages`.
- The cursor moves only with a `/messages/sync` page or the initial load answer, stored in the same transaction as its messages. Socket frames, pushes and backfill pages never move it.
- Initial load (user 2026-12-04): a client with an empty database (fresh install, login, destructive database bump) does not replay the history through `/messages/sync`. It calls `GET /messages/initial` once: the server takes the safe watermark **first** (the cursor), then for every chat I am a member of now the newest 100 visible messages by `createdVersion`, tombstones excluded (one indexed query per chat on `chatId_createdVersion_idx`). The first `/messages/sync` runs only after that answer is stored (a sync from cursor 0 would replay everything). Nothing extra in the answer: no unread count (a chat whose 100 loaded messages are all unread shows "100+"), no `hasMore` (fewer than 100 = start of the history).
- Backfill `GET /chats/{id}/messages`: older messages of one chat, newest first by `createdVersion`, paged with `beforeVersion` (exclusive) and `limit`, visible-to-member, tombstones excluded. Fewer rows than `limit` = start of the history.
- Loading on scroll, one rule for every chat (user 2026-12-04): per chat a lower edge (the oldest `createdVersion` of the loaded, gap-free range). The chat shows only messages from the edge up; scrolling up past the edge loads the next backfill page with `beforeVersion = edge`, never from the oldest stored message. A chat that appears later (new, joined) starts empty and loads its first page without `beforeVersion`. A row below the edge (a change to an old message) is stored but not shown, and no media is loaded, until the backfill reaches it.
- Rejoin = fresh chat: when the own member row's `joinedAt` in the chat response differs from the stored one, the client deletes its local messages of that chat and starts it empty. This also catches a leave and rejoin while the app was offline. No server change.
- Why nothing is missed: a backfill page (or the initial load) holds every visible message from its oldest row up to the moment it was read. A message stored after that moment has a version above the safe watermark of that moment, and the cursor never passes the safe watermark, so the stream brings it. Changes to rows already stored arrive with a higher version and win; stale copies lose.
- A removed member gets no sync, no backfill and no access by id.
- HTTP gzip for JSON answers (`server.compression.enabled`, negotiated by `Accept-Encoding`, user 2026-12-04): the initial load stays one answer without paging.

**Notifications** (on the `beta` delivery code)
- `notifyMessageUpdate` (`NotificationService.kt:66`): one path over the members of `chatId` instead of the group / direct branch. Also deliver a change to the changing user's **other** devices (today they are skipped, F12).
- `notifySystemMessage` (`:135`), `groupNameOf` (`:122`), `reactionNotification` (`:109`), `notifyWake` (`:486`): chat-based.
- Push model: drop `receiverId`, `groupMessage`, `groupName`, `groupId`; add `chatId`, `chatType`, `chatName` (empty for DIRECT). Same for the wake push. Keep `_class`.
- Do not push to a member who muted the chat.
- Socket: `groupchange` becomes `chatchange` carrying the chat response; `EventResponse.groupId` becomes `chatId`. New `messageschange {messages}`: full rows, at most 200 per frame, no alert, no ack (setread, account deletion tombstones).

**Other places that carry a group or receiver id**
| Area | Change |
|---|---|
| Events (`S/events/`) | `Event.groupId` -> `chatId` (same value, stays nullable for events without a chat), `previousGroupId` -> `previousChatId`. Event join adds non-friends to a GROUP chat: keep that as the one exception to "only friends can be added" (a second join of the same user is a no-op since 2026-12-03). With `membersCanAdd`, a member's add in an event chat stays an invite, not a membership. |
| Wake (`S/user/wake/`) | request by `chatId`; for a DIRECT chat the target is the partner. |
| Recap (`S/user/recap/`) | `RecapService`, `RecapChatHabits`, `RecapLogStats`: group by `chatId` and chat type. |
| Media (`S/util/ImageManager.kt`, `AudioManager.kt`, `S/message/MediaRetentionService.kt`) | every file named `<messageId>.<ext>`, whatever the chat type. The migration renames all existing files once (user 2026-12-04), so the code knows one name only; no fallback reads. The retention job no longer needs `groupMessage`. |
| Pinned chats (`S/user/usermodel/PersonalUserSettings.kt:22, :43`, `UserController.kt:235`) | `PinnedChat(chatId, pinTimePoint)`; reject entries that are not chats of the user. |
| Group extensions (`S/group/groupextensions/`, since 2026-12-05 chat extensions in `S/chat/extensions/`, `docs/done/CHAT_EXTENSIONS_PLAN.md`) | keys unchanged; membership checks go through the chat lookup; deleting a chat deletes its extensions as today. |
| `S/core/MainController.kt` | remove or rewrite every startup helper that reads `Group::class` or the old `Message` shape; they cannot map documents in the new shape (none left on 2026-12-03; check again at build time). |
| Profile privacy (`S/user/ProfileAccessService.kt`, `ProfileVisibility.kt`) | co-member lookup over GROUP chats (see Chats above). |
| Skills and docs | `.claude/skills/*` references, `docs/domain-model.html`, `README.md`, `SECURITY_AUDIT.md` after the build. Done 2026-12-05. |

### 1.4 Data migration (one shot, before serving)

Execution rules:
- It must run **before** the web server accepts requests. `ApplicationReadyEvent` (`MainController.kt:52`) is too late: a new client could sync in the middle, move its cursor past messages that have no `chatId` yet and never get them. Run it in a bean that finishes during context start, or answer every non-health request with 503 until the marker exists.
- Raw `Document`s only (`mongoTemplate.getCollection(...)`); the Kotlin models are already in the new shape.
- Index pre-step: `auto-index-creation` builds indexes during context start, before the migration. Drop `senderId_version_idx`, `receiverId_version_idx` and the single `receiverId` index first. Keep `sender_client_message_idx` identical.
- Rename pre-step: `auto-index-creation` would also create empty `chats` / `chatmembers` collections (with the new indexes) before the migration runs, and `renameCollection` fails when the target exists. So either drop an **empty** target before the rename (never one with documents), or create the indexes of `Chat` / `ChatMember` by hand after the rename. The old `groupmembers` index names move with the rename: drop the ones whose definition changes (fields renamed), so the new ones can be built.
- Idempotent and resumable: marker document `migrations{_id: "chat_based_v1", step}`; every step uses upserts and `chatId: {$exists: false}` guards.
- No dry run on a copy of production (user 2026-12-05: production data never leaves the server). Instead: `server_docker/migration_check.sh` read-only on the server before the update (what the migration will do, expected run time) and after it; backup before the deploy. The migration logs counts and the run time per step.
- **Additive for messages** (review 2026-11-13): the migration does not remove `receiverId` / `groupMessage` from messages and does not overwrite the old sender of SYSTEM messages without keeping it (`legacySenderId`). A cleanup release, after stage 2b has run in production for some weeks, removes the old fields, together with every one-time startup step of this release (user 2026-12-06: remove all together when fully shipped): `ChatBasedMigration`, `ChatExtensionMigration` and `TagSeedService.retireDroppedGroups` (the dropped `love` group). The group collections are renamed in place (user, 2026-12-03), not copied: the rename and the member field renames can be reversed by hand, the full way back is the backup.
- **Done (user, 2026-12-20, release 3.1.3):** the migration ran on production and on the test server. `ChatBasedMigration.kt`, `server_docker/migration_check.sh` and `scripts/docker-test/migration_test.sh` / `.py` are removed (still in the git history before `56dee24`). `OldMessageFieldsCleanup` deletes `receiverId`, `groupMessage` and `legacySenderId` from the messages at the first start with 3.1.3; the recap reads sender and target through its own `RecapMessage`.
- **Verify before the marker is written**: every message has a `chatId` that exists in `chats`; message count before = after + logged orphans; group and member counts before the rename = GROUP chats and their members after; every ACCEPTED friendship has exactly one DIRECT chat with two members. If a check fails: no marker, the server does not serve, the log names the check.
- **Way back**: the backup taken right before the deploy (the group collections are renamed, not copied). Until the new clients are released (client plan section 3.8, step 3) restoring it loses nothing of value: old clients cannot write to the new server, only testers did. After that step there is no way back without losing what was sent since. Because the migration is additive, a wrong step can also be repaired in place (the old fields are still there to compute from).

Steps (as built in `S/core/migration/ChatBasedMigration.kt`, marker `step` = the number of the last finished step):
1. Drop the old message indexes (index pre-step).
2. Groups -> chats: `updateMany({type: {$exists: false}}, {$set: {type: GROUP, membershipVersion: 0, historyVisibility: SINCE_JOIN}})` on `groups`, rename it to `chats` (rename pre-step), build the `Chat` indexes; the same update again on `chats` for a run that crashed after the rename. Every other group field (`name`, `description`, `profilePicUpdatedAt`, `expiresAt`, `membersCanAdd`, `creatorId`, `deleted`, `createdAt`, `updatedAt`) stays where it is; a missing `membersCanAdd` reads as `false`.
3. `groupmembers` -> `chatmembers`: drop its old indexes, one pipeline update on rows without `chatId`: `userid` -> `userId`, `groupId` -> `chatId`, `role = admin ? ADMIN : MEMBER`, unset `admin`, `muted: false`, `joinedAtVersion: 0` (today's members keep the whole history; the old value counted versions, not the `createdVersion` of step 10); keep `joinedAt`, `color`. Then rename and build the `ChatMember` indexes (fields first, so the unique `{chatId, userId}` index never sees null pairs).
4. DIRECT chats: pairs = ACCEPTED and BLOCKED friendships, plus every pair found by an aggregate over `messages{groupMessage: false}` on `{min(senderId, receiverId), max(...)}`. Skip pairs of the same user (count and log) and pairs where a user no longer exists. Upsert `chats{type: DIRECT, pairKey}` and two `chatmembers`; each member's `muted` comes from their `FriendshipSetting.muted` (the mute moves from the friendship to the chat member, for both chat kinds; nickname, location, last seen and wake stay on the friendship, they are about the person). PENDING / DECLINED pairs get no chat.
5. Group messages, one pipeline update: `updateMany({groupMessage: true, chatId: {$exists: false}}, [{$set: {chatId: "$receiverId"}}])`.
6. Direct messages, per pair: `updateMany({senderId: {$in: [a, b]}, receiverId: {$in: [a, b]}, groupMessage: false, chatId: {$exists: false}, $expr: senderId != receiverId}, ...)` setting the chat id.
7. SYSTEM sender: `updateMany({msgType: "SYSTEM", chatId: {$exists: true}}, [{$set: {legacySenderId: "$senderId", senderId: null}}])` (only where `legacySenderId` does not exist yet).
8. Media files: rename `group|user_image|audio_<id>_message.<ext>` to `<id>.<ext>` in `/app/images_messages` and `/app/audio_messages` (resumable; an old duplicate next to a renamed file is deleted).
9. Orphans: messages without `chatId` (skipped pairs, incl. self-messages) or whose chat is missing or deleted: count, log, delete with their media. Refused when more than 1000 and more than 20 % of all messages (a wrong step, not orphans).
10. `createdVersion` by age (client review 2026-12-04): `version` is the last change, so an old message reacted to last week would rank among the newest 100. Instead rank 1..N over all messages by `sendDate` (server time at insert), tie by `_id`, and raise the message counter (`counters{_id: "messages"}.seq`) to at least N, so every message sent after the migration gets a higher `createdVersion`. Recomputed in full on a resume (same order, same values). Migrated members have join version 0, so they see every ranked message; whoever joins later gets the counter, above every rank.
11. Pinned chats, per user: entries that still have a `group` field: `group == false` -> look up the DIRECT chat by `pairKey(self, chatId)`, drop if none; `group == true` -> keep if the chat exists and the user is a member. Bump `user.updatedAt`.
12. Events: rename `groupId` -> `chatId` and `previousGroupId` -> `previousChatId` (null stays null).
13. Verify (execution rules above, plus: every message has `createdVersion > 0`, none above the counter), then write the marker `done`.

Deleted messages already in the database keep their content; the response mapper sends no content for a deleted row, so no migration step is needed for them.

### 1.5 Flaws found during the analysis (status re-checked 2026-12-03)

Ship before stage 2b, each as its own small release (they do not need the new model): F13 (server only). F12 and F16 moved into stage 2b. F15 is done, F24 is not needed. F10 is a live bug today (a member who joined a group with more than 400 older messages syncs the same page forever); if stage 2b is more than a few weeks away, give it a stopgap now. Fix the other open ones in the stage 2b release.

| # | Flaw | Status |
|---|---|---|
| F1 | Edit had no sender check and no deleted check | **Fixed** (`MessageService.kt:581-587`) |
| F2 | New group members can fetch pre-join messages and media by id | **Fixed** in stage 2b: visible-to-member rule (`ChatAccess.canSee`) on every read path; migrated groups `SINCE_JOIN` too (2026-12-05, `SECURITY_AUDIT.md` H-2) |
| F3 | Unfriended / blocked users keep full mutation access to direct messages | **Fixed** in stage 2b: `requireWritable` (member, DIRECT only with an ACCEPTED friendship) on every mutation |
| F4 | `answerId` is not checked against the chat (`MessageService.kt:114`, `:223`) | **Fixed** in stage 2b: the answered message must be visible in the same chat, else 404 (`MessageService.sendMessage`) |
| F5 | Adding a user to a group: friendship and user-exists check | **Decided** (user, 2026-12-04): admins and members alike add only their own friends (accepted friendship, user exists); `ADD_USER` (`GroupService.kt:396`) loses the admin exception. Event join stays the one way a non-friend enters a GROUP chat |
| F6 | Any member may change group name / description / picture | Kept on purpose. `historyVisibility` is picked at create only (2026-12-04) |
| F7 | A friend can overwrite another user's global description (`UserService.changeUserProfile`) | **Not a flaw** (user, 2026-12-03): friends write a user's `userDescription` on purpose, the owner cannot; the owner only sets their own `userStatus` |
| F8 | Account deletion: hard-deleted messages, only accepted friendships deleted | **Decided** (user, 2026-12-04), fix in stage 2b: messages become tombstones, every friendship row of the user is deleted, GROUP chats are left (admin promotion), DIRECT chats keep both rows; events the user created are deleted (their chat stays as a normal GROUP chat), the user is removed from the participant and invite lists of other events |
| F9 | Group deletion kept messages and media | Mostly fixed 2026-10-26 (`MessageLookupService.deleteAllGroupMessages`, `:159`); legacy media names and orphans are covered by migration steps 8 and 9 |
| F10 | Endless sync loop: a group joined after the cursor with more than 400 older messages returns the same page forever (`MessageLookupService.kt:92, :115-121`) | **Fixed** in stage 2b: sync delivers only current chats, a joined chat's older history comes from the backfill `/chats/{id}/messages` |
| F11 | Direct socket update was built for the wrong user | **Fixed** (`NotificationService.kt:79`, per-recipient response) |
| F12 | The changing user's other devices get no socket update | Fixed in stage 2b (client review 2026-12-04): every change, `messageschange` from setread included, also goes to the changing user's own devices (`NotificationService.kt:66, :68`) |
| F13 | `deleteFriendship` deletes the friendship setting by the friendship id (`FriendsService.kt:240`, `UserService.kt:682`) | **Bug**, confirmed 2026-12-03: `deleteFriendshipSettingById` deletes by the setting's own `_id`, but settings get a fresh id and store the friendship in `friendshipId`, so nothing is deleted. Orphans are never read again (a new friendship gets a new id). Fix approved (user, 2026-12-03): cascade delete of the settings with their friendship, by `friendshipId` (server `Todo.md`) |
| F14 | Friend-request push set `requesterId` to the receiver | **Fixed**: `NotificationService.kt:556` sends the requester; `:229` is the placeholder row of a deleted relation, where the viewer is set on purpose (the client needs a non-null value) |
| F15 | Membership check ignores `deleted` (`GroupLookupService.kt:83-86`) | **Fixed** 2026-11-16 (`GroupLookupService.isUserInGroup` also needs a non-deleted group) |
| F16 | Read receipts send one socket frame per message (`MessageService.kt:824`) | Fixed in stage 2b: `messageschange` frames, at most 200 full rows each (user 2026-12-04) |
| F19 | Push payload over 4 KB | FCM handled (`FirebaseService.kt:65, :195`); APNs: still no size handling in `ApnsService` (2026-12-03) |
| F20 | `VersionCounterService.safeWatermark` works for one server instance only | Note, no fix now |
| F23 | Server reads message content: recap stats, image re-encoding | Text-only E2E touches only the recap (section 6) |
| F24 | Startup migrations run after the server accepts traffic (`MainController.kt:52`) | Not a problem (user, 2026-11-16): no runner, one-shot migrations run in `MainController.onStartup` and are removed once they ran on production (server `Todo.md`) |
| F25 | A database restored from a backup moves the message counter back. A device whose cursor is above it keeps it (`newVersion = maxOf(since, watermark)`, `MessageService.kt:890`) and never syncs the messages that get the versions in between | **Note** (user 2026-12-05: handled when a restore is needed). After restoring a backup, before the server starts: `db.counters.updateMany({_id: {$in: ['messages', 'tags']}}, {$inc: {seq: NumberLong(1000000)}})`, so every new version is above every cursor a device holds. Messages written after the backup are gone from the server either way |
| F25 | `/users/sync` misses non-friend co-members (`UserService.kt:110`) | Names and pictures: covered by `POST /users/lookup` (2026-11-15). Open for the keys of section 6: either `/users/sync` returns co-members or `/users/lookup` carries the key fields |

---

## 2. Wire contract with the client (proposal; reply with what was built)

| Call | Fields |
|---|---|
| Send text / image / audio / poll | `chatId` instead of `receiverId` + `groupMessage`; everything else unchanged (`messageId`, `msgType`, `content`, `answerId`, `clientMessageId`, `poll`) |
| `MessageResponse` (every write answer is the full row) | `messageId, chatId, senderId (nullable), createdVersion, msgType, content, pollResponse, systemEventResponse, answerId, sendDate, lastChanged, deleted, edited, version, readers, reactions, clientMessageId, mediaExpired`. A deleted message is a tombstone row: `deleted = true`, `content` `""`, `pollResponse` null, `reactions` empty |
| `POST /messages/setread` | `chatId`, `timestamp` (the read time, epoch ms; used when within ±1 min of server time, else server time, as today). Marks every unread message of the chat that is visible to the member; allowed for every member, also in a read-only DIRECT chat after unfriend or block (user 2026-12-04); `readers: [{userId, readAt}]` unchanged. Every member's devices, the reader's own included, get the changed rows as `messageschange` frames |
| `POST /chats/sync` | request: list of `{id, timeStamp}`; response: `updatedChats`, `leftChats` (ids), `deletedChats` (ids) |
| Chat response | `id, type, name?, description?, updatedAt, profilePicUpdatedAt, createdAt, creatorId?, expiresAt?, membersCanAdd?, membershipVersion, historyVisibility, ownMuted, members: [{userId, joinedAt, role, color}]` (no names: the client resolves user ids through `/users/lookup`) |
| `/chats/create`, `/chats/sync`, `/chats/profilepic/{id}`, `/chats/setprofilepic`, `/chats/settings`, `/chats/changemembers`, `/chats/delete` | replace the `/groups/*` routes of the same name; GROUP only except `/chats/sync`, `/chats/profilepic/{id}` and `muted` in `/chats/settings` |
| Renamed parameters (as built 2026-12-04) | `/chats/setprofilepic` multipart `chatid` (was `groupid`); `DELETE /chats/delete?chatid=`; `/chats/changemembers` body `{action, chatId, userId}` (was `groupId`, `groupMemberId`), actions unchanged (`ADD_USER`, `REMOVE_USER`, `MAKE_ADMIN`, `REMOVE_ADMIN`); `ChatResponse` GROUP-only fields and `profilePicUpdatedAt` are null on DIRECT chats; member `joinedAt` is epoch ms as a number (was a string) |
| `/chats/create` (multipart, as `/groups/create`) | `name`, `memberlist` (comma-separated user ids), `description`, `profilepic` (file), `membersCanAdd` ("true"/"false"), new optional `historyVisibility` (`FULL` / `SINCE_JOIN`, default `SINCE_JOIN`; user 2026-12-03) |
| `/chats/settings` (JSON) | `{chatId, name?, description?, expiresAt?, clearExpiresAt?, membersCanAdd?, muted?}`, null = keep. `muted`: any member, both types (own row only). `name`, `description`: any member, GROUP. `expiresAt`, `clearExpiresAt`, `membersCanAdd`: admins, GROUP. No `historyVisibility` (fixed at create, 2026-12-04) |
| Refused chat actions | HTTP status + body = exactly the code string (error bodies are plain text today): `CHAT_NOT_FOUND` 404 (unknown or deleted chat), `CHAT_NOT_MEMBER` 403 (send / settings / backfill / read / mutate by a non-member, incl. left or removed), `CHAT_NOT_FRIENDS` 403 (send or mutate in a DIRECT chat without an ACCEPTED friendship; adding a user to a GROUP chat who is not the adder's friend, admins included), `CHAT_DIRECT_NOT_ALLOWED` 400 (any GROUP-only field or route on a DIRECT chat), `CHAT_ADMIN_ONLY` 403 (admin field by a non-admin). Validation errors stay plain text |
| `GET /messages/initial` | `{cursor, messages: [MessageResponse]}`: the newest 100 visible messages of every chat I am a member of, tombstones excluded, one flat list (each message carries `chatId`); `cursor` = the starting point for `/messages/sync`. Called when the client's database is empty (fresh install, login, destructive bump), before the first `/messages/sync`; fewer than 100 for a chat = start of its history; client rules in 1.3 |
| `GET /chats/{id}/messages?beforeVersion=&limit=` | list of `MessageResponse`, newest first by `createdVersion`; `beforeVersion` exclusive, compared to `createdVersion`, omitted = from the newest; `limit` default 50, max 200; only messages visible to the member, tombstones excluded; fewer than `limit` = start of the history; non-member (incl. left) → `CHAT_NOT_MEMBER` |
| `/users/sync` | plus users sharing a chat with me in the simple shape `{id, username, updatedAt, profilePicUpdatedAt (per their visibility), tags (per their visibility), friendShipStatus, requesterId}`; nickname, location, last seen and wake are friend-only and never in it |
| `/messages/sync` | request and paging unchanged; response `{updatedMessages, newVersion, moreMessages}`: `deletedMessages` is gone, deletions are tombstone rows in `updatedMessages`. On the last page (`moreMessages = false`) `newVersion` is the safe watermark, so the cursor also passes changes the user cannot see. Only chats I am a member of right now: after leaving, nothing more from that chat (the chat moves to `leftChats`) |
| `DELETE /messages/delete` | answers the tombstone `MessageResponse` (`deleted = true`, new version); today it answers nothing |
| Wake request | `chatId` |
| `PinnedChat` | `{chatId, pinTimePoint}` |
| Socket | `chatchange` `{chat, deleted, left}` replaces `groupchange`; `left = true` when the receiving user left or was removed (same meaning as `leftChats`). New `messageschange` `{messages: [MessageResponse]}`: changed rows in bulk (setread, account deletion), at most 200 per frame, no alert, no ack. `messagechange` stays for single changes; a delete carries the tombstone row. A new message has `newMessage = true` for every member but the sender, whose own devices get `false` (user 2026-12-07: no banner for an own message) |
| `EventResponse` | `chatId` and `previousChatId` instead of `groupId` and `previousGroupId` |
| Push `_class = message` | `msgId, senderName, messageType, chatId, chatType, chatName, content, senderId, reaction, sendDate, answerId`; `chatName` is `""` for DIRECT |
| Push `_class = wake` | `chatId`, `chatName` instead of `groupId`, `groupName` |

---

## 3. Tests (user 2026-12-04: "really important")

Before the release, two extended test runs; both must pass.

1. **Docker API test** (`scripts/docker-test/run.sh`), extended to every rule of 1.3 and every row of section 2:
   - initial load: 100 per chat, `cursor` = watermark, tombstones excluded, `SINCE_JOIN` hides pre-join messages, a message sent during the call comes again through the sync;
   - backfill: `beforeVersion` paging by age, `limit` bounds, fewer than `limit` at the start, non-member and left member get `CHAT_NOT_MEMBER`;
   - sync: tombstones as rows (no `deletedMessages`), only current chats, paging through many changes;
   - write answers: full row with `version` and `createdVersion`, `createdVersion == version` on insert, every later change higher; delete answers the tombstone;
   - sockets: `messageschange` from setread to other members **and** the reader's second socket, at most 200 rows per frame; `chatchange` for mute only to the muting user;
   - rules: DIRECT not writable after unfriend / block (`CHAT_NOT_FRIENDS`), same chat after re-accept, F5 (admin adding a non-friend refused), F8 account deletion (tombstones, DIRECT rows kept, own events deleted, removed from other events), rejoin gives a new `joinedAt`, join system message visible to the joiner with `SINCE_JOIN`, mute skips the push, gzip when asked;
   - the attacker tests of rule 7 (section 0) unchanged against the new model.
2. **Migration test, as hard as possible** (user 2026-12-04):
   - Seed the old shape into the test Mongo before the server starts, with every edge case:
     - groups, including a deleted one with members and a missing group that messages point to;
     - groupmembers with `admin` true / false / missing;
     - friendships of every status, and pairs that only exist through messages;
     - self-messages, and messages to a deleted user;
     - SYSTEM messages with a group sender;
     - equal `sendDate`s (tie by `_id`), and old messages reacted to after newer ones (P1);
     - pins to a deleted group, a group the user is not in, the user itself, and invalid ids;
     - events with and without a group;
     - old media names: duplicates next to new names, files of orphans, a missing media directory.
   - Start the server, then check:
     - every count;
     - chat ids and DIRECT pairs;
     - `createdVersion` in `sendDate` order, and the counter above all of them;
     - media names, pins, event fields, the marker;
     - that the API answers on the migrated data (sync, initial load, backfill, send).
   - **Crash test:** kill the server (`docker kill`, no shutdown) at random moments during the migration, several times, then let it finish. The result must equal an uninterrupted run on the same seed: compare the collections after normalising generated ids. Every step is idempotent for this; the orphan count is taken once, before the delete.
   - **Re-run:** a second start after `done` changes nothing. Removing the marker on migrated data must make the start refuse, not migrate twice.
   - **Volume:** a generated seed of production size or larger (≥ 200 000 messages). Log the run time per step: that is the maintenance window.
   - **Production:** no copy (user 2026-12-05). `server_docker/migration_check.sh` runs read-only on the production server before the update and must print RESULT OK; only its summary leaves the server. Done 2026-12-05: OK.
3. **Message access test** (user 2026-12-04, via the client session: "100% sure no user can access another user's messages"; must pass before the release). It is part of the Docker API test. It uses three accounts (two chat partners and an outsider in no chat), forged and guessed ids, and other users' chat and message ids. Every case answers `CHAT_NOT_MEMBER` / `CHAT_NOT_FOUND` / 404 or an empty list. No message, text, media, poll, reaction or reader may appear anywhere, error bodies included. Cases:
   - **Read paths:** `/messages/sync` and `/messages/initial` only deliver current chats, never another pair's DIRECT chat, a left or removed chat, or a deleted chat. Backfill of a foreign, left or deleted chat. Image and audio fetch of a foreign message, after leaving, and of a deleted message. Every write answer echoes only the caller's own visible message.
   - **SINCE_JOIN:** nothing created before the join comes through sync, initial load, backfill, media or an `answerId`. This also holds after a later change to an old message (reaction, read, edit, vote, tombstone), because visibility uses `createdVersion`. A rejoin shows nothing that was sent while the user was out.
   - **Write paths on foreign or invisible messages:** edit, delete, react, vote, poll edit, delete poll option, setread, and send with a foreign `answerId`. All are refused, and the error carries no message.
   - **Live delivery:** `messagechange`, `messageschange` and `chatchange` reach only current members plus the acting user's own devices, checked with socket clients of all three accounts. Push attempts go only to current members; the test checks attempts, not arrival (Firebase and APNs are not configured there). Nothing is delivered after a leave, removal, chat delete or account deletion.
   - **Former members, chat data** (user 2026-12-05, via the client session: a member who left or got removed gets nothing of the group any more; the client keeps the chat read-only with its local history). For a left and a removed member, after the group then changed its name, description, picture, members, admins and settings and got a new extension: `/chats/sync` with the chat's id and timestamp "0" lists it only in `leftChats` (id only), never in `updatedChats`; `/chats/profilepic/{id}`, backfill, image and audio of an old message, settings and member changes answer `CHAT_NOT_MEMBER`; `/groupextensions/sync` lists the group's extensions in `deletedExtensions` only; no `chatchange` or `groupextensionchange` after the one `left` frame. A later group delete reaches them only as the id in `deletedChats`. The connected event is not part of this: it keeps its own visibility (invited users plus the creator's friends), so a former member can join again (user 2026-12-05). The year recap names a woken group only while the user is still in it.
   - **Membership edges:** an event invite is no membership until the join; adding a non-friend gives `CHAT_NOT_FRIENDS`; a DIRECT chat after unfriend or block stays with its two members, read-only, and no third party can enter it. Account deletion leaves tombstones without content, and the deleted account's token stops working. Group extensions and pins of foreign chats are refused. Random chat ids answer `CHAT_NOT_FOUND`.
   - **Migration (seed of the migration test):** per user, the set of message ids visible before (old rules from the raw old fields: sender or receiver for direct messages, current membership for groups) equals the set visible after (new rules), minus the logged orphans. Self-DM orphans are gone, every old direct message is in its pair's chat, and group messages are visible only to members.
4. **Against the client**: the new client build runs against the migrated test server (with the client session): fresh install initial load, scroll-up backfill, send / edit / react / delete in DIRECT and GROUP chats on two devices, read receipts on a second device of the reader, join a long group, leave and rejoin (also while offline), unfriend and re-friend, account deletion of a partner, push with the app closed on Android and iOS.

## 4. Release

1. Backup. `server_docker/migration_check.sh` read-only on the production server (RESULT OK).
2. The client submits Android and iOS and holds both after approval (Play managed publishing, App Store manual release). Then: backup, deploy (the migration runs before serving), release both store versions and the desktop build at once. Details and the old-client check: client plan section 3.8.
3. `server_docker/migration_check.sh` again after the deploy (it reports the migrated state). Smoke test with the new client build: initial load on a fresh install (newest 100 per chat, older ones on scroll), delete a message and see it gone on a second device, send in a DIRECT and a GROUP chat, join a group with a long history (backfill), unfriend and re-friend (same chat comes back), leave a group (the chat disappears on the client; the read-only view comes with client phase 2c).

## 5. Decisions that bind the server (user)

- DIRECT chat with a non-friend: hidden on the client, sending refused by the server (2026-10-10).
- New groups `SINCE_JOIN`. Migrated groups `SINCE_JOIN` too, with today's members at join version 0 (user 2026-12-05, after the security check: with `FULL` anyone added to an old group later, e.g. a joiner of an old public event group, read its whole history; was `FULL` since 2026-10-10). The admin toggle was dropped 2026-12-04, see below.
- Group metadata: any member (2026-10-10).
- No DM to group conversion (2026-10-10).
- No min-version gate (2026-10-10); old versions unsupported (2026-11-05).
- Mute per chat member, private, server skips the push (2026-10-10).
- Group deletion deletes messages and media (2026-10-10).
- Self-DM legacy messages are deleted as orphans (2026-10-10).
- Group extensions keep `ownerType` + `ownerId` (2026-11-12); superseded 2026-12-05 by chat extensions with `chatId` (`docs/done/CHAT_EXTENSIONS_PLAN.md`).
- `groups` / `groupmembers` are renamed to `chats` / `chatmembers` with their documents kept, classes renamed to `Chat` / `ChatMember`; a direct chat is a chat with `type: DIRECT` and 2 members (2026-12-03).
- Mute moves to the chat member row for both kinds; nickname, location, last seen and wake stay on the friendship (2026-12-03).
- Extensions in direct chats: not now (2026-12-03).
- `membersCanAdd`: members may add their own friends; in an event's chat that only invites them to the event (2026-11-27).
- The creator may pick `historyVisibility` at `/chats/create`, default `SINCE_JOIN` (2026-12-03). It never changes afterwards (2026-12-04).
- The chat created for an event is `FULL`: whoever joins reads everything in it (2026-12-19). Event chats from before that stay `SINCE_JOIN`. The rest of `docs/group-history-sharing-plan.md` waits for the encryption, see section 6.
- A DIRECT chat is writable only while the friendship is ACCEPTED; the client reads that from the friendship status, friendship changes do not touch the chat, `membershipVersion` counts only real member changes (2026-12-04).
- Account deletion keeps both member rows of every DIRECT chat; the partner keeps a read-only chat with the deleted user's messages as tombstones (2026-12-04).
- Read receipts stay a `readers` list per message (read pointer rejected, 2026-12-04). Backfill kept instead of bumping old messages on a join (2026-12-04).
- Initial load: a fresh install gets the newest 100 messages per chat in one call, older ones only through the backfill; no unread count from the server, the client shows "100+" (2026-12-04).
- Media files: one name `<messageId>.<ext>`, renamed once by the migration (2026-12-04).
- Adding to a group: admins and members add only their own friends; event join is the one exception (2026-12-04, F5).
- Account deletion: own events deleted (chat stays), removed from other events' participant and invite lists (2026-12-04, F8).
- Long-offline clients: no reload answer; `/messages/sync` pages through every waiting change, however many (2026-12-04).
- Rejoin = fresh chat on the client: on rejoin the app deletes its local messages of that chat and loads history through the backfill (FULL: everything again, SINCE_JOIN: from the rejoin on). No server change; the server never keeps an old join point (that would show messages sent while the user was out) (2026-12-04).
- Planning first: plan changes go to the client only when the user says planning is finished (2026-12-04). Planning of stage 2b finished 2026-12-04.
- Deleted messages are tombstone rows with a version, also in `/messages/sync` (`deletedMessages` removed); content is cleared on delete (2026-12-04).
- Bulk changes (setread, account deletion) go out as `messageschange` frames with full rows, at most 200 per frame (2026-12-04).
- Initial load stays one answer; HTTP gzip on for JSON answers (2026-12-04).
- Loading on scroll for every chat: a new, joined or rejoined chat loads only its newest page, older pages when the user scrolls up (2026-12-04).
- This is meant as the last redesign of message sync: "rock solid" (2026-12-04).
- Extended Docker API test, a migration test and a test run against the client before the release (2026-12-04, section 3).
- Left chats keep a gap (2026-12-03): messages sent between a member's last sync and the leave / removal are not delivered; no backfill for former members (`CHAT_NOT_MEMBER`), no `leftAtVersion`.
- Who sees a picture or tags (`PUBLIC` / `FRIENDS_AND_GROUPS` / `FRIENDS`) is the owner's choice per setting (2026-11-15, tags per tag group 2026-12-03).
- E2E keys per account, not per device, although a device registry exists now (2026-11-12).

---

## 6. Stage 3, Phase 0: fields, key endpoints, share store, backup store

**Decide first, together with the client: old messages for new members** (user 2026-12-19, put off until now; details in `docs/group-history-sharing-plan.md`):
- How a joiner gets the keys of the old encrypted messages. Event chats show every joiner the whole history since 2026-12-19, so without those keys a joiner would only see unreadable messages.
- Normal groups: the person who adds a member decides whether they see the old messages.
- Reading a chat for the first time must not mark the old messages as read: today each one gets a new version and goes out to every member again. The app then needs to know the join version (`ownJoinedAtVersion`), else it shows the old messages as unread forever.
- The setting sits on the chat today, so it stays `FULL` after the event is gone. The plan moves it to the member row.

Deployable alone and inert (no client uses it until client Phase 1). Do it only after stage 2 is live. The protocol itself (ratchet, key shares, backup, safety numbers) is in the client plan, section 4.3; the server only stores opaque strings.

What is needed:

1. Messages: `encryptionVersion: Int = 0` on the message document, on every send / edit request and on `MessageResponse`. `membershipVersion: Long?` on send requests. Encrypted text content is longer than plaintext: allow 56 000 characters when `encryptionVersion == 2` (10 000 characters of plaintext fit).
2. Stale-membership guard: an encrypted send whose `membershipVersion` differs from `chat.membershipVersion` is answered with `409 Conflict`. The client syncs the chat, rotates its session and sends again. This closes the race "encrypted for a member who was removed a second ago".
3. Per user, public key material (opaque strings): `identityPub`, `spkPub`, `spkSig`, `spkId: Int`, `updatedAt`, `backupInvalidatedAt`.
4. Key shares: `{chatId, senderId, recipientId, sessionId, blob, createdAt}`, unique per `(recipientId, sessionId, senderId)`, auto-expire after about 90 days.
5. Key backup per user: `wrappedBackupKey`, `kdfSalt`, `kdfIterations`; and backup entries `{userId, entryId, blob, createdAt}`, unique per `(userId, entryId)` so a re-upload overwrites.
6. Endpoints, all authenticated and limited to the caller's own data:
   - `POST /keys/publish`: store identity key + signed prekey; clears `backupInvalidatedAt`; bumps `user.updatedAt` so the keys travel through `/users/sync`. Publishing after an invalidation also deletes the user's stored key shares and backup entries (they are unusable).
   - `POST /keys/shares`: batch `[{chatId, recipientId, sessionId, blob}]`. **One rule**: sender and recipient are both members of `chatId`. No friendship check.
   - `GET /keys/shares`: my waiting shares. `POST /keys/shares/ack`: delete the ones I picked up.
   - `POST /keys/backup` and `GET /keys/backup` (wrapped key + KDF parameters); `POST /keys/backup/entries` (batch upsert) and `GET /keys/backup/entries` (paged).
7. Every user response shape, including the simple shape for non-friend co-members, carries `identityPub`, `spkPub`, `spkSig`, `spkId` (all nullable) (`UserService.serializeSyncUser`, `S/user/UserService.kt:570`, and the places in `NotificationService` that build user responses).
8. New outbound socket message `keysharewaiting`: a hint without payload, sent to the recipients of new shares. The pull endpoint stays the source of truth.
9. Push for `encryptionVersion == 2`: put the opaque content into `content` only if the payload stays under 4 KB; otherwise send `content = ""` and `needsFetch = true`. Add `encryptionVersion` to the payload. Never send a plaintext preview of an encrypted message.
10. Recap (`S/user/recap/RecapService.kt`): leave messages with `encryptionVersion != 0` out of every content statistic (longest message, word and character counts, most-reacted content).
11. Email password reset (`EmailService.resetPassword`): set `backupInvalidatedAt = now`. The password change request gets optional fields for the re-wrapped backup key (the client sends them together with the change).
12. Edits: an encrypted message is edited with an encrypted content; the server keeps `encryptionVersion` as sent.
13. **Login key instead of the password** (review 2026-11-13; without it the server could open the key backup at every login, because it receives the password; client plan section 4.3 "Login secret"). Needed: per user `kdfSalt` and a marker which login scheme the account uses; a call that returns the `kdfSalt` for a user name before login (a stable fake value for unknown names, rate limited like the login); login, signup and password change accept `loginKey` (the server stores bcrypt of it, as it does for the password today); old accounts switch at their next login, where the client sends the password once more plus `kdfSalt` and `loginKey`; the reset form `reset_password_form.html` computes both in the browser. After an account has switched, app versions older than the login-key release cannot log in to it. Other pages that take a password (`chefdev.html`) need the same or stay on a separate credential.
14. Key upload is "store only if the user has no keys" (answer `409` otherwise): two devices of one account that log in at the same time must not both create an identity. The same for the first backup key. Replacing existing keys needs an explicit `replace: true` in the request; the client sends it only from its "generate new keys" dialog (client plan P3.3).
15. `chats.encrypted` (returned in the chat response): set when the first message with `encryptionVersion == 2` is stored in a chat; from then on a TEXT send or edit with `encryptionVersion == 0` in that chat is refused. This catches client bugs; it is not a protection against the server itself.
16. Limits on every `/keys/*` body: size of one blob, entries per batch, stored shares per recipient, backup entries per user, and the normal rate limit.

What the server still sees after E2E: who talks to whom, timestamps, message types, chat membership, read receipts, reactions, polls, media and image captions, content length, push tokens. The server controls chat membership; adding a member is visible to users as a system message.

Contract names for the client (reply with what was built): the endpoint paths and field names above, the `409` on a stale `membershipVersion`, socket type `keysharewaiting`, push fields `encryptionVersion` and `needsFetch`.
