## Webseite
https://schneaggchat.lerchenflo.eu/

# SchneaggchatV3server
Schneaggchat server for v3

# How to build
## Server
There are two docker - setups included: The one in the main structure for Localhost execution, and one in the server_docker folder for executing on a remote server (this one pulls the github repository during build). Just clone the project and Use the Dockerfile and docker-compose.yaml to start the server. 

## Localhost
* Install docker desktop (Windows), Install docker (linux) and sudo systemctl start docker
* Open project in Intellij Idea Ultimate (Basic version does not support Docker execution)
* Add run configuration
    * Top Right Center -> Current file dropdown -> Edit Configurations
    * Add new run configuration -> Docker compose
    * Name: Localhost(Title where the "Current File" text is)
    * Select compose file (./docker-compose.yml)
    * Modify dropdown -> Build -> select Always (Always rebuild for the changes to take effect)
    * Press ok
* Ready to build!

## Update script (remote server)
`server_docker/githubupdater.sh` builds the newest commit and restarts the server, but only when GitHub has a new one. At its top, set `BRANCH`: `main` on the production server, `beta` on the test server, and `PROJECT_DIR`, the folder with `docker-compose.yml` and `Dockerfile`. Run it by hand or with cron.
* The Dockerfile only builds through this script, because it needs the commit. A first start on a new server goes through it too
* To build the same commit again (e.g. after a change of the Dockerfile), delete `updater/last-commit.txt` first
* The Gradle downloads (about 600 MB) stay on the server between two builds. `--no-cache` and `docker builder prune` delete them

## Update from the admin page (remote server)
"Update anfordern" on the admin page only sets a key in Redis. `server_docker/update.sh` on the server picks it up and runs the update script of the server:
* Copy `update.sh` into the folder with `docker-compose.yml`
* Set `UPDATE_SCRIPT` at the top of `update.sh` to the script that builds and restarts the server (default `./githubupdater.sh`). It must end on its own and ask nothing
* Run `bash update.sh` once by hand: no output means it works and there is no request
* Add the cron line (`crontab -e`, a user who may use docker): `*/5 * * * * bash /path/to/update.sh`

The result is in `update.log` next to the script, including whether the app answers after the update. Nothing is rolled back and no backup is made: run `backup.sh` before a release with a data migration.

## MongoDB user of the app (remote server)
The app logs in to MongoDB with its own user that may only use the database `db`. It has to be created once per server, before the app uses it:
1. Make a backup: `bash backup.sh`
2. Add `MONGODB_APP_USERNAME=schneaggchat_app` and `MONGODB_APP_PASSWORD=` (from `openssl rand -hex 32`) to `.env`
3. Take over `docker-compose.yml`. Its outside port `8083` must be the one Nginx forwards to on this server, else change it. Keep the `image:` line of the database this server has now (see "MongoDB version"). Then restart only the database: `docker compose up -d schneaggchat_db`
4. Create the user, it prints `{ ok: 1 }`:
```bash
docker compose exec schneaggchat_db sh -c 'mongosh --quiet admin -u "$MONGO_INITDB_ROOT_USERNAME" -p "$MONGO_INITDB_ROOT_PASSWORD" --eval "db.createUser({ user: process.env.MONGODB_APP_USERNAME, pwd: process.env.MONGODB_APP_PASSWORD, roles: [{ role: \"readWrite\", db: \"db\" }] })"'
```
5. Start the rest: `docker compose up -d --remove-orphans`

If the app does not start, put the old `docker-compose.yml` back and run `docker compose up -d`. The root user stays as it was, `backup.sh` uses it.

## MongoDB version (remote server)
Servers, tests and the local setup use the same version. The database only starts on data of the version right before it, so 8.2 goes to 9.0 through 8.3. Show the running version: `docker compose exec schneaggchat_db mongod --version | head -1`

