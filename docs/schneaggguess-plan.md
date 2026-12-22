# Schneaggguess (geo guesser), server side - Plan
Status: approved · Date: 2026-12-21 · Implementation: 2026-12-22

Client plan with all game decisions: `SchneaggchatV3/docs/geoguesser-plan.md` (37 decisions, not repeated here).
Release order: the server ships before app 3.1.3.

## Handover 2026-12-22 (delete once done)
Steps 8a to 8e and the daily pins of everyone (S29) are compiled and tested (2026-12-22: unit tests, e2e and API test green).

Open: start the debug server with the real Mapillary token and read the pool log line ("Schneaggguess photo pools finished / incomplete / FAILED: ..."): which regions stay below 50 photos and so are not listed (Mäder and the small towns most likely).

Test server, once at the update: drop the collection `games_schneaggguess_photos`. The startup only fills empty pools, else the old forest photos stay until Monday 03:30. No user data in it. The old index `user_day_idx` of `games_schneaggguess_daily_attempts` can go too.

### Big areas (S31): seed built 2026-12-22
Built with `python3 scripts/schneaggguess_regions.py --cache DIR --osm-files DIR` (Python >= 3.10, usage in the script). Checked: the old regions and the settlements of `AT-8` are unchanged, all outlines valid, test cities in the right country and continent. The outlines are 926 KB of JSON (all regions), the region list compressed about 300 KB.

Every continent has a pool of 1,000 photos (`SchneaggguessPoolService.targetPoolSize`), so expect several thousand more searches at the first start.

Open: send the client session the final list once the pools are filled: the new regions and their levels (no new level besides `TOWN`), the real size of the region list, cuts of S31. The GeoNames credit was sent 2026-12-22.

The client session has the contract for `/daily/guesses` (confirmed) and for the level `TOWN` (S30); it already knows that the big areas are coming and waits for the final list (see above).

## Goal
Serve the new game `SCHNEAGGGUESS`: region list with outlines, 5 Mapillary photos per game (token only on the
server), the daily challenge (same 5 Vorarlberg photos per day, per-round guesses, friends' pins, today's
ranking), region boards, a region overview and one overall board for the shared dialog and the global ranking.

## Scope / non-goals
- In: regions script + seed, photo pool per region with a coverage check, Mapillary client, game start, daily,
  score upload with region / daily day, region boards, overview, daily ranking, friends' pins, rate limit,
  account deletion, API test.
- Not: server-side scoring or anti-cheat beyond `score <= 25,000` (accepted: cheatable), tying uploads to a
  started game, live multiplayer, admin page for regions, writing abandoned dailies to the boards.

