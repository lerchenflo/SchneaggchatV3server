# Chat extensions (was: group extensions)

Status: built 2026-12-05 (contract confirmed by the client and the user; the 3.1.0 client starts from an empty database, so the message re-delivery is only a safety net). Docker test green: unit, e2e 25/25, API 0 problems, migration test (VOLUME=0) incl. crash test. Ships with the chat-based release (3.1.0, forced update).

## Decisions (user 2026-12-05)

- "Group extensions" become "chat extensions" everywhere: code, API, socket, system message codes, database.
- They also work in DIRECT chats, with the group rules minus admins.
- The client renames all "group extension" texts.

## Owner fields: `ownerType` + `ownerId` -> `chatId`

Today an extension points at its group with two fields:

- `ownerType`: always `GROUP`. It was a placeholder, so a later FRIENDSHIP (1:1) owner would not need a rename.
- `ownerId`: the id of that group, which since the migration is the group's chat id.

1:1 chats are now chats too, so a single `chatId` covers both kinds: the chat itself says whether it is DIRECT or GROUP. `ownerType` and the `ExtensionOwnerType` enum go away, and `ownerId` becomes `chatId`, with the same value. Existing extensions keep their ids and point at the same chat.

## API (old -> new)

| Old | New |
|---|---|
| `/groupextensions/upsert`, `/delete`, `/items/upsert`, `/items/delete`, `/sync` | `/chatextensions/...` (same params and bodies) |
| request and response `ownerType`, `ownerId` | `chatId` |
| socket `groupextensionchange` | `chatextensionchange` |
| system codes `GROUP_EXTENSION_CREATED/RENAMED/DELETED` | `CHAT_EXTENSION_CREATED/RENAMED/DELETED` |
| `GroupExtensionType` | `ChatExtensionType` (values unchanged) |

## Rules

- GROUP: unchanged. Every member creates, renames and writes items. An extension is deleted by its creator or an admin; an item by its creator, the extension creator or an admin.
- DIRECT: both partners create, rename and write items. An extension is deleted by its creator; an item by its creator or the extension creator. All four types are allowed; a split is between the two partners.
- Read-only DIRECT (unfriended, blocked, partner deleted): the extensions stay visible, and every write answers `CHAT_NOT_FRIENDS`.
- Sync covers every chat of the user. The extensions of a left group come back as deleted (unchanged).

## Data migration (server start, own marker `chat_extensions_v1`, after `chat_based_v1`)

1. Rename the collection `group_extensions` to `chat_extensions` and rebuild its indexes.
2. In every extension, rename `ownerId` to `chatId`, remove `ownerType`, and set the type alias to `chatextension`.
3. Rewrite the codes in system messages from `GROUP_EXTENSION_*` to `CHAT_EXTENSION_*`, each with a new `version`, so `/messages/sync` delivers them again.
4. Rename the log types `GROUP_EXTENSION_*` to `CHAT_EXTENSION_*`.
5. Check before marking done: no old collection with documents, no `ownerId`, no old codes. A failed check stops the start.

Every step can be run again safely and resumes after a crash. The migration runs on the debug server and on production.

## Steps

1. Pure rename of classes and the package (`chat/extensions`), no logic change.
2. New API names and `chatId`.
3. DIRECT support (rules above).
4. Migration class.
5. Tests: API test (routes, DIRECT cases, refusals); migration test (seeds extensions with the old server and checks the result).
6. Docs: README, domain model, security audit L-9, roadmap plan.