From 8.2 to 9.0, one server after the other:
1. Make a backup: `bash backup.sh`. After step 3 it is the way back to 8.2
2. Set `image: mongo:8.3` under `schneaggchat_db`, then `docker compose up -d`
3. Switch the data to 8.3, it prints `{ ok: 1 }`. Do not go on without it:
```bash
docker compose exec schneaggchat_db sh -c 'mongosh --quiet admin -u "$MONGO_INITDB_ROOT_USERNAME" -p "$MONGO_INITDB_ROOT_PASSWORD" --eval "db.adminCommand({ setFeatureCompatibilityVersion: \"8.3\", confirm: true })"'
```
4. Set `image: mongo:9.0`, then `docker compose up -d`, and check the app
5. Only after some weeks without problems, because it makes going back harder: the command of step 3 with `9.0` instead of `8.3`

## Fast build without docker (Just for compile errors)
* On the right side click on Gradle -> Tasks -> application -> bootRun
* Main Project is now shown in the run config and can be used

## Port
The server will run on port 8080

## Tests
`scripts/docker-test/run.sh` runs everything against throwaway containers (it never touches `mongodb_data` or the compose stack). `run.sh unit`, `run.sh e2e` and `run.sh api` run one part:
* `unit`: `./gradlew test` (needs the Mongo container, which the script starts)
* `e2e`: `e2e.py`, message delivery over sockets and push attempts (Firebase and APNs are not configured, so it proves the push was tried, not that it arrived)
* `api`: `api_test.py`, calls every controller route with every field. It fails on a 5XX, an unexpected status, an unexpected `ERROR` log line and on a route it never calls, so a new endpoint must be added there.

`api_test.py` is written as an attacker as much as a user. Besides the normal flows it tries to break the rules:
* Message privacy first: outsiders read, edit, react to, delete, vote on and download media of other chats; spoofed sender ids, stolen client message ids, answers into other chats; socket frames and sync pages are checked for foreign content.
* Group members: non-admins removing, promoting and demoting; removed members writing; leaving, last admin, last member.
* Events: strangers and uninvited friends joining, answering and syncing; non-creators editing, detaching and deleting; full events; unfriending hides friends-only events.
* Profiles and locations: friends and strangers changing another user's profile, email takeover, nicknames, settings and email never in another user's data; live locations only to friends they are shared with, only the shared fields.
* Sessions and tokens: ending another user's session, refresh with wrong or logged-out tokens, password and username changes; every protected route with no, broken, forged, unsigned and refresh tokens; every admin route as a normal user.
* Tags, friend requests and chat extensions with their edge cases. Games are only smoke-tested.

Chats are addressed through a few helpers (`dm()`, `group_chat()`, `message_body()`, `send_text()`, `mark_read()`, `synced_messages()`); every message route takes a `chatId`.


# Features

# API Endpoints

## Authentication
| Method | Endpoint | Description | Parameters |
| :--- | :--- | :--- | :--- |
| `POST` | `/auth/register` | Register a new user | **Multipart/Form-Data**:<br>`username`: String<br>`password`: String (8+ chars, 1 digit, 1 upper, 1 lower)<br>`email`: String<br>`birthDate`: String<br>`profilepic`: File |
| `POST` | `/auth/login` | Login user with the username or the email address (any case, also unverified), both in the `username` field. Failed logins count per account, no matter which of the two was used. Sends a "new login" alert mail (device, IP, client, active sessions) to the account's verified email, at most once per 10 min | **Body**:<br>`username`: String<br>`password`: String<br>`deviceName`: String<br>`deviceType`: `ANDROID`/`IOS`/`DESKTOP`/`WEB` |
| `POST` | `/auth/refresh` | Refresh access token | **Body**:<br>`refreshToken`: String |
| `POST` | `/auth/logout` | End this device's session (invalidates the refresh token) | **Body**:<br>`refreshToken`: String (optional)<br>`notificationToken`: String (optional)<br>`isAndroid`: Boolean (required with `notificationToken`)<br>`allDevices`: Boolean (default `false`, needs a valid access token when no refresh token is sent) |
| `GET` | `/auth/verify_email` | Verify email address | **Query**:<br>`token`: String |
| `POST` | `/auth/send_delete_email` | Send account deletion email | **Query**:<br>`email`: String |
| `GET` | `/auth/delete_account` | Delete account via token | **Query**:<br>`token`: String |

