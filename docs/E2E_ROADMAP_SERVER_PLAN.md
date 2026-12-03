# E2E Roadmap Plan (server)

Server side of the road to end-to-end encryption. Written 2026-11-12 from the client repo on the user's request (user, 2026-11-12: "also write the plan for the server side and move it into the server side folder"). All code references verified that day on branch `beta` at `3b7b349`; re-checked on 2026-12-03 at `45258dd` (line numbers in 1.1 and 1.3 refreshed, flaw table 1.5 re-checked, features built since then added).

Client side and the shared design: `SchneaggchatV3/plans/E2E_ROADMAP_PLAN.md`. It replaces the old client plans `CHAT_BASED_MIGRATION_PLAN.md` and `E2E_ENCRYPTION_PLAN_V2.md` (deleted, in the client's git history at `ca7d0ee7`).

Paths: `S/` = `src/main/kotlin/com/lerchenflo/schneaggchatv3server/`.

---

## 0. Order (fixed)

| Stage | What | Server work |
|---|---|---|
| 1a-1c, 2a | Client only: stored sync cursor, one inbound handler, one notifier, `chatId` inside the client on today's wire format | **none** |
| 2b | Chat-based addressing: `chatId` replaces `receiverId` + `groupMessage` | sections 1-4 of this file. Same release as client phase 2b. Runs on the test server with a migrated copy of production first; the client is built against that. |
| 3 | End-to-end encryption | section 5 (Phase 0) first and alone; later phases are client work |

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
  membershipVersion  Long       +1 on every member-set change (join, leave, remove, account deletion)
                                and on a DIRECT send-permission change (unfriend, block, re-accept)
  historyVisibility  FULL | SINCE_JOIN   new groups SINCE_JOIN, migrated groups FULL

chatmembers                     renamed from groupmembers (userid -> userId, groupId -> chatId,
                                admin -> role); unique {chatId, userId}, index {userId}
  chatId, userId, joinedAt, joinedAtVersion
  role               MEMBER | ADMIN      DIRECT: always MEMBER
  color              Int                 GROUP only
  muted              Boolean             private: only returned to the member itself. Replaces
                                         FriendshipSetting.muted for DIRECT chats

messages
  _id, chatId (ObjectId), senderId (ObjectId?, null = SYSTEM message of the chat),
  createdVersion (Long, immutable, = version at insert),
  msgType, answerId, content, poll, systemEvent, sendDate, lastChanged, deleted, edited,
  version, readers, reactions, clientMessageId, mediaExpired
  removed: receiverId, groupMessage
```

Indexes on `messages`: `{chatId: 1, version: 1}` (sync), `{chatId: 1, createdVersion: 1}` (backfill and visibility), and `sender_client_message_idx` kept byte-identical in name and definition (a changed definition under the same name aborts the startup with an index conflict).

Fixed rules:
- GROUP chat id = old group id. Events, group pictures and group extensions keep their keys. Group extensions are not re-keyed (user, 2026-11-12): `ownerType = GROUP`, `ownerId` = chat id.
- DIRECT chats are created only by the server, idempotent by `pairKey`, at friendship accept and by the migration. A pair of the same user is rejected.
- All SYSTEM messages (group and direct) get `senderId = null`; the actor stays in `systemEvent.actorId`.
- `chatId` is an `ObjectId` everywhere in Mongo, never a hex string.
- A DIRECT chat outlives the friendship. Removed / declined / blocked: the chat and both members stay, sending and mutating is refused, `membershipVersion` is bumped, both sides are told. Re-accept reuses the same chat.

### 1.3 What the server must do

**Chats (absorbs `S/group/`)**
- One lookup for membership that also checks `chat.deleted` (as `GroupLookupService.isUserInGroup`, `S/group/GroupLookupService.kt:97`, does since 2026-11-16).
- `canSend(userId, chatId)` = member and (GROUP, or the friendship is ACCEPTED).
- Everything `GroupService` does today (create, name, description, picture, expiry, `membersCanAdd`, `performUserAction` `:358`, `leaveAllGroups` `:604`, delete `:719`, `deleteExpiredGroups` `:792`) works on chats; every member-set change bumps `membershipVersion` and `updatedAt`.
- `/chats/sync`: same id + timestamp diff as `/groups/sync` (`GroupService.syncGroups`, `:167`), over all my chats including DIRECT. It answers three lists: changed chats, chats I left or was removed from (the client keeps them read-only), deleted chats (the client wipes them).
- `/users/sync` also returns every user who shares a chat with me, in the simple user shape (name, picture timestamp; later the key fields of section 5). Without this, co-members of event groups and ex-friends have no name on the client and no reachable keys.
- Friendship accept: get or create the DIRECT chat, tell both sides about the chat **first**, then write the "friendship accepted" system message into it. Remove / block / unblock: bump `membershipVersion`, tell both sides (today `removeFriend` only sends the relation change, `FriendsService.kt:188`).
- "Shares a group" for `ProfileVisibility.FRIENDS_AND_GROUPS` (pictures, tags, `/users/lookup`) counts **GROUP chats only**. A DIRECT chat outlives the friendship, so counting it would let an ex-friend or a blocked user keep seeing what `FRIENDS_AND_GROUPS` hides. Keep calling `onSharedGroupChanged` on every GROUP member-set change.
- New per-member settings: mute (private) and, admins only, `historyVisibility`.

**Messages**
- Every request takes `chatId` instead of `receiverId` + `groupMessage` (`MessageController.kt:22-130`, `MessageRequest.kt`).
- Access rule replaces `canUserAccessMessage`:
  - send: `canSend(sender, chatId)`;
  - read (media fetch, sync, backfill): member and visible-to-member;
  - mutate (react, vote, edit, delete, set read): `canSend` and visible-to-member;
  - **visible-to-member** = `historyVisibility == FULL` or `message.createdVersion > member.joinedAtVersion`. Use the immutable `createdVersion`, never `version` (a reaction on an old message would leak it).
- Send (`MessageService.sendMessage`, `:114`, unchanged): set `createdVersion = version`; check that `answerId` is a message of the same chat and visible to the sender.
- Set read (`setMessagesRead`, `:741`): by `chatId`; one socket frame for the whole batch instead of one `notifyMessageUpdate` per message (`:824`).
- System messages: every event by `chatId`, `senderId = null`.
- Account deletion (`UserService.deleteAccount`, `:668`): leave every chat through the chat service (admin promotion, empty-group deletion, notifications, `membershipVersion`); delete all friendships of the user, not only accepted ones; messages become tombstones (soft delete + version bump) so other clients learn about it.

**Sync and backfill**
- `getMessagesSince`: `chatId IN myChats AND version > since AND version <= watermark AND visible-to-member`. Remove `fullHistoryGroups` from the stream (flaw F10 below).
- New backfill call: older messages of one chat, newest first by `createdVersion`, paged with `beforeVersion` and `limit`, filtered by visible-to-member. The client calls it when a chat appears for the first time or after a rejoin.
- A removed member gets no sync, no backfill and no access by id.

**Notifications** (on the `beta` delivery code)
- `notifyMessageUpdate` (`NotificationService.kt:66`): one path over the members of `chatId` instead of the group / direct branch. Also deliver a change to the changing user's **other** devices (today they are skipped, F12).
- `notifySystemMessage` (`:135`), `groupNameOf` (`:122`), `reactionNotification` (`:109`), `notifyWake` (`:486`): chat-based.
- Push model: drop `receiverId`, `groupMessage`, `groupName`, `groupId`; add `chatId`, `chatType`, `chatName` (empty for DIRECT). Same for the wake push. Keep `_class`.
- Do not push to a member who muted the chat.
- Socket: `groupchange` becomes `chatchange` carrying the chat response; `EventResponse.groupId` becomes `chatId`.

**Other places that carry a group or receiver id**
| Area | Change |
|---|---|
| Events (`S/events/`) | `Event.groupId` -> `chatId` (same value, stays nullable for events without a chat), `previousGroupId` -> `previousChatId`. Event join adds non-friends to a GROUP chat: keep that as the one exception to "only friends can be added" (a second join of the same user is a no-op since 2026-12-03). With `membersCanAdd`, a member's add in an event chat stays an invite, not a membership. |
| Wake (`S/user/wake/`) | request by `chatId`; for a DIRECT chat the target is the partner. |
| Recap (`S/user/recap/`) | `RecapService`, `RecapChatHabits`, `RecapLogStats`: group by `chatId` and chat type. |
| Media (`S/util/ImageManager.kt`, `AudioManager.kt`, `S/message/MediaRetentionService.kt`) | new files named by message id only; reads try the new name first, then both old names. No rename migration. The retention job reads `groupMessage` to find the file: it must delete the new name and both old names. |
| Pinned chats (`S/user/usermodel/PersonalUserSettings.kt:22, :43`, `UserController.kt:235`) | `PinnedChat(chatId, pinTimePoint)`; reject entries that are not chats of the user. |
| Group extensions (`S/group/groupextensions/`) | keys unchanged; membership checks go through the chat lookup; deleting a chat deletes its extensions as today. |
| `S/core/MainController.kt` | remove or rewrite every startup helper that reads `Group::class` or the old `Message` shape; they cannot map documents in the new shape (none left on 2026-12-03; check again at build time). |
| Profile privacy (`S/user/ProfileAccessService.kt`, `ProfileVisibility.kt`) | co-member lookup over GROUP chats (see Chats above). |
| Skills and docs | `.claude/skills/*` references, `docs/domain-model.html`, `README.md`, `SECURITY_AUDIT.md` after the build. |

### 1.4 Data migration (one shot, before serving)

Execution rules:
- It must run **before** the web server accepts requests. `ApplicationReadyEvent` (`MainController.kt:52`) is too late: a new client could sync in the middle, move its cursor past messages that have no `chatId` yet and never get them. Run it in a bean that finishes during context start, or answer every non-health request with 503 until the marker exists.
- Raw `Document`s only (`mongoTemplate.getCollection(...)`); the Kotlin models are already in the new shape.
- Index pre-step: `auto-index-creation` builds indexes during context start, before the migration. Drop `senderId_version_idx`, `receiverId_version_idx` and the single `receiverId` index first. Keep `sender_client_message_idx` identical.
- Rename pre-step: `auto-index-creation` would also create empty `chats` / `chatmembers` collections (with the new indexes) before the migration runs, and `renameCollection` fails when the target exists. So either drop an **empty** target before the rename (never one with documents), or create the indexes of `Chat` / `ChatMember` by hand after the rename. The old `groupmembers` index names move with the rename: drop the ones whose definition changes (fields renamed), so the new ones can be built.
- Idempotent and resumable: marker document `migrations{_id: "chat_based_v1", step}`; every step uses upserts and `chatId: {$exists: false}` guards.
- Dry run on a `mongodump` copy first; log counts and the run time per step (the run time is the length of the maintenance window); backup before the deploy.
- **Additive for messages** (review 2026-11-13): the migration does not remove `receiverId` / `groupMessage` from messages and does not overwrite the old sender of SYSTEM messages without keeping it (`legacySenderId`). A cleanup release, after stage 2b has run in production for some weeks, removes the old fields. The group collections are renamed in place (user, 2026-12-03), not copied: the rename and the member field renames can be reversed by hand, the full way back is the backup.
- **Verify before the marker is written**: every message has a `chatId` that exists in `chats`; message count before = after + logged orphans; group and member counts before the rename = GROUP chats and their members after; every ACCEPTED friendship has exactly one DIRECT chat with two members. If a check fails: no marker, the server does not serve, the log names the check.
- **Way back**: the backup taken right before the deploy (the group collections are renamed, not copied). Until the new clients are released (client plan section 3.8, step 3) restoring it loses nothing of value: old clients cannot write to the new server, only testers did. After that step there is no way back without losing what was sent since. Because the migration is additive, a wrong step can also be repaired in place (the old fields are still there to compute from).

Steps:
1. Groups -> chats: rename `groups` to `chats` (rename pre-step above), then `updateMany({type: {$exists: false}}, {$set: {type: GROUP, membershipVersion: 0, historyVisibility: FULL}})`. Every other group field (`name`, `description`, `profilePicUpdatedAt`, `expiresAt`, `membersCanAdd`, `creatorId`, `deleted`, `createdAt`, `updatedAt`) stays where it is; a missing `membersCanAdd` reads as `false`.
2. `groupmembers` -> `chatmembers`: rename the collection, then one pipeline update on rows without `chatId`: `userid` -> `userId`, `groupId` -> `chatId`, `role = admin ? ADMIN : MEMBER`, unset `admin`, `muted: false`; keep `joinedAt`, `joinedAtVersion`, `color`.
3. DIRECT chats: pairs = ACCEPTED and BLOCKED friendships, plus every pair found by an aggregate over `messages{groupMessage: false}` on `{min(senderId, receiverId), max(...)}`. Skip pairs of the same user (count and log) and pairs where a user no longer exists. Upsert `chats{type: DIRECT, pairKey}` and two `chatmembers`; each member's `muted` comes from their `FriendshipSetting.muted` (the mute moves from the friendship to the chat member, for both chat kinds; nickname, location, last seen and wake stay on the friendship, they are about the person). PENDING / DECLINED pairs get no chat.
4. Group messages, one pipeline update: `updateMany({groupMessage: true, chatId: {$exists: false}}, [{$set: {chatId: "$receiverId", createdVersion: "$version"}}])`.
5. Direct messages, per pair: `updateMany({senderId: {$in: [a, b]}, receiverId: {$in: [a, b]}, groupMessage: false, chatId: {$exists: false}}, ...)` with the same `$set`.
6. SYSTEM sender: `updateMany({msgType: "SYSTEM", chatId: {$exists: true}}, [{$set: {legacySenderId: "$senderId", senderId: null}}])` (only where `legacySenderId` does not exist yet).
7. Orphans: group messages whose group is missing, direct messages of skipped pairs (incl. self-messages): count, log, delete. Messages and media of groups already marked deleted are purged too.
8. Pinned chats, per user: entries that still have a `group` field: `group == false` -> look up the DIRECT chat by `pairKey(self, chatId)`, drop if none; `group == true` -> keep if the chat exists and the user is a member. Bump `user.updatedAt`.
9. Events: rename `groupId` -> `chatId` and `previousGroupId` -> `previousChatId` (null stays null).
10. Write the marker `done`.

### 1.5 Flaws found during the analysis (status re-checked 2026-12-03)

Ship before stage 2b, each as its own small release (they do not need the new model): F12 and F16 (both need the client, server `Todo.md` "Needs client changes"), F13 (server only). F15 is done, F24 is not needed. F10 is a live bug today (a member who joined a group with more than 400 older messages syncs the same page forever); if stage 2b is more than a few weeks away, give it a stopgap now. Fix the other open ones in the stage 2b release.

| # | Flaw | Status |
|---|---|---|
| F1 | Edit had no sender check and no deleted check | **Fixed** (`MessageService.kt:581-587`) |
| F2 | New group members can fetch pre-join messages and media by id | Open -> visible-to-member rule |
| F3 | Unfriended / blocked users keep full mutation access to direct messages | Open (2026-12-03: `canUserAccessMessage` per message checks only sender or receiver) -> `canSend` for mutations |
| F4 | `answerId` is not checked against the chat (`MessageService.kt:114`, `:223`) | Open: the API test of 2026-12-03 sends an answer to a message of another chat; it is stored, no content of the other message comes back |
| F5 | Adding a user to a group: friendship and user-exists check | Create checks friendship. `ADD_USER` (`GroupService.kt:396`): a member (with `membersCanAdd`) needs the friendship; an **admin skips it** and adds any user id, no user-exists check. Open: decide whether admins may add non-friends |
| F6 | Any member may change group name / description / picture | Kept on purpose. Only the `historyVisibility` toggle is admin-only |
| F7 | A friend can overwrite another user's global description (`UserService.changeUserProfile`) | **Not a flaw** (user, 2026-12-03): friends write a user's `userDescription` on purpose, the owner cannot; the owner only sets their own `userStatus` |
| F8 | Account deletion: hard-deleted messages, only accepted friendships deleted | Leaving groups promotes an admin (`GroupService.leaveAllGroups`), partner links are cleared. Still open 2026-12-03: `deleteAllUserMessages` hard-deletes, only `getFriends` (accepted) rows are deleted, events are not touched (server `Todo.md`) |
| F9 | Group deletion kept messages and media | Mostly fixed 2026-10-26 (`MessageLookupService.deleteAllGroupMessages`, `:159`); legacy media names and orphans are covered by migration step 7 |
| F10 | Endless sync loop: a group joined after the cursor with more than 400 older messages returns the same page forever (`MessageLookupService.kt:92, :115-121`) | Open (unchanged 2026-12-03) -> backfill |
| F11 | Direct socket update was built for the wrong user | **Fixed** (`NotificationService.kt:79`, per-recipient response) |
| F12 | The changing user's other devices get no socket update | Open, needs the client: server `Todo.md` "Needs client changes" (`NotificationService.kt:66, :68`) |
| F13 | `deleteFriendship` deletes the friendship setting by the friendship id (`FriendsService.kt:240`, `UserService.kt:682`) | **Bug**, confirmed 2026-12-03: `deleteFriendshipSettingById` deletes by the setting's own `_id`, but settings get a fresh id and store the friendship in `friendshipId`, so nothing is deleted. Orphans are never read again (a new friendship gets a new id). Fix approved (user, 2026-12-03): cascade delete of the settings with their friendship, by `friendshipId` (server `Todo.md`) |
| F14 | Friend-request push set `requesterId` to the receiver | **Fixed**: `NotificationService.kt:556` sends the requester; `:229` is the placeholder row of a deleted relation, where the viewer is set on purpose (the client needs a non-null value) |
| F15 | Membership check ignores `deleted` (`GroupLookupService.kt:83-86`) | **Fixed** 2026-11-16 (`GroupLookupService.isUserInGroup` also needs a non-deleted group) |
| F16 | Read receipts send one socket frame per message (`MessageService.kt:824`) | Open, needs the client: server `Todo.md` "Needs client changes" |
| F19 | Push payload over 4 KB | FCM handled (`FirebaseService.kt:65, :195`); APNs: still no size handling in `ApnsService` (2026-12-03) |
| F20 | `VersionCounterService.safeWatermark` works for one server instance only | Note, no fix now |
| F23 | Server reads message content: recap stats, image re-encoding | Text-only E2E touches only the recap (section 5) |
| F24 | Startup migrations run after the server accepts traffic (`MainController.kt:52`) | Not a problem (user, 2026-11-16): no runner, one-shot migrations run in `MainController.onStartup` and are removed once they ran on production (server `Todo.md`) |
| F25 | `/users/sync` misses non-friend co-members (`UserService.kt:110`) | Names and pictures: covered by `POST /users/lookup` (2026-11-15). Open for the keys of section 5: either `/users/sync` returns co-members or `/users/lookup` carries the key fields |

---

## 2. Wire contract with the client (proposal; reply with what was built)

| Call | Fields |
|---|---|
| Send text / image / audio / poll | `chatId` instead of `receiverId` + `groupMessage`; everything else unchanged (`messageId`, `msgType`, `content`, `answerId`, `clientMessageId`, `poll`) |
| `MessageResponse` | `messageId, chatId, senderId (nullable), createdVersion, msgType, content, pollResponse, systemEventResponse, answerId, sendDate, lastChanged, deleted, edited, version, readers, reactions, clientMessageId, mediaExpired` |
| `POST /messages/setread` | `chatId`, `timestamp` (the read time, epoch ms; used when within ±1 min of server time, else server time, as today). Marks every unread message of the chat that is visible to the member; `readers: [{userId, readAt}]` unchanged |
| `POST /chats/sync` | request: list of `{id, timeStamp}`; response: `updatedChats`, `leftChats` (ids), `deletedChats` (ids) |
| Chat response | `id, type, name?, description?, updatedAt, profilePicUpdatedAt, createdAt, creatorId?, expiresAt?, membersCanAdd?, membershipVersion, historyVisibility, ownMuted, members: [{userId, joinedAt, role, color}]` (no names: the client resolves user ids through `/users/lookup`) |
| `/chats/create`, `/chats/sync`, `/chats/profilepic/{id}`, `/chats/setprofilepic`, `/chats/settings`, `/chats/changemembers`, `/chats/delete` | replace the `/groups/*` routes of the same name; GROUP only except `/chats/sync`, `/chats/profilepic/{id}` and `muted` in `/chats/settings` |
| `/chats/create` (multipart, as `/groups/create`) | `name`, `memberlist` (comma-separated user ids), `description`, `profilepic` (file), `membersCanAdd` ("true"/"false"), new optional `historyVisibility` (`FULL` / `SINCE_JOIN`, default `SINCE_JOIN`; user 2026-12-03) |
| `/chats/settings` (JSON) | `{chatId, name?, description?, expiresAt?, clearExpiresAt?, membersCanAdd?, muted?, historyVisibility?}`, null = keep. `muted`: any member, both types (own row only). `name`, `description`: any member, GROUP. `expiresAt`, `clearExpiresAt`, `membersCanAdd`, `historyVisibility`: admins, GROUP |
| Refused chat actions | HTTP status + body = exactly the code string (error bodies are plain text today): `CHAT_NOT_FOUND` 404 (unknown or deleted chat), `CHAT_NOT_MEMBER` 403 (send / settings / backfill / read / mutate by a non-member, incl. left or removed), `CHAT_NOT_FRIENDS` 403 (send or mutate in a DIRECT chat without an ACCEPTED friendship), `CHAT_DIRECT_NOT_ALLOWED` 400 (any GROUP-only field or route on a DIRECT chat), `CHAT_ADMIN_ONLY` 403 (admin field by a non-admin). Validation errors stay plain text |
| `GET /chats/{id}/messages?beforeVersion=&limit=` | list of `MessageResponse`, newest first by `createdVersion`; `beforeVersion` exclusive, compared to `createdVersion`, omitted = from the newest; `limit` default 50, max 200; only messages visible to the member; non-member (incl. left) → `CHAT_NOT_MEMBER` |
| `/users/sync` | plus users sharing a chat with me in the simple shape `{id, username, updatedAt, profilePicUpdatedAt (per their visibility), tags (per their visibility), friendShipStatus, requesterId}`; nickname, location, last seen and wake are friend-only and never in it |
| `/messages/sync` | request and paging unchanged; only `MessageResponse` changes. Only chats I am a member of right now: after leaving, nothing more from that chat (the chat moves to `leftChats`) |
| Wake request | `chatId` |
| `PinnedChat` | `{chatId, pinTimePoint}` |
| Socket | `chatchange` `{chat, deleted, left}` replaces `groupchange`; `left = true` when the receiving user left or was removed (same meaning as `leftChats`) |
| `EventResponse` | `chatId` and `previousChatId` instead of `groupId` and `previousGroupId` |
| Push `_class = message` | `msgId, senderName, messageType, chatId, chatType, chatName, content, senderId, reaction, sendDate, answerId`; `chatName` is `""` for DIRECT |
| Push `_class = wake` | `chatId`, `chatName` instead of `groupId`, `groupName` |

---

## 3. Release

1. Backup. Dry-run the migration on a copy.
2. The client submits Android and iOS and holds both after approval (Play managed publishing, App Store manual release). Then: backup, deploy (the migration runs before serving), release both store versions and the desktop build at once. Details and the old-client check: client plan section 3.8.
3. Smoke test with the new client build: sync on a fresh install, send in a DIRECT and a GROUP chat, join a group with a long history (backfill), unfriend and re-friend (same chat comes back), leave a group (the chat disappears on the client; the read-only view comes with client phase 2c).

## 4. Decisions that bind the server (user)

- DIRECT chat with a non-friend: hidden on the client, sending refused by the server (2026-10-10).
- New groups `SINCE_JOIN`, migrated groups `FULL`, toggle admin-only (2026-10-10).
- Group metadata: any member (2026-10-10).
- No DM to group conversion (2026-10-10).
- No min-version gate (2026-10-10); old versions unsupported (2026-11-05).
- Mute per chat member, private, server skips the push (2026-10-10).
- Group deletion deletes messages and media (2026-10-10).
- Self-DM legacy messages are deleted as orphans (2026-10-10).
- Group extensions keep `ownerType` + `ownerId` (2026-11-12).
- `groups` / `groupmembers` are renamed to `chats` / `chatmembers` with their documents kept, classes renamed to `Chat` / `ChatMember`; a direct chat is a chat with `type: DIRECT` and 2 members (2026-12-03).
- Mute moves to the chat member row for both kinds; nickname, location, last seen and wake stay on the friendship (2026-12-03).
- Extensions in direct chats: not now (2026-12-03).
- `membersCanAdd`: members may add their own friends; in an event's chat that only invites them to the event (2026-11-27).
- The creator may pick `historyVisibility` at `/chats/create`, default `SINCE_JOIN` (2026-12-03).
- Left chats keep a gap (2026-12-03): messages sent between a member's last sync and the leave / removal are not delivered; no backfill for former members (`CHAT_NOT_MEMBER`), no `leftAtVersion`.
- Who sees a picture or tags (`PUBLIC` / `FRIENDS_AND_GROUPS` / `FRIENDS`) is the owner's choice per setting (2026-11-15, tags per tag group 2026-12-03).
- E2E keys per account, not per device, although a device registry exists now (2026-11-12).

---

## 5. Stage 3, Phase 0: fields, key endpoints, share store, backup store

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
