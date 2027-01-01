# Todo

Collected follow-ups and checks for the server, so no thought gets lost. Each item names where it came from. Delete an item once it is done or rejected. Plans that are completely done are in `docs/done/`.

---

## Next up (one task at a time)

Source: user 2026-12-06: never two tasks at once. Order: user 2026-12-07.

**Trained computer players**

- [ ] Jass (`docs/jass-bot-rules-plan.md`): built, left are test matches against good players.
- [ ] Tarock (`docs/tarock-agent-plan.md`; user, 2026-12-24): the trained net plays on the server with three levels like Jass (`botLevel`), hard beats the old `TarockBrain` by 22 points a round (two and two). The app shows the setting already. The old player is out of the server and the full test run was green (2026-12-26); how to train: `docs/card-ai-training.md`. Left: the test matches. The night to 2026-12-26 brought 2 to 4 more points alone against three, so longer training of this net brings less and less. Weak spot is Solorufer. Goal: professional players shall be astonished by it. Beating the old bot says little about that: let them play test matches and collect the rounds where the bot did something they find wrong.
---

## Website: against AI slop

- [ ] **Say on the website that Schneaggchat is the place without AI content** (user, 2027-01-01; small, agree on the texts with the user first). Instagram and TikTok are full of AI-generated content. Schneaggchat wants none of that: no AI content, no AI chats, nothing with AI in the app.
  - The code itself is written with the help of AI (user: "just the coding here"). So the text must not claim "made without AI"; decide whether the page says this openly.
  - **Rule for users** (user, 2027-01-01): whoever shares too much AI content can be blocked and their content deleted. It has to be written down in the privacy policy "or somewhere". A rule of conduct belongs in terms of use, the privacy policy only says which data is processed for it, so decide the place first. Also open: what counts as "too much", who decides, whether there is a warning first, whether it covers private chats or only public things (events, map, profile pictures), and how a user can object.
  - Needed for the rule (checked 2027-01-01): the website has no terms of use page yet, and I found no way for an admin to block an account, only users blocking each other (`FriendsService.blockUser`) and deleting an account. So the rule needs an admin block and deleting a user's content as well.
  - Check before writing: Jass, Tarock and Schneaggo have trained computer players (`docs/card-ai-training.md`), so "no AI at all" would be open to attack. And nothing stops users from sending AI pictures, so promise only what Schneaggchat itself does.
  - Keep the tone of the other app texts: an alternative with many features, never "the best".
  - New texts only in `strings-de.xml` and `strings-en.xml`, `<lastmod>` of the changed page in `sitemap.xml`.

## Releases: one section per version

Source: user 2026-12-19 and 2026-12-20. Every version gets its own section, newest first, and goes out only when its features are completely implemented, server and app. Only the user merges `beta` into `main`.

Every section starts with **Breaking**: does the change break the newest released app? Older apps don't count, there is no backwards compatibility (user, 2026-12-20: nobody uses an app before 3.1.2).

- **NO**: the server can be updated alone, before the app.
- **YES**: don't update production before the new app is out or goes out with it. What breaks is listed with the first app version that works.

Every change that breaks a released app goes into the list in the same commit.

### Release 3.1.3 (in work)