## Chats
Every conversation is a chat: `DIRECT` (two users, one per pair, it outlives the friendship and is read-only without an ACCEPTED friendship) or `GROUP`. Members are rows in `chats_members` (`role` `ADMIN`/`MEMBER`, `muted`, `joinedAt`, `joinedAtVersion`). `historyVisibility`: `SINCE_JOIN` (default, also every group from before the chat model) shows a member only messages created after their join; `FULL` shows the whole history (DIRECT chats, the chat created for an event, or picked at create). Refusals answer the code as body: `CHAT_NOT_FOUND` 404, `CHAT_NOT_MEMBER` 403, `CHAT_NOT_FRIENDS` 403, `CHAT_DIRECT_NOT_ALLOWED` 400, `CHAT_ADMIN_ONLY` 403. Every change answers with the changed chat as `/chats/sync` would send it (`/chats/delete` answers empty), also when nothing changed.

| Method | Endpoint | Description | Parameters |
| :--- | :--- | :--- | :--- |
| `POST` | `/chats/create` | Create a GROUP chat (only own friends as members) | **Multipart/Form-Data**:<br>`name`: String<br>`memberlist`: comma-separated user ids<br>`description`: String<br>`profilepic`: File<br>`membersCanAdd`: Boolean<br>`historyVisibility`: `FULL`/`SINCE_JOIN` (optional, default `SINCE_JOIN`)<br>**Answer**: the chat |
| `POST` | `/chats/sync` | Chats of the user | **Body**:<br>List of `{ id: String, timeStamp: String }`<br>**Answer**: `updatedChats`, `leftChats` (ids), `deletedChats` (ids) |
| `GET` | `/chats/{id}/messages` | Older messages (scroll-up backfill), newest first by `createdVersion`, tombstones left out; fewer than `limit` = start of the history | **Query**:<br>`beforeVersion`: Long (optional, exclusive)<br>`limit`: Int (default 50, max 200) |
| `GET` | `/chats/profilepic/{id}` | Picture of a GROUP chat (members) | **Path**:<br>`id`: String |
| `POST` | `/chats/setprofilepic` | Change the picture (any member, GROUP) | **Multipart**:<br>`chatid`: String<br>`profilepic`: File<br>**Answer**: the chat |
| `POST` | `/chats/settings` | Change settings (partial, null = unchanged) | **Body**:<br>`chatId`: String<br>`muted`: Boolean? (own row, both types)<br>`name`, `description`: String? (every member, GROUP)<br>`expiresAt`: Long?, `clearExpiresAt`: Boolean?, `membersCanAdd`: Boolean? (admins, GROUP)<br>**Answer**: the chat |
| `POST` | `/chats/changemembers` | Add (own friends; admins, or members with `membersCanAdd`), remove, make / revoke admin, leave (remove oneself) | **Body**:<br>`action`: `ADD_USER`/`REMOVE_USER`/`MAKE_ADMIN`/`REMOVE_ADMIN`<br>`chatId`: String<br>`userId`: String<br>**Answer**: like `/chats/sync`: the chat in `updatedChats`; the caller left: its id in `leftChats`, as the last member in `deletedChats` |
| `DELETE` | `/chats/delete` | Delete a GROUP chat (admins) | **Query**:<br>`chatid`: String |
| `POST` | `/wake` | Wake the partner (DIRECT) or the members (GROUP) | **Body**:<br>`chatId`: String<br>`reason`: String (optional) |