## Decisions
| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| S1 | Photo picking | Photo pool per region in Mongo (imageId, lat, long, photographer, no URLs); start picks 5, fetches fresh URLs | random-point search hit 1 of 5 points in Vorarlberg (client test), World mostly ocean | 2026-12-21 |
| S2 | Pool upkeep | Built at startup when missing, re-checked and topped up weekly by a job | new regions fill themselves, deleted photos drop out | 2026-12-21 |
| S3 | Photo URLs | Stored on the pool photo (`url`, `urlExpiresAt`), renewed by the weekly pool refresh in the same Mapillary call that checks the photo still exists; a start asks Mapillary only for a URL that is missing or has less than 1 day left (user 2026-12-22, replaces the Redis cache of 4b) | URLs live ~30 days, the refresh runs every 7: a start normally needs no Mapillary call; the app still gets more than 1 day of validity | 2026-12-22 |
| S4 | Region data | Python script turns OSM boundaries into `resources/seed/schneaggguess_regions.json`; loaded at startup; new region = script + server release (no app release) | versioned in git, server single source of truth | 2026-12-21 |
| S5 | Europe outline | Natural Earth country polygons (public domain) of the European countries, merged, simplified; Russia only west of the Urals, no overseas territories | OSM has no continent boundary | 2026-12-21 |
| S6 | Region ids | Official codes: `world`, `europe`, ISO 3166 (`AT`, `AT-8`), Austrian district / municipality codes (`AT-8-803`, `AT-8-80301`) | unique, stable, work for any country | 2026-12-21 |
| S7 | Coverage | A region is listed only with >= 50 pool photos (100 until 2026-12-22), at most 3 per ~200 m cell | variety, no street shown 5 times; 50 are about 10 games before a photo repeats. Counted 2026-12-22 with the real Mapillary: Götzis 95, Bregenz 85, Hard 77, Bludenz town 48, Mäder 27 (user lowered the limit for the first three) | 2026-12-21 |
| S8 | Daily score | Client uploads the daily total once after round 5 through `/games/upsert`; a second daily upload of the same user for the same day is refused | "simple, like every other game" (user) | 2026-12-21 |
| S9 | Abandoned daily | Never on the boards; only finished dailies count | simple; client rule "unplayed rounds count 0" is device-only | 2026-12-21 |
| S10 | Daily ranking | Built from the final daily uploads of that day, all players listed | few users, simple | 2026-12-21 |
| S11 | Region game upload | `regionId` only, no link to a started game | simple; cheating accepted anyway | 2026-12-21 |
| S12 | Attempts retention | Daily attempts kept forever | tiny; recap / streak later | 2026-12-21 |
| S13 | Rate limit | 60 game starts (region + daily) per user per hour, own bucket | protects the Mapillary quota | 2026-12-21 |
| S14 | Region list changes | `version` field; app sends the version it has, unchanged = no regions in the answer | server single source of truth, cheap check | 2026-12-21 |
| S15 | Repeats | Region games skip photos the player got in that region in the last 30 days, stored on the pool photo as `seenBy: [{userId, at}]` (one entry per player, the latest); when too few are left, the ones seen longest ago come back first. The weekly pool refresh deletes entries older than 30 days (user 2026-12-22, replaces the last-50 list in its own collection) | small pools don't repeat quickly; one place for a photo's data | 2026-12-22 |
| S16 | Daily repeats | A photo is used for one daily only; when the Vorarlberg pool runs out, the photos of the oldest dailies come back | variety | 2026-12-21 |
| S17 | Mapillary down / no token | Start answers 503, app shows its Retry | user | 2026-12-21 |
| S18 | Midnight | Start returns the day key; the final daily score is accepted later for its day (still once); round guesses for a past day are refused | offline queue near midnight | 2026-12-21 |
| S19 | Account deletion | Daily attempts and the player's `seenBy` entries deleted with the account; scores stay like every other game | guesses are location data | 2026-12-21 |
| S20 | Sample points for big regions | World and Europe pools search around random Natural Earth populated places (public domain, in the seed); small regions use random points in the outline (replaced by S26, S27) | high hit rate, photos where people live | 2026-12-21 |
| S21 | Photo size | `thumb_2048_url` | sharp when pinch-zooming (client decision 3) | 2026-12-21 |
| S22 | Package | The game lives in `games/schneaggguess/` (user); its Mongo interfaces stay in `repository/` | Spring only scans that one package for repositories | 2026-12-21 |
| S23 | Panoramas | Pools take panoramas (`is_pano`, 360° equirectangular) first, normal photos only top up to the target; a game picks panoramas first. Photo answer gets `panorama: Boolean` for the app's 3D view | user wants as many as possible; counted 2026-12-21: Vorarlberg 5,667 usable (≤ 3 per 200 m), districts 578 to 2,415, municipalities 0 (Mäder) to 370 (Dornbirn) | 2026-12-21 |
| S24 | Compass | Photo answer gets `compassAngle: Double?` (degrees clockwise from north of the photo's centre, 0 until below 360): Mapillary `computed_compass_angle`, else `compass_angle`, else null; stored in the pool and the daily | client request, user approved; the corrected angle matched the centre of a test panorama, the phone's own was 87° off | 2026-12-21 |
| S25 | Collection names | `games_schneaggguess_photos`, `_dailies`, `_daily_attempts` (`_seen` dropped 2026-12-22, S15) | feature prefix groups them in mongo-express; the other collections follow later (Todo.md, "Database names") | 2026-12-21 |
| S26 | Only towns and villages | Vorarlberg, its districts and municipalities take photos only inside settlement outlines: OSM land use residential, commercial, retail and industrial, joined over gaps up to 200 m, with a 50 m rim, from 25 ha (`resources/seed/schneaggguess_settlements.json`, one set for all regions below `AT-8`). Austria searches around OSM cities, towns and villages (`samplePoints`), its outlines would be too big. World and Europe stay with S20 | user: the Dornbirn map was mostly forest; measured 2026-12-22: about 84 % of Dornbirn is not built up, of Vorarlberg about 91 % | 2026-12-22 |
| S27 | Even spread | A region is split into areas of 1/25 of its diagonal (World ~800 km, Vorarlberg ~4 km, at least 200 m). Every area with settlements gets one photo, then a second, and so on up to the target; panoramas still come first (S23) | before, one 2 x 1.5 km search box could give about 250 photos, so a pool came from a few places | 2026-12-22 |
| S28 | Distance in a game | The 5 photos of a game and of the daily lie at least 1/25 of the region's diagonal apart (at least 200 m); halved step by step when the pool has no 5 that far apart, and before a normal photo replaces a panorama (S23) or an already used photo comes back (S15, S16) | a World game could show one city twice | 2026-12-22 |
| S29 | Pins of everyone | `GET /daily/guesses` returns the guesses of every player of the round, not of friends only: all friends, then the others with the best points until there are 50; replaces `/daily/friends` | the result map gets a switch "Friends / All", the ranking shows everyone anyway (client request, user approved) | 2026-12-22 |
| S30 | Towns as regions | New level `TOWN` below `MUNICIPALITY`: the main town of each of the 10 municipalities, id `<municipality>-TOWN`, outline = its biggest settlement (S26) without gaps, own board. The municipalities stay | user: guess in Dornbirn city only, without Ebnit and the mountains; points get stricter (diagonal 8 instead of 22 km) | 2026-12-22 |
| S31 | Big areas | Whole countries and continents, nothing smaller inside; fine detail only in Vorarlberg. Neighbours (Italy, Germany, Switzerland, Liechtenstein, Slovenia, Hungary, Slovakia, Czechia), more of Europe (France, Spain, Portugal, United Kingdom, Ireland, Netherlands, Belgium, Poland, Croatia, Greece, Denmark, Sweden, Norway, Finland), Asia, Africa, North America, South America, Oceania, and USA, Canada, Brazil, Japan, Australia. Photos around towns, no villages (user): GeoNames places from 5,000 people, in areas without one from 1,000; at most 10 per area in the seed. GeoNames instead of OSM because Overpass was overloaded for hours (user 2026-12-22); CC BY 4.0, credited in the app and in the seed. Austria and Liechtenstein stay on OSM. Liechtenstein uses settlement outlines like Vorarlberg. Cuts (session, told the user): European countries without overseas areas, USA = the 48 mainland states, no Greenland, nothing north of 72 degrees but the mainland, nothing beyond the 180° meridian. No further countries and no states for now (user 2026-12-22) | user | 2026-12-22 |
| S32 | Photos left out | Everything by the Mapillary user `trekviewed` (orange banner over their panoramas), and photos in which Mapillary recognised snow (`nature--snow`) but no road (`construction--flat--road`), mostly ski slopes. Hiking trails, cycle paths and slopes in summer stay. New pool photos are checked before they are stored; stored `trekviewed` photos leave at the next refresh, stored slopes only when the pool is dropped. A photo without recognition data stays. Rejected: "no road recognised" alone, it would drop 9 to 52 % of normal photos in the bigger regions, many of them streets | user 2026-12-22; tested on 1,172 real photos: `trekviewed` made 20 of about 28 snowy slope photos, the snow rule caught 6 of the other 8 and cost 1 of 1,082 normal photos; no Vorarlberg region drops below 100 photos through `trekviewed` | 2026-12-22 |

## Reuse
- `games/model/Game.kt:5` `Game`: new `SCHNEAGGGUESS(higherScoreWins = true, lowerTimeWins = true, maxScore = 25_000)`; `requireValidScore` (`games/GamesService.kt:181`) then refuses > 25,000.
- `games/GamesService.kt:198` `rankedBests`: gets an optional `regionId` / `dailyDay` filter. Without it, it already gives the overall board (best per user over all SCHNEAGGGUESS rows, any region or daily), so `getHighscores` and `getGlobalRanking` need no other change.
- `games/model/GameScoreResponse.kt` `HighscoreEntryResponse`: reused for region boards and the daily ranking.
- `games/model/LeaderboardPeriod.kt:22` `DAILY.startEpochSeconds()`: the day boundary (00:00 Europe/Vienna) for the daily day key.
- `website/contributors/ContributorService.kt:56`: pattern for the external HTTP client (`java.net.http.HttpClient`, configurable API URL; `run.sh:173` points it elsewhere in tests).
- `tags/TagSeedService.kt:241` / `feedback/FeedbackSeedService.kt:65`: loading a seed JSON from `resources/seed/`.
- `user/friends/FriendsLookupService.kt:28` `getFriends`: accepted friends for the friends' pins.
- `core/security/ratelimit/RateLimitService.kt:12`: per-user action buckets (like the feedback limits) for S13.
- `user/UserService.kt:705` `deleteAccount`: add the two Schneaggguess deletes.
- Duplicates merged: none found.
- New reusable pieces: `util/GeoUtils.kt` (point in (multi)polygon, bounding box, distance) - usable later for notification areas or map features; `MapillaryClient` in its own class so other features could use it.

## Design

### Data
- `GameScore` (`gamescores`): two optional fields `regionId: String?` and `dailyDay: Long?` (epoch millis of 00:00 Europe/Vienna). Existing rows and other games leave them null. New indexes: `{game, regionId, score:-1, timeMillis}`; unique partial `{dailyDay, userId}` where `dailyDay` exists (day first, so the daily ranking uses it too) (blocks a second daily upload, also under races).
- `games_schneaggguess_photos`: `regionId`, `imageId`, `lat`, `long`, `photographer`, `panorama`, `compassAngle`, `addedAt`, `lastCheckedAt`, `url`, `urlExpiresAt` (S3), `seenBy: [{userId, at}]` (S15). Unique `{regionId, imageId}`. Pool refresh and starts change stored photos only with field updates (`SchneaggguessPhotoUpdates.kt`), never a whole save, so neither wipes what the other wrote. Pool targets: 300 photos per region, 1,000 for World, Europe and Vorarlberg (daily).
- `games_schneaggguess_dailies`: one row per day: `day`, `createdAt`, 5 photos in round order (photoId of the Vorarlberg pool photo, imageId, lat, long, photographer, panorama, compassAngle, url, urlExpiresAt). Unique `day`. Created by the first daily start of the day (insert, on duplicate key read). The URLs are stored with the day: picked with more than 1 day of validity, they last the whole day, so later daily starts need no Mapillary call.
- `games_schneaggguess_daily_attempts`: `userId`, `day`, `startedAt`, `guesses: [{round, lat, long, points, timeMillis, guessedAt}]`. Unique `{day, userId}` (day first for the pins).
- Seed `resources/seed/schneaggguess_regions.json`: per region `id`, `parentId`, `level`, `names {en, de, it}`, `outline` (MultiPolygon `[[[[lon, lat], ...]]]`, null for World), `diagonalMeters` (geodesic diagonal of the bounding box, computed by the script; World = pole to pole), optional `samplePoints` (S20). `version` = first 16 hex chars of SHA-256 over the seed file plus the ids of the listed regions (so it also changes when a region passes the coverage check).

### Mapillary (`games/schneaggguess/MapillaryClient.kt`)
- Config: `mapillary.access-token=${MAPILLARY_TOKEN:}`, `mapillary.api-url=${MAPILLARY_API_URL:https://graph.mapillary.com}`. Header `Authorization: OAuth <token>` (tested by the client session), never in URLs or logs. Empty token: pool job skips, starts answer 503.
- Search: `GET /images?bbox=...&fields=id,computed_geometry,geometry,creator&limit=...`. Position = `computed_geometry`, else `geometry`; kept only if inside the outline.
- URLs: `GET /images?image_ids=a,b,...&fields=id,thumb_2048_url`, 100 ids per call (one call per start); an image Mapillary no longer publishes is left out of the list. `urlExpiresAt` from the URL's `oe` parameter (hex epoch seconds), 1 day when it has none. A failed call makes the answer unknown (start: 503).
- Timeouts (user, 2026-12-22): a call ends after 10 s, the ski slope check (S32) after 30 s, because photos of a failed check stay in the pool unchecked. Calls of the pool job are tried once more after 2 s on a timeout or 5XX; a game start is not, the player waits. The log line (`mapillary_call_failed`) names the call: search, photo URLs or ski slope check.

### Pool job (`games/schneaggguess/SchneaggguessPoolService.kt`)
- At startup (in the background, not blocking it) for regions below their target, and weekly (Monday 03:30 Europe/Vienna).
- Per region: re-check existing photos (batch fetch, drop ids Mapillary no longer returns and photos outside of the settlements), then search every area of the region once (S27; boxes of at most 2 x 2 km over the settlements, or around `samplePoints`), then the emptiest areas again until the target is reached, every spot was searched, or 500 searches are used up. A failed search is skipped, three in a row end the run. At most 3 photos per ~200 m cell.
- Pool >= 50: region listed. Logs per region: calls, hits, pool size.
- Every run starts with one test call and logs "Mapillary token works, Schneaggguess photo fill started", or a warning when the check failed; the fill runs either way (user, 2026-12-22). A wrong token answers 500 with code 190 and is not tried again.

### Endpoints (all need a token; caller id only from the token)
| Method + path | Request | Answer | Refusals |
|---|---|---|---|
| `GET /games/schneaggguess/regions?version=` | `version` optional | `{version, regions: [{id, parentId, level, names{en,de,it}, outline, diagonalMeters}] \| null}`; `regions` null when `version` matches | - |
| `POST /games/schneaggguess/start` | `{regionId}` | `{regionId, photos: [5 × {imageId, url, lat, long, photographer, mapillaryUrl, urlExpiresAt, panorama, compassAngle?}]}` | 404 unknown or unlisted region, 429 start limit, 503 Mapillary down / no token |
| `POST /games/schneaggguess/daily/start` | - | `{day, regionId: "AT-8", photos: [5 as above], guesses: [{round, lat, long, points, timeMillis}], scoreSubmitted}`; first call of the day creates the attempt, later calls return the same attempt | 429, 503 |
| `POST /games/schneaggguess/daily/guess` | `{day, round 1-5, lat, long, points 0-5000, timeMillis >= 0}` | the saved guess; the same guess sent again answers 200 (retry-safe) | 400 values out of range, 404 no attempt for that day, 409 day is over, 409 round out of order (must be next), 409 round already guessed with other values |
| `GET /games/schneaggguess/daily/guesses?day=&round=` | | `[{userId, lat, long, points, timeMillis}]`: the other players who guessed that round, friends first, at most 50 or all friends (S29) | 400 round not 1 to 5, 403 caller has not guessed that round |
| `GET /games/schneaggguess/daily/ranking?day=` | `day` optional, default today | `{day, entries: [{rank, userId, username, score, timeMillis, achievedAt}]}`: all final daily scores of that day | 400 bad day |
| `GET /games/schneaggguess/overview` | | `[{regionId, myBestScore?, myBestTimeMillis?, myRank?, playerCount, topUserId?, topScore?}]` for every listed region (daily scores count for `AT-8`; `myRank` = own place on the region's all-time board, 1 = best, null without an own score; `playerCount` = players on that board; added 2026-12-22 for the map colours) | - |
| `POST /games/upsert` (existing) | new optional `regionId`, `dailyDay` | unchanged | SCHNEAGGGUESS: 400 unless exactly one of `regionId` / `dailyDay`, 400 unknown region, 400 no daily for that day or day in the future, 400 difficulty other than MEDIUM, 400 score > 25,000, 409 daily already submitted for that day. Other games: 400 when either field is set |
| `GET /games/highscores` (existing) | new optional `regionId` | unchanged shape | 400 `regionId` for another game or unknown |

- Daily upload sets `regionId = "AT-8"` itself, so a daily counts on the Vorarlberg board, the overview (king, conquest) and the overall board.
- Overall board = `/games/highscores?gameid=SCHNEAGGGUESS` without `regionId`, all periods. Global ranking: unchanged code, SCHNEAGGGUESS is one board (difficulty MEDIUM).
- Region board = with `regionId`, the app asks `ALL_TIME`; other periods are not refused.
- `day` everywhere = epoch millis of 00:00 Europe/Vienna of that day.
- Start of a region game: pick 5 random pool photos the player didn't get in the last 30 days (if too few, the ones seen longest ago), panoramas first, as far apart as S28 says, then mark them in `seenBy`. Stored URLs with more than 1 day left are used; the rest come from one Mapillary call and are stored.
- Daily set: 5 photos from the `AT-8` pool never used in a daily (S16), chosen like a region game (panoramas first, distance S28). A player's first daily start of the day marks the 5 photos in `seenBy` of the `AT-8` pool, so Vorarlberg region games skip them for 30 days (user 2026-12-22).

## Compatibility + migration
- No migration: new fields are optional, existing `gamescores` rows stay as they are.
- Older clients never send `SCHNEAGGGUESS`, `regionId` or `dailyDay`; their `/games/upsert`, `/games/highscores` and `/games/globalranking` calls behave as before. The global ranking gains one board, which older clients just show as points.
- Only the admin page lists all games (`AdminController.kt:533`), no client does.
- `docs/domain-model.html` lists `Game` values: add `SCHNEAGGGUESS` and the new collections.
- Production: `MAPILLARY_TOKEN` must be in the production `.env` and passed in `server_docker/docker-compose.yml` before the update.

## Security + privacy
- Token only in env, sent as a header, never logged or returned.
- Daily pins: guesses of every player (S29), only after the caller's own guess of that round, caller id from the token. Guess positions are only ever returned through this endpoint.
- Rate limit S13 on both starts; guesses and uploads are covered by the general user limit.
- Bodies validated: lat -90..90, long -180..180, round 1..5, points 0..5000, region id from the seed only (never in a Mongo query as a raw pattern).
- Credits: OSM (ODbL) and Natural Earth notes in the seed file; Mapillary photographer per photo (the app shows it).

## Steps
1. ~~**Regions script + seed**~~ - done 2026-12-21 (18 regions, Europe = Natural Earth's Europe: without Turkey, Cyprus and the Caucasus states). `scripts/schneaggguess_regions.py`, `src/main/resources/seed/schneaggguess_regions.json` - run the script, check outline sizes and diagonals - risk: OSM download / simplification quality - rollback: delete both.
2. ~~**Model + regions**~~ - done 2026-12-21 (6 unit tests; `Game.kt` + `GameScore.kt` moved to step 6, nothing needs them before). `util/GeoUtils.kt`, `games/schneaggguess/model/*`, `games/schneaggguess/SchneaggguessRegionService.kt` - compile, unit test point-in-polygon - rollback: revert.
3. **Mapillary + pool** - 3a done 2026-12-21: `MapillaryClient.kt` + 11 unit tests against a fake, `application.properties`, `.env.example`, `server_docker/docker-compose.yml`. 3b done 2026-12-21: panorama flag and compass angle in the search, `SchneaggguessPhoto`, `SchneaggguessPhotoRepository`, `docker-compose.yml`. 3c done 2026-12-21: `SchneaggguessPoolService.kt` (startup fills empty pools in the background, weekly re-check Monday 03:30, panoramas first, at most 3 per ~200 m, 4 regions at the same time; a region stops at its target of panoramas, or when full and 10 searches that found photos brought no new panorama (empty spots in the mountains don't count), or after 15 searches without anything usable, at the latest after 150 searches) + 13 unit tests. The weekly run keeps swapping normal photos for new panoramas. Measured: a busy 2 x 2 km search takes about 2.4 s, an empty one 0.3 s. Files: `SchneaggguessPoolService.kt`, `repository/SchneaggguessPhotoRepository.kt`, `application.properties`, `.env.example`, `docker-compose.yml`, `server_docker/docker-compose.yml` (`MAPILLARY_TOKEN`) - compile; run locally with the real token once and read the pool log (calls, hits) - risk: unverified API details (open points).
4. **Region list + start** (done 2026-12-22) - 4a done 2026-12-21: `GET /regions` (`SchneaggguessController.kt`, `SchneaggguessService.kt`, `model/SchneaggguessResponses.kt`, pool count, 3 unit tests); a listed region's `parentId` may name a region that is not listed (e.g. Europe without the World). 4b done 2026-12-21: `POST /start` (panoramas first, at least 200 m between the 5 photos, round order shuffled, photos Mapillary no longer publishes are skipped, 404 / 503) and the URL cache `SchneaggguessPhotoUrls.kt` (Redis `schneaggguess:url:<imageId>`, works without Redis); 10 unit tests in `SchneaggguessServiceTest`. 4b2 done 2026-12-22 (S3, S15 changed): pool photos store `url`, `urlExpiresAt` and `seenBy`; the weekly refresh renews URLs and forgets entries older than 30 days, only with field updates (`SchneaggguessPhotoUpdates.kt`, tested against the throwaway MongoDB of `run.sh`). 4b3 done 2026-12-22: the start uses stored URLs (asks Mapillary only for missing or soon expiring ones and stores them; when Mapillary doesn't answer, photos with a stored URL still make a game), skips photos the player got in the last 30 days and marks the chosen 5 in `seenBy`; the Redis URL cache (`SchneaggguessPhotoUrls.kt`) and `MapillaryClient.stillPublished` are gone. 4c done 2026-12-22: start limit S13 (tier `SCHNEAGGGUESS_START`, 60 per hour per user, checked once the region is known, 429); the per-user limit check moved from `FeedbackService` into `RateLimitService.requireWithinUserLimit`, so both use the same code (feedback behaviour unchanged, log tags now `exceed_user_rate_limit` / `check_user_rate_limit_unavailable`).
5. **Daily** (done 2026-12-22, four parts) - 5a done 2026-12-22: photo choice and URLs moved from `SchneaggguessService` into `SchneaggguessPhotoPicker.kt`, shared by region games and the daily (no behaviour change). 5b done 2026-12-22: daily set + attempt (`model/SchneaggguessDaily.kt`, `repository/SchneaggguessDailyRepository.kt`, `repository/SchneaggguessDailyAttemptRepository.kt`, `SchneaggguessDailyService.kt`; day key with kotlinx-datetime; 6 unit tests in `SchneaggguessDailyTest`). 5c done 2026-12-22: routes `daily/start` (without `scoreSubmitted` until step 6) + `daily/guess` (409 "The day is over" for a past day, 404 no attempt, 409 round out of order or already guessed with other values, same guess again answers 200; the next round is saved with a condition on the number of saved guesses, so two requests can't both save a round, tested against the throwaway MongoDB of `run.sh` in `SchneaggguessDailyGuessMongoTest`). 5d done 2026-12-22: `GET /daily/friends?day=&round=` (accepted friends' guesses of that round, 403 until the caller guessed it, 400 round outside 1-5). The daily ranking and `scoreSubmitted` need `GameScore.dailyDay` and come with step 6 - compile.
6. **Scores, boards, overview** (done 2026-12-22, five parts) - 6a done 2026-12-22: `Game.SCHNEAGGGUESS` (max 25,000), `GameScore.regionId` / `dailyDay` with the region board index and the unique daily index, `/games/upsert` checks (a future day has no daily, so "no daily for that day" covers it; a region only has to be in the seed, so a game finished just as its region drops out of the list still counts), `/games/highscores?regionId=`; 8 unit tests in `GamesSchneaggguessScoreTest`. 6b done 2026-12-22: `GET /daily/ranking?day=` (default today; every final daily score of that day, best first, `HighscoreEntryResponse` like the boards; the client built against this shape). 6c done 2026-12-22: `scoreSubmitted` in the `daily/start` answer (true once the final daily score of that day is uploaded). 6d done 2026-12-22: `GET /overview` (per listed region the caller's best score and time and the leader, all null while nobody played it; one aggregation over `gamescores`, tested against a real MongoDB in `GamesSchneaggguessOverviewMongoTest`). 6e done 2026-12-22: account deletion forgets the player's daily attempts and `seenBy` entries in every region (`SchneaggguessDailyService.forgetPlayer`, real-Mongo test); the switch to `mapillaryPageUrl` in `SchneaggguessService` moved to step 7 (5-file limit). Files: `Game.kt`, `GameScore.kt`, `GamesController.kt`, `GamesService.kt`, `GameScoreRepository.kt`, overview in `SchneaggguessService.kt`, `UserService.kt` (account deletion) - compile.
7. **Tests** - security check 2026-12-22 (0 HIGH, 0 MEDIUM): fixed the daily index order and the `regionId` length on `/games/highscores` (400 "Region id is too long" over 40 characters); accepted: a daily score is not checked against the saved guesses (S8/S11), `/regions` and `/overview` count the pools on every call, the start limit lets requests through while Redis is down. 7a done 2026-12-22: `scripts/docker-test/fake_mapillary.py` (fixed world grid of photos, every 4th a normal photo, URLs valid 30 days, 401 for a wrong token) runs as a container in `run.sh`, the test server gets `MAPILLARY_TOKEN` / `MAPILLARY_API_URL` for it; `SchneaggguessService` uses `mapillaryPageUrl`. `scripts/docker-test/api_test.py` (every route, 2XX once, refusal matrix lines, fake Mapillary server), `scripts/docker-test/run.sh` (`MAPILLARY_API_URL` / token for the fake), unit tests - `run.sh` (whole thing).
8. **Towns only, even spread** (S26 to S28) - 8a: settlement outlines and Austrian places in the regions script and the seed. 8b: `SchneaggguessPhotoGround.kt` (settlements, areas, search boxes), `SchneaggguessPoolService.kt` (search per area, even choice), `SchneaggguessRegionService.kt` loads the settlements; unit tests. Simulated with the fake photo grid: about 1,800 searches fill all 18 pools, the World needs 394. The weekly run searches every area too, so full pools get more even. 8c: `SchneaggguessPhotoPicker.kt` (distance by region, asks Mapillary for each photo once per game); unit tests. 8d: level `TOWN` with the 10 main towns (S30) in the script, the seed and `SchneaggguessRegion.kt`; the app needs a zoom step for the new level, older test builds leave unknown levels out. 8e (in work, see the handover): big areas (S31), script written, seeds, tests and pool sizes open.
9. **Docs + hand-over** - `README.md` endpoints, `docs/domain-model.html`, Todo.md items ticked, contract reply to the client.

Every step: max 5 files, compile (not on the laptop), stop for review.

## Done criteria + verification
- `run.sh` green: every new route answers 2XX once, every refusal of the table is in the refusal matrix, the wrong-value pass gets no 5XX.
- Local run with the real token: every first-set region either listed (>= 50 photos) or logged as not covered; a region game and the daily start return 5 loadable photos.
- Older client calls (`/games/upsert` without the new fields, `/games/highscores`, `/games/globalranking`) answer as before.
- Daily: second daily start returns the same attempt; second daily score upload 409; everyone's pins only after the own guess.

## Open points
- Mapillary, checked with the real token 2026-12-21 (docs: https://www.mapillary.com/developer/api-documentation):
  - Search `bbox=left,bottom,right,top` smaller than 0.01 square degrees, `limit` up to 5000 (2000 came back in Dornbirn's centre in one call). Too large a box and a search that checked 15,000 images without reaching its limit both answer 500 with code 100.
  - `image_ids=` on `/images`: 100 ids in one call worked, unknown ids are left out (200). `?ids=` instead fails as a whole (400, code 100, subcode 33) when one id is unknown, so it is not used. A single unknown image: 400, code 100, subcode 33.
  - `computed_geometry` was filled for 30 of 30 images; `creator` = `{username, id}`.
  - Photo URLs load without the token and expire after about 30 days.
  - Panoramas exist (`camera_type` `spherical`, 7680 × 3840, equirectangular); the pool takes them like any photo, nothing in the answer tells them apart (open: client's 3D view, 2026-12-21).
  - Limits per app (docs): 10,000 searches and 60,000 entity requests per minute; over the limit: code 4.
- Which first-set regions pass 50 photos (small municipalities like Mäder): known after the first pool run.
- How the API test reaches a fake Mapillary from the server container (`run.sh` networking): settled in step 7.