**Breaking: YES, once somebody sends a file** (`chat-35`; accepted by the user in the app's `docs/files-and-view-once-plan.md`). From then on app 3.1.2 and older get no new messages at all until they update. The server alone can still be updated before the app: nothing breaks as long as no new app sends a file. So warn users and testers before the first file. Everything else is not breaking (checked 2026-12-22 against the code of app 3.1.2).

App side: "Release 3.1.3" in the app's `todo/Todo.md`.

| Change | Breaks app 3.1.2? | What 3.1.2 does |
|---|---|---|
| An event without an end date stays until 8 hours after its start | No | Shows it in the list and on the map. Its badge and answer wall still stop at the start |
| `POST /events/upsert`: 400 "The group's delete timer is already over" | No | Shows its general error, the edit window stays open. Rare |
| Leaving an event's chat after the start keeps the place | No | Counts the same way already |
| `POST /events/participation`: "going" on a full event with a group gets 400 "Event is full" | No | Joins such events instead of only answering |
| Old startup migrations removed | No | Nothing changes for the app |
| Old message fields `receiverId`, `groupMessage`, `legacySenderId` deleted from the database at the first start | No | Never got them, it uses `chatId` |
| `POST /users/settings` ignores `lastContributePopupShown` and `lastDismissedAnnouncementId` outside of `seen` | No | Sends both only inside `seen` |
| New game `SCHNEAGGGUESS` (own routes, optional `regionId` / `dailyDay` on the score routes) | No | Never calls it, its own game scores work as before. The global ranking counts the new game too, so points and places in it can move |
| New game `SNAIL_RUSH` (solo Snail Rush, normal score routes) | No | Never calls it. The global ranking counts the new game too, so points and places in it can move |
| New game `JASS_COUNTER` | No | Never calls it, not in the global ranking |
| Online games (socket `/gamews`, `GET /games/live/overview`, invites) | No | Has no online games and never opens the socket |
| New chat extension `GIFT_LIST` (settings `gift_list`, items `gift` and `gift_vote`) | No | Skips an extension of a type it does not know |
| Error answers: only user mistakes keep their text, all others have an empty body | No | Shows its own text when the body is empty |
| `WhatsApp` comparison gone from the website, 300 instead of 200 requests per minute per IP | No | Nothing changes for the app |
| `chat-35` files in chats | **Yes**, once somebody sends one | Stops its message sync at the unknown type `FILE` until it is updated |
| Uploads: 250 MB per account in 24 hours (509), none below 5 GB of free disk (507) | No | Takes both for a server error and tries again later |
| Push of a new poll carries its title in `content` | Not checked | Should only change the text of the notification |
| `chat-29` view-once messages | Not built, open | Decided so far: old apps show them as normal messages |

**Open on the server**

- [ ] `chat-35` files: the server is built and on `beta` (2027-01-01), the app part is in work (app's `docs/files-and-view-once-plan.md`, steps 4 to 9). Left here: try it on the test server with the app.
- [ ] `chat-29` view once: planned, not built. Server part is step 10 of the same plan (flag, open call, deletion after 1 hour or 5 days, no content in pushes, API test).
- [ ] **Database names: short and movable** (user, 2026-12-21 and 2027-01-01; next after file sending is finished, plan and interview first). Two parts:
  - Every stored type gets a short name, never the full class name, so classes can move to other packages without breaking stored data. Already done for all 30 `@Document` classes (each has `@TypeAlias`, checked 2027-01-01). Still to check: rows stored before an alias existed and nested sub-documents, whose `_class` may hold the full name (read-only `distinct("_class")` per collection on production, only the summary leaves it); give them aliases and rewrite the stored values once at the release.
  - Collections renamed to short names with a feature prefix (what they are needed for), so a sorted list or drop-down groups them. User's example (2027-01-01): `messages` stays, the upload limit is `messages_uploads`; also `games_scores`, `games_schneaggguess_photos`. This replaces the earlier idea `chat_messages`. Existing collections need a one-time `renameCollection` on production at the release (backup first, server stopped); the Schneaggguess collections only exist on beta and can get their name before.
  - All existing collections and rows are migrated, no full class name stays in the database or in code (user, 2027-01-01). Look for collection names written as text too, e.g. `"messages"` in `MessageService.setMessagesRead`, and in `scripts/docker-test/` and `server_docker/`.
  - Already named that way: `messages_uploads`, `server_warnings` (2027-01-01).
  - Not breaking for the app (server-internal); deploy order and the rename go into "At the release".

**Street race and online games: open points** (2026-12-26, for whoever goes on)

- [ ] Street race with one lane: only tested by the computer. Play it once with people. 16 to 18 of 20 computer drivers get through 5 km.
- [ ] `game-119` (app's `todo/games.md`): tune the computer drivers of the street race for the new driving (user, 2026-12-30: only once the driving is accepted). Done when these 4 tests are green again without looser limits, all others of the 182 race tests are green (`./gradlew test --tests '*Racer*'`, 2026-12-31, `b3c3d402`):
  - `RacerBalanceTest` "computer drivers get up a pass": in the rush hour 55 % go out, the limit is 45 %. Most drive into the car in front (31 of 46), then head-on (11). LIGHT 8 %, NORMAL 25 %, DENSE 44 %.
  - `LiveRacerTest` "the traffic of a pass is as slow as its hairpins ...": with one lane in the rush hour only 10 of 36 get through 5 km, 12 are needed. Many end after 300 to 350 m, at the first hairpin: there is no oncoming traffic at the start, so they overtake the whole queue and find no gap when the first one comes. Idea: overtake only as far as the next gap when a hairpin is ahead.
  - `RacerLeanTest` "a computer driver and a silent one give way evenly ...": whoever is leaned on turns 1.4 (wheel at 0.4) and 1.9 (wheel at 1.0) times a second, the limit is 1.2.
  - `RacerBalanceTest` "better computer drivers go out less": hard ones go out only 9 points less often than easy ones (12 % and 21 %, 72 races each), 10 are needed. With its 12 races it is red or green by a hair.
- [ ] Street race, balance of the cars (part of `game-119`): in 96 races of computer drivers the sports car won 36 %, estate 23 %, hatch 17 %, offroad 9 %, enduro 6 %, supermoto 5 %, tractor 3 %, pickup and van none (2026-12-31). The values are in the shared file `RacerCars.kt`, so change them only together with the app.
- [ ] Street race: a boost the server refused after a lost connection is allowed now (2026-12-28, `RacerDriver.missedReports`): it adds what may have been missed, once, for 30 s. After a gap of less than a second `NOT_READY` can still come, the app then ends the boost softly. Try it in the app.
- [ ] Street race: once a simulated phone got `BAD_DRIVE` half a second after it had come back, cause not found (did not happen again in 1200 races). Because of these two `LiveRacerTest` "an honest phone with delay ..." fails now and then.
- [ ] `LiveUndercoverTest` "Mr White guesses right and wins alone" fails by chance, 1 of 13 runs (expected MR_WHITE, was CIVILIANS).
- [ ] `JassRulesTest` "no level looks at hidden cards ..." can fail on a busy computer: hard players try out their last cards only until a time limit (`LastCards.kt`), so the same hand can end in another card. Not a look at hidden cards. Give the test a fixed number of tries.
- [ ] Stadt-Land-Fluss (`CATEGORIES_LIVE`) has no part in the live test (`scripts/docker-test/live_test.py`) yet, only unit tests.
- [ ] `TarockRulesTest` "computer players don't look at hidden cards ..." fails on a busy computer, for the same reason as the Jass one: the last cards are tried out for 100 ms of real time (`LastCards.kt`). It should count steps or use a clock of its own (found 2026-12-27).
- [ ] Remove the log `live_match_started` in the next release (user).
- [ ] What to look for in the log when the server does not keep up or something fails: `live_ticks_late`, `live_tick_slow`, `live_too_slow`, `live_timer_stuck`, `live_timer_failed`, `live_match_failed`, `live_frame_failed`, `live_many_refusals`, `racer_corrected`.
- [ ] Street race, tiny: with 120 instead of 36 races `RacerBalanceTest` finds one empty stretch of 310 m in LIGHT traffic, its limit is 300 (2026-12-27, `RACER_RACES=40`).
- [ ] In this release, the release waits for it (user, 2026-12-27): cars that slide after a hit at the rear corner, curved roads with shortcuts through the forest (`game-94`, app and server). Plan: `docs/street-race-slide-plan.md`. Jumps come later. The computer drivers look away and brake late now and then: measure again afterwards how many go out (`RacerBalanceTest`, numbers in `docs/live-racer-frames.md`).

**Decided:** no function to report a player (user, 2026-12-24). The vote to kick is enough, so Undercover and Salt! keep their free text in public lobbies too. The vote has tests (`LiveLobbyTest`, `live_test.py`).

**Decided:** in the street race a road may stay blocked after a pile-up, on purpose (user, 2026-12-27). It is rare: of 4000 hard crashes in dense traffic 9 with one lane, 33 with two, 6 with three, 1 with four. `clearRoad` in `RacerFlow.kt` only looks at the middle 1.2 m of a lane, so a gap too narrow for a car counts as open.

**At the release** (user)

- [ ] Files (`chat-35`), on both servers before the update: `client_max_body_size 30m` in Nginx, and copy the new `docker-compose.yml`, `Dockerfile` and `backup.sh` from `server_docker/`. Without the new volume every update deletes all files.
- [ ] Test server: `APNS_DEBUG=true` has to be set, that is what turns its mails off. The first admin needs a confirmed email on production, else no disk warning arrives.
- [ ] **From 2027-01-07** (user, 2026-12-24): switch the MongoDB data format to 9.0 on both servers, `setFeatureCompatibilityVersion: "9.0"` (README, "MongoDB version", step 5). Only where 9.0 has run about two weeks without problems; moved later: count from that day. Backup first, afterwards there is no easy way back to 8.3.
- [ ] **From 2027-01-23** (JWT secret changed on both servers 2026-12-24): empty `JWT_SECRET_OLD` in the `.env` of both servers, then `docker compose up -d schneaggchatv3server`. Until then the old secret still keeps people logged in; refresh tokens signed with it have run out after 30 days.
- [ ] `backup.sh` by hand, merge `beta` into `main`, update production. Before that look at "Breaking" above.

### Release 3.1.2 (shipped 2026-12-20)

**Breaking: YES** for apps up to 3.1.1, done: nobody uses them any more (user, 2026-12-20).

---

## New game SCHNEAGGGUESS (geo guesser)

Built and tested on the server (`docs/schneaggguess-plan.md`, app plan `SchneaggchatV3/docs/geoguesser-plan.md`). The server ships before app 3.1.3.

- [ ] `game-121` (app's `todo/games.md`; user, 2026-12-31, for 3.1.3): Schneaggguess shows too many photos of pure nature, there should be fewer. Server work, meant for the session on the user's other PC. Measure first, the idea is in the app's item.
- [ ] The photo pools are filled again on both servers (user, 2026-12-31). Read from the log line "Schneaggguess photo pools finished / incomplete / FAILED" which regions stayed below 50 photos, then send the app session the final region list with the levels and its real size.

---

## Road to end-to-end encryption

Source: client session 2026-11-12, plan written on the user's request.

- [ ] **Plan: `docs/E2E_ROADMAP_SERVER_PLAN.md`** (client side: `SchneaggchatV3/plans/E2E_ROADMAP_PLAN.md`). Chat-based addressing (stage 2b) is live with 3.1.0 (2026-12). Next stage: E2E Phase 0 (key endpoints, share store, backup store), possible now that stage 2 is live; nothing approved to build yet, the user starts each stage.

---

## One-shot startup migrations: remove once done

Source: user 2026-11-16. One-shot migrations run in `MainController.onStartup` (no separate migration runner, see E2E plan F24). Each new one goes on this list.

- [ ] `OldMessageFieldsCleanup` (3.1.3, user 2026-12-20): removes `receiverId`, `groupMessage` and `legacySenderId` from the messages. Remove after 3.1.3 ran on production.

The older ones all ran on production and on the test server and were removed for 3.1.3 (user, 2026-12-20).

A backup from before 3.1.2 has the old data shape. To restore one, start server 3.1.2 (commit `6ef2c8f`) on it once, then the current server.

---

## Recap: rebuild

Source: user 2026-12-20.

- [ ] **Due January 2027**: rebuild the recap. With the end-to-end encryption the server can't read the messages any more, so everything taken from their text has to come from somewhere else or go: longest message, words and characters, top emoji, conversation openers, most reacted message. Interview and plan first, together with the app. The app shows the recap again from 15 December 2027.

---

## Recap: group extensions next year

Source: user 2026-11-26, while extending the recap. Group extensions (shared text, split, quotes, route planner) only just shipped, so the 2026 recap leaves them out. Add them for the 2027 recap: times the user was quoted (`Quote.saidByUserId`) and their best quote, who they quote most, money paid and their share in split expenses (`SplitExpense.paidBy`/`shares`) with the biggest expense, characters written in shared texts (`SharedText.writers`), route stops planned.

---

## Auth checks: one central place instead of a call per endpoint

Source: user 2026-12-24 (security review), for later. Today every handler calls `requireAuth()` / `requireAdmin()` itself; a forgotten admin call opens the route to every logged-in user.

- [ ] Admin: one rule for `/chefdev/api/**` in `SecurityConfig` that checks the role in the database (a removed admin right must still count at once), and an `@AdminOnly` annotation for admin routes elsewhere (announcements, feedback). Non-admins must still get 404, not 403. The live stream of connected users must keep working.
- [ ] User id: a `@CurrentUser userId: ObjectId` controller parameter, filled from the token, replaces `val requestingUserId = requireAuth()`. Same answers as today (401 without a valid token).

---

## Feedback seed (from the client changelog)
- [ ] Seed update "image-messages": pictures (and voice messages, seedKey "voice-messages") stay on the device for good, also after the server deletes them after 60 days and across app updates; on Wi-Fi the whole chat history and the media of the last 60 days load by themselves while the app is open, on mobile data only the last 7 days (older ones with a tap); saving a picture says "Picture saved" or why it failed; on iPhone with full photo access pictures go into the album "Schneaggchat". Outdated now: nothing wrong, but the description does not say pictures are kept *(client changelog 3.1.3, 2026-12-21)*
- [ ] Seed new: Schneaggguess, geo guesser in Spiele: guess where a street photo (Mapillary) was taken, 5 rounds, points by distance; the region is picked on a map that starts at Vorarlberg (zoom out for Austria, Europe, World, zoom in for districts and municipalities); a daily challenge with the same 5 Vorarlberg photos for everyone comes first each day; region outlines turn bronze / silver / gold with your best game *(client changelog 3.1.3, 2026-12-21)*
- [ ] Seed update "group-extensions": the description says the quotes collection is coming soon; it is built now: collect quotes with who said it, date and context, filter by person, show a random one *(client changelog 3.1.3, 2026-12-24)*
- [ ] Seed update "group-extensions": also birthday presents: a list of gift ideas for one person in the group, with price and link, vote for them, mark what was bought and what it cost *(night run 2026-12-24)*
- [ ] Seed new: Draw & Guess, online game in Spiele: one draws a word, the others guess it in time; German, English or Italian words, hints, rounds with a twist (one color, one line, mirrored, fading), a like for good drawings *(night run 2026-12-24)*
- [ ] Seed update "game-schneagg-rodeo": also online with up to 8 riders: all start together, see each other on the track and send their ravens to somebody else; the last one in the saddle or the most points win *(night run 2026-12-24)*
- [ ] Seed new: Snail Rush (German "Schneagga-Rennen"), online game in Spiele: run through Vorarlberg on five lanes, dodge, jump and duck, collect coins and items, push the others off their lane; the last one running or the most points win *(night run 2026-12-24)*
- [ ] Seed new: solo Snail Rush (German "Schneagga-Rennen allein"), new in 3.1.3: run alone and offline on three lanes until the first crash, with its own high score list *(app session, 2026-12-28)*
- [ ] Seed new: Party, online in Spiele: 2 to 8 people play 5 random games in a row, whoever wins the most games wins the party *(night run 2026-12-24)*

## GitHub issues

Source: open issues of `lerchenflo/SchneaggchatV3server`, read 2026-11-06. Close an issue on GitHub when its item here is done.

- [ ] #270 Pushes reach every device without a socket: phases 1-4 are live with 3.1.0. The rest is in `docs/UNIFIED_NOTIFICATIONS_PLAN.md`.
- [ ] #268 Server update script: `server_docker/update.sh` is built (2026-12-07), it runs `githubupdater.sh` (2026-12-26 in one script with the old `speedupdate.sh`). Left: copy it to the server and add the cron line (README, "Update from the admin page"), then close the issue.

---

## Push notifications: none may get lost

Source: Android push audit in the client repo (2026-10-21) and the Android notification review (2026-10-16). The user's top priority: no case where a notification is swallowed and the user is never told. Retrying transient FCM errors was rejected (user, 2026-10-21: not the cause in nearly any case; the SDK already retries HTTP 503 four times).

Older app versions are not supported on any release (user, 2026-11-05): Play forces the update on Android, a popup on iOS. Changes to what the client sends or receives still need the deploy order in `docs/UNIFIED_NOTIFICATIONS_PLAN.md`. Per-device delivery is built on `beta` (2026-11-06, phases 1-4 of that plan). Phases 5-8 are open.
- [ ] **Confirm-or-push for reactions, friend requests and events** (`Delivery.Alert.awaitAck`, phase 5 of the plan). They count as delivered once the socket write succeeds; new messages already wait for the client's ack (`PendingPushRegistry`). A socket that is closing (app going to the background, signal lost) loses them. The client has to ack these too.
- [ ] **`setMessagesRead` marks every unread message of the chat read** (`MessageService.setMessagesRead`). The client's timestamp is only used as `readAt`. So "Mark as read" / "Reply" on a notification also marks a message read that arrived after the notification was shown, and the user never sees it. Needs the client first: v3.0.17 sends its own clock's "now" (chat screen and notification action) and marks every local message read, so filtering on `sendDate <= timestamp` now would leave fresh messages unread on the server whenever the phone's clock is behind (they come back as unread on the next sync). Compatible way: a new optional parameter (e.g. the newest shown message id) that the server only filters on when it is present, sent by the notification actions of a new client.
- [ ] **APNs sends that fail are lost.** `ApnsService.onSendFailed` and rejections with 5XX or `TooManyRequests` only log, and Pushy leaves the re-send to the caller. The decision of 2026-10-21 against retries was about FCM, whose SDK retries itself. Apple allows a retry of 5XX after 15 minutes and of `TooManyRequests` after a delay (iOS push check, 2026-11-06).
- [ ] Client follow-up together with this refactor: the Android push path skips a push when its message is already stored (`AppFirebaseMessagingService.kt:137-142`), and a sync (e.g. the one behind "Mark as read") stores other chats' messages before their pushes arrive. To be replaced by "skip only what this device already notified" when the server side above is reworked (user, 2026-10-21). Tracked in the client `plans/Todo.md` (P1).

---

## Found during the socket push work

Source: check of the user and group socket pushes (2026-10-17).

- [ ] `/users/sharelocation` now pushes the actor's own row when `locationShared` flips (2026-10-21), but `/users/sync` still misses it on the actor's other devices that were offline: the own row only counts as changed through `User.updatedAt`, which a friendship setting does not bump.

---

## Map setting: pinned friends first

Source: user request (2026-11-05), GitHub issue #946.

The app's Schneaggmap settings have a new synced setting `sortMapUsersByPinned` (default `true`).

- [ ] Client follow-up after the deploy: make the field non-null in the client's `PersonalUserSettings` and `SyncedSettings`. It is nullable there so that a server without the field can't reset the local value on each sync.

---

## Feedback board: pinning and cleanup

Source: user request (2026-11-06), GitHub issue #947. The client items are in the app repo's `plans/Todo.md`.

- [ ] Pinned requests: a `pinned` field on `FeedbackEntry`, an admin endpoint guarded by `AdminGuard` like `/feedback/status`, and the field in the entry response. Old clients ignore it.

---

## Account emails: one account per address

Source: user bug report (2026-10-21): two accounts with the same email, password reset then threw (`findByEmail` is a single-result query).

- [ ] GitHub issue #92: changing the email keeps `emailVerifiedAt`, so a new, unproven address counts as verified (login alerts and resets go to it). Reset it on a real change; the released client already handles an unverified account (verification screen). Skipped for now (user, 2026-12-08). When building: the app's verification screen calls `/users/verificationemail` itself after a change, so a mail the server has just sent must not make that call answer 429. Decide when building which mails go out: verification to the new address, a notice to the old one (see the `TODO` in `UserService.changeUserProfile`).

---

## FCM: Firebase Installation ID

Source: firebase-admin update check (2026-10-30). firebase-admin 9.10.0 deprecated sending to an FCM token (`Message.Builder.setToken`, `MulticastMessage` tokens) in favor of the Firebase Installation ID (`setFid`). Tokens still work and the release notes give no removal date (still true in 9.12.0, checked 2026-11-16). Update (client session, 2026-12-11): from 3.1.2 on, the Android client sends its FID instead of the FCM token through the same `/users/setnotificationtoken` field, with no server change. The FCM HTTP v1 docs say the deprecated `token` field "also accepts a Firebase Installation ID (FID)" during the transition period (no end date given), and `validateFirebaseToken` already accepts it (non-blank, at most 500 characters).

- [ ] **Due July 2027** (user, 2026-12-11): switch to `setFid` in `FirebaseService.constructMessage` before the transition period ends. Android clients up to 3.1.1 still send a real FCM token, so tell a FID apart from a token (different format, `ValidationUtils.validateNotificationToken`; or a flag the client sends) and keep `setToken` for tokens until no such client is left. The token cleanup on FCM "unregistered" errors has to cover FIDs too.


## Feedback: push to voters when their wish is done

- [ ] **Push when a feature is implemented or a bug is fixed** (user, 2026-12-04, from the client session). When an admin sets a feature entry to `IMPLEMENTED` or a bug entry to `FIXED` (`FeedbackService.setStatus`), every user who voted thumbs up / "me too" (`FeedbackVote.UP`) on it, plus the entry's creator, gets a push right away. Text says it is done and comes with the next update, e.g. "Your wish „<title>“ is implemented – comes with the next update" / bugs "„<title>“ is fixed – comes with the next update". Rules: only when the status really changes to that value (setting the same status again, or the seed `FeedbackSeedService` creating implemented entries, sends nothing); never to the admin who set it; respect a per-user opt-out (new synced setting, name to agree with the client). The push needs a new `_class`; the client must handle it (decode, texts in en/de/it/Austrian on iOS too, tap opens the entry), so propose the contract (push `_class`, fields: entry id, title, entry type, new status; setting field name) and send it to the client before building. Older clients must not show an empty push. *(client session 2026-12-04)*

## Warning mails to the first admin

The helper is built (`AdminWarningService.warn`, 2027-01-01) and used for the disk: one mail each at 20, 15, 10 and 5 GB free (`DiskSpaceMonitor`). It goes to the admin who registered first.

- [ ] **Use it for outside APIs too** (user, 2027-01-01, from the client session; small).
  - An outside API changed or stopped working, so that we hear of it before the users do. Today Mapillary (Schneaggguess photos), Firebase and Apple pushes, GitHub; later Spotify's playlist page for the music game (`game-129` in the app's `todo/games.md`), which can change any day. Mail when an answer has another shape than expected (field missing, page not readable), when access is refused (key expired or blocked), or when calls keep failing for a longer time. Not for one failed call.
  - Missing for it: one mail when it works again (`settle` sends nothing today) and the same problem at most once a day. Surviving a restart, a mail that fails and an admin without a confirmed email are handled already.
  - Content: what is wrong, since when, which part of the app is affected, the last error. No tokens or keys, no messages or data of users.

## Tags: one tag in several categories

- [ ] **Optional extra places for a tag** (user, 2026-12-07; after the tag list is final, needs the client too). A tag keeps one main place (`parentId`) and gets an optional list of extra places, e.g. `alsoBelow: ["ball-sports"]` on `table-football` (main place `games`). Other cases: horse riding (animals + sport), dancing (art + sport). Not two tags with the same name: users who picked different copies would not match.
  - The picker shows the tag in every place; it is one tag, picked once and counted once.
  - Level, visibility and the other group rules come from the main group only.
  - Filters, event tags and the event push match it from every place (an event for "Ballsport" also reaches table football).
  - Extra places only in NORMAL profile groups with the same `levels` rule as the main group, never in relationship, looking-for or gender; the depth limit (group → branch → tag) applies to each place.
  - Admin move, merge and delete must keep the list valid (a deleted or merged place is removed or replaced).
  - Parts: `Tag`, `TagResponse`, `TagCatalog` (subtree), `TagSeedService` + `seed/tags.json`, admin page, `scripts/tag_seed_editor.py` ("Also below" field), tests; then hand the contract to the client (picker, filters, local database). The field is optional, so clients without it keep showing the main place.