## Messages
| Method | Endpoint | Description | Parameters |
| :--- | :--- | :--- | :--- |
Every write answers the full message row (`version`, `createdVersion`; a delete answers the tombstone). `createdVersion` is set once at insert (age order, visibility), `version` changes with every edit, reaction, read or delete (sync cursor). A retried send with the same `clientMessageId` answers the stored message.

| Method | Endpoint | Description | Parameters |
| :--- | :--- | :--- | :--- |
| `POST` | `/messages/send/text` | Send a text message | **Body**:<br>`chatId`: String<br>`msgType`: `TEXT`<br>`content`: String<br>`answerId`: String (optional, must be visible to the sender)<br>`clientMessageId`: String |
| `POST` | `/messages/send/image` | Send an image message, stored as uploaded (full resolution, EXIF/GPS kept) | **Multipart**:<br>`image`: JPEG, PNG or GIF, at most 6 MB (else 413 "File too large") and 100 MP<br>`request`: JSON like /send/text |
| `POST` | `/messages/send/audio` | Send a voice message | **Multipart**:<br>`audio`: m4a<br>`request`: JSON like /send/text |
| `POST` | `/messages/send/poll` | Send a poll | **Body**: like /send/text plus `poll` |
| `POST` | `/messages/pollvote`, `/messages/polloption/delete`, `/messages/edit/poll` | Vote / add an option, delete an option, edit a poll | **Body**: `messageId` and the poll change |
| `POST` | `/messages/react` | Toggle an own reaction (same emoji again removes it) | **Body**:<br>`messageId`: String<br>`content`: String |
| `GET` | `/messages/images/{id}` | Image of an image message, content type of the stored file | 410 "Media expired" once `mediaExpired` (60 days after sending) |
| `GET` | `/messages/audios/{id}` | Audio of a voice message | 410 "Media expired" once `mediaExpired` (60 days after sending) |
| `GET` | `/messages/initial` | Fresh install: the newest 100 visible messages of every chat, tombstones left out, plus the `cursor` for the first sync | — |
| `GET` | `/messages/sync` | Changes since a version, tombstones as rows, only chats the user is in now; on the last page `newVersion` is the safe watermark | **Query**:<br>`since`: Long (default 0)<br>`page_size`: Int (default 400)<br>**Answer**: `updatedMessages`, `newVersion`, `moreMessages` |
| `POST` | `/messages/setread` | Mark every visible unread message of a chat read (every member, also in a read-only DIRECT chat); members' devices get `messageschange` | **Query**:<br>`chatid`: String<br>`timestamp`: Long |
| `POST` | `/messages/edit` | Edit a message | **Body**:<br>`messageId`: String<br>`newContent`: String |
| `DELETE` | `/messages/delete` | Delete an own message; answers the tombstone (content cleared, media deleted) | **Query**:<br>`messageid`: String |

## Users
A change of a user row (those with an **Answer** below) answers with the changed row as `/users/sync` would send it to the caller (`updatedAt` included), also when nothing changed: the own row (`_class` `self`), a friend (`friend`) or anyone else (`simple`). 409 "The user changed at the same moment": the change is saved, but the other user's row is gone.

| Method | Endpoint | Description | Parameters |
| :--- | :--- | :--- | :--- |
| `POST` | `/users/verificationemail` | Send verification email | *(Auth Token Required)* |
| `POST` | `/users/setfirebasetoken` | Set Firebase token | **Query**:<br>`token`: String |
| `POST` | `/users/changeusername` | Change username | **Body**:<br>New Username (String)<br>**Answer**: the own row |
| `POST` | `/users/changepassword` | Change password | **Body**:<br>`oldPassword`: String<br>`newPassword`: String |
| `POST` | `/users/sync` | Sync users contact data | **Body**:<br>List of `{ id: String, timeStamp: String }`<br>**Answer**: `updatedUsers`, `deletedUsers` (ids) |
| `GET` | `/users/profilepic/{id}` | Get user profile picture | **Path**:<br>`id`: String |
| `POST` | `/users/setprofilepic` | Set user profile picture | **MultiPart**:<br>`file` (implicit in body)<br>**Answer**: the own row |
| `POST` | `/users/changeprofile` | Change user profile details | **Body**:<br>`userId`: String<br>`newDescription`: String (Optional)<br>`newStatus`: String (Optional)<br>`newPhoneNumber`: String (Optional, empty clears it)<br>**Answer**: the own row, or the friend's |
| `GET` | `/users/availableusers` | Search or list available users (everyone without a friendship row), with their visible tags | **Query**:<br>`searchterm`: String (Optional)<br>`tagids`: String, repeatable, max 20 (Optional, see [Tags](#tags-über-mich)) |
| `POST` | `/users/addfriend/{id}` | Send friend request | **Path**:<br>`id`: String<br>**Answer**: the other user's row (pending, or the friend row when this accepted a request) |
| `POST` | `/users/denyfriend/{id}` | Deny friend request | **Path**:<br>`id`: String<br>**Answer**: like `/users/sync`: the simple row in `updatedUsers` while both share a chat, otherwise the id in `deletedUsers` |
| `POST` | `/users/removefriend/{id}` | Remove a friend | **Path**:<br>`id`: String<br>**Answer**: like `/users/denyfriend` |
| `POST` | `/users/sharelocation` | Set per-friend live-location sharing (full replace) | **Body**:<br>`friendId`: String<br>`share`: Boolean<br>`shareSpeedHeading`: Boolean<br>`shareSnailTrail`: Boolean (default false)<br>**Answer**: like `/users/sync`: the friend's row, plus the own row when its `locationShared` flips |
| `POST` | `/users/setwakepermission` | Set whether a friend may wake the caller | **Body**:<br>`friendId`: String<br>`allowWake`: Boolean<br>**Answer**: the friend's row |
| `POST` | `/users/setwakeglobal` | Master switch: while off, nobody can wake the caller | **Body**:<br>`enabled`: Boolean<br>**Answer**: the own row |
| `POST` | `/users/settings` | Change the own synced settings (partial, null = unchanged) | **Body**:<br>the changed settings, e.g. `theme`: String<br>**Answer**: the own row |

> **Note:** The global location master switch is set via `POST /users/changeprofile` with `newLocationShared: Boolean`. Sending/receiving live locations themselves happens over the **WebSocket** — see [Live Location](#live-location) below.

## Tags ("Über mich")

One profile system: hobbies, languages, work, relationship, "looking for" and gender are all **tags** in one
shared catalog. Full contract and decisions: [`docs/done/TAGS_SERVER_PLAN.md`](docs/done/TAGS_SERVER_PLAN.md).

| Method | Endpoint | Description | Parameters |
| :--- | :--- | :--- | :--- |
| `GET` | `/tags/sync` | Catalog delta sync (version watermark, tombstones with `mergedIntoId`) | **Query**:<br>`since`: Long (default 0)<br>`page_size`: Int (default 500) |
| `POST` | `/tags/create` | "Add X": a new tag directly below a group that allows user tags, or below a branch of one; an existing name returns that tag; 30 per day, admins without limit | **Body**:<br>`parentId`, `nameEn`: String<br>`nameDe`, `nameIt`, `nameDeAt`: String (Optional) |
| `GET` | `/tags/user/{id}` | One user's tags for the user popup, as the caller may see them | **Path**:<br>`id`: String |
| `POST` | `/tags/mine` | Replace the caller's own tags (whole list) | **Body**:<br>`tags`: List of `{ tagId, level?, note?, favourite, partnerId?, linkedTagIds, renew }` |

- **Groups** are the catalog entries without a parent. Their `group` rules come with the catalog: `kind`
  (`NORMAL`, `RELATIONSHIP`, `LOOKING_FOR`, `GENDER`), `selection` (`ONE`/`MANY`), `levels`, `userCreatable`,
  `defaultVisibility`, `forProfile`, `forEvents`. Normal groups nest at most one level: group → branch (an entry
  directly below a group with tags below it, e.g. Sport → Wintersport) → tag; a branch is picked like a tag and
  matches every tag below it. The fixed kinds are flat and never used for events.
- **Levels**: one shared scale (`PRO`, `ADVANCED`, `BEGINNER`, `WANTS_TO_LEARN`, `INTERESTED`), required in groups
  with levels and absent in the others.
- **Relationship**: a tag may name a friend as `partnerId`; others see it only when both name each other.
  Unfriend, block and account deletion remove the link on both sides.
- **Looking for**: an entry links up to 5 tags of normal or gender groups and expires 30 days after it was
  added or renewed (server time); expired entries are hidden from everyone but the owner.
- **Privacy**: `settings.tagVisibility` holds the user's choice per group (`PUBLIC`, `FRIENDS_AND_GROUPS`,
  `FRIENDS`); a group without a choice uses its `defaultVisibility`. Applies to sync rows, `userchange`,
  search results and the popup.
- **Search**: `tagids` of different groups combine with AND, of one group with OR. A user matches by their
  own visible tags, or by one visible looking-for entry (entry + linked tags). A gender filter only matches the
  user's own visible gender tag, never a gender linked to a looking-for entry.
- **Events** carry `categoryId` (a group with `forEvents`), up to 10 `tagIds` and `targetLevels`. Creating a public
  event pushes users with a matching tag and, with `publicEventPush` `ALL`, users with a notification area around
  the event (`publicevent` socket, `public_event` push, see "Location-based notifications").
- **Admin** (`/chefdev` tab "Tags"): translate, add, move, merge, delete, group rules; every change is broadcast
  as `tagcatalogchange`.
- Seed: `src/main/resources/seed/tags.json`, inserted on startup for missing ids only.

### Location-based notifications

- `settings.notificationAreas`: up to 10 shapes the user drew (3-100 points, a name, on/off, features `RADAR`
  / `EVENTS`). The live position is never used. Plan: `docs/done/LOCATION_NOTIFICATIONS_SERVER_PLAN.md`.
- Per feature: no area ticked for it = from everywhere; ticked areas all off = nothing; else only places inside
  an enabled ticked area. Rule: `user/notificationareas/NotificationAreaService.kt` (`NotificationAreaRules`).
- Radar / police pushes (`mapSightingPush`) and the public event push (`publicEventPush` `OFF` / `HOBBIES` /
  `ALL`) name the matching area (`areaName`).

## Live Location

Live location started as a simple HTTP poll that only carried `lat`/`long`. It is now a richer,
privacy-gated feature delivered entirely over the **WebSocket**. This section documents everything
added since then.

### What a location carries

A location update is `lat` + `long` (mandatory) plus optional driving telemetry — all nullable, so a
client that only has coordinates still works:

| Field | Type | Notes |
| :--- | :--- | :--- |
| `lat`, `long` | Double | Mandatory. |
| `speed` | Double? | meters/second, 0–120. |
| `heading` | Double? | degrees, 0–360 (0 = north). |
| `altitude` | Double? | meters above sea level, −500–9000. |
| `batteryLevel` | Int? | percent, 0–100. |

On every update the server also computes the user's **distance traveled in the last 24h** (great-circle
sum of consecutive points, with a small jitter guard), stored alongside the point.

### Sharing model (two gates + per-field control)

A friend sees your location only if **both** gates pass:

1. **Global master switch** — `User.locationShared`, set via `POST /users/changeprofile`
   (`newLocationShared`). If off, you share with nobody.
2. **Per-friend toggle** — `FriendshipSetting.shareLocation` toward that friend, set via
   `POST /users/sharelocation`.

Once a friend may see your location, the individual fields are controlled per friend:

| Field | Control | Default |
| :--- | :--- | :--- |
| coordinates, time | always shared once visible | — |
| **altitude, battery, 24h distance** | always shared once visible (not toggleable) | on |
| **speed + heading** | per-friend `shareSpeedHeading` (one toggle for both) | off |
| **snail trail** | per-friend `shareSnailTrail` | off (false) |

`shareSnailTrail` semantics: **`false`** = no trail, **`true`** = the full retained history (last
24h, bounded by the location TTL). Within that window the trail is sampled at **at most one point per
minute**, and a minute's point is only emitted when the user moved **more than 10 m** from the
previous emitted point (so a stationary user yields ~no trail), read from history the server already
keeps (no extra storage). Each snail-trail point also carries speed/heading, gated by the same
`shareSpeedHeading` toggle.

`POST /users/sharelocation` is a **full replacement** of one friend's settings — send all of
`share`, `shareSpeedHeading`, `shareSnailTrail` every time. The current values are echoed back on
`POST /users/sync` in each `FriendUserResponse` (`shareLocation`, `shareSpeedHeading`,
`shareSnailTrail`) so the client can render the settings screen.

### WebSocket transport

Connect to **`/ws`** with the access token in the handshake header: `Authorization: Bearer <token>`
(invalid/missing → connection rejected with 403). All frames are JSON with a `_class` discriminator.

**Inbound (client → server)** — push your own current location:

```json
{ "_class": "locationupdate", "lat": 48.2082, "long": 16.3738,
  "speed": 12.5, "heading": 270.0, "altitude": 180.4, "batteryLevel": 73 }
```

Identity is taken from the authenticated socket session — there is no `userId` field and you can only
ever write your own location. Invalid frames (bad coordinates/telemetry) are dropped silently.

**Outbound (server → client):**

| `_class` | When | Payload |
| :--- | :--- | :--- |
| `friendlocationchange` | a friend you can see moved (~every 5s) | `{ "friend": FriendLocationPayload }` — live position only, **no trail** |
| `snailtrailpointadded` | a friend's trail advanced (at most once/min, only while moving) | `{ "userId": "665f1...", "point": SnailTrailPointPayload }` |
| `friendlocationssnapshot` | once, right after you connect (initial load) | `{ "friends": [FriendLocationSnapshot, ...] }` |

The live position and the trail are delivered separately so the every-5s update stays small: the
client moves a friend's marker on every `friendlocationchange`, appends to that friend's trail polyline
on each `snailtrailpointadded`, and seeds both from the snapshot on connect.

`FriendLocationPayload` (live position):

```json
{
  "userId": "665f1...",
  "coordinates": { "lat": 48.21, "long": 16.37 },
  "locationTime": 1750000000000,
  "speed": null,
  "heading": null,
  "altitude": 180.4,
  "batteryLevel": 73,
  "distanceTraveled24h": 15234.7
}
```

`SnailTrailPointPayload`: `{ "coordinates": {lat,long}, "locationTime": Long, "speed": Double?, "heading": Double? }`.

`FriendLocationSnapshot` (one per friend in the snapshot): `{ "position": FriendLocationPayload, "snailTrail": [SnailTrailPointPayload, ...] }`.

Any field the friend hasn't opted to share is `null` (and `snailTrail` is empty if they don't share a
trail). `locationTime` is epoch millis; `userId` is a hex string.

> **Migration note (snail trail delivery):** the snail trail is no longer bundled into every live
> update. The every-5s `friendlocationchange` carries position only; the trail arrives as the full set
> in `friendlocationssnapshot` on connect and then one point at a time via `snailtrailpointadded`.
>
> **Migration note:** the old `POST /users/locations` HTTP endpoint has been **removed**. Clients now
> push via `locationupdate` and receive friends' locations via `friendlocationssnapshot` (on connect)
> + `friendlocationchange` (live). Note `/ws` is not behind the HTTP rate limiter, and live updates are
> delivered to a user's first active connection.

## General
| Method | Endpoint | Description | Parameters |
| :--- | :--- | :--- | :--- |
| `GET` | `/public/test` | Health check | - |
