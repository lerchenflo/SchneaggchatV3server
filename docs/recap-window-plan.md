# Recap window - Plan
Status: in progress, step 1 built 2026-12-10 (uncommitted, waiting for review) · Date: 2026-12-10
**Deadline: released before 15 Dec 2026** (the app shows the Recap from 15 Dec, `RecapAvailability.kt` in the client).

## Goal
The Recap of year Y counts only data from **15 Dec Y-1 00:00 to 15 Dec Y 00:00 (Europe/Vienna)**, so up to and including 14 Dec. 15 Dec is the Recap day: from then on nothing in the Recap changes, and nobody can watch other users' message counts go up live.

## Findings (checked 2026-12-10)
- Today the window is the calendar year: `RecapService.kt:104-105` (`ZonedDateTime.of(year, 1, 1, ...)` to `year + 1`). The Recap is computed on every request, so from 15 to 31 Dec the current year is live.
- Other users' data in the Recap:
  - Global leaderboard (`buildLeaderboard`, `RecapService.kt:433`): top 20 senders of all users with their message count. Live inside the window → fixed by the new end.
  - Map leaderboard (`buildMapLeaderboard`, `:506`): edits per user, inside the window → fixed by the new end.
  - Beta tester (`buildBetaTesterRecap`, `:567`): exception count of every user by name, **all-time, no end** → gets the window end.
  - Games leaderboard (`buildGamesLeaderboard`, `:540`): the games ranking of the games feature (calendar year / all-time), already visible live in the app's game ranking. Not changed.
- Every other statistic uses `yearStart` / `yearEnd` from `buildRecap` (also `RecapChatHabits.kt`, `RecapLogStats.kt`, `RecapFeedbackBuilder.kt`), so one change moves them all.
- Per-month statistics (`:206`, `:292`) group by month 1-12: December then holds 15-31 Dec of Y-1 plus 1-14 Dec of Y, together about one month. No wire change.
- App texts say "this year" / "In 2026", no dates: no app change needed.

## Decisions
| # | Question | Decision | Why | Date |
|---|----------|----------|-----|------|
| 1 | Window | 15 Dec Y-1 00:00 to 15 Dec Y 00:00, Europe/Vienna (data until the end of 14 Dec) | 15 Dec is the Recap day; frozen when it appears | 2026-12-10 |
| 2 | Recap 2026 start | 15 Dec 2025, same rule for every year (also 2024 / 2025) | One rule | 2026-12-10 |
| 3 | Beta tester list | Still all years, but only until the window end | Frozen during the season too | 2026-12-10 |
| 4 | Date library | kotlinx-datetime instead of `java.time` in Recap (moved here from step 5 of `docs/radar-warner-plan.md`) | Project CLAUDE.md forbids `java.time`; user request 2026-12-10 | 2026-12-10 |
| 5 | When | Own task, first in the next session, before the radar warner | Deadline 15 Dec | 2026-12-10 |

## Design
- One shared function, e.g. `recapWindow(year): Pair<Long, Long>` (epoch seconds) in `RecapService.kt`: `LocalDate(year - 1, 12, 15).atStartOfDayIn(TimeZone.of("Europe/Vienna"))` to `LocalDate(year, 12, 15).atStartOfDayIn(...)`.
- `buildBetaTesterRecap`: the aggregation also matches `timestamp.epochSeconds < yearEnd`.
- `java.time` → kotlinx-datetime: `ZoneId`/`ZonedDateTime`/`LocalDate`/`Year` → `TimeZone.of("Europe/Vienna")`, `toLocalDateTime(zone)`, `LocalDate`, `atStartOfDayIn`, `Clock.System.todayIn(zone).year`. Keep the year range check in `RecapController.kt` (`FIRST_RECAP_YEAR..currentYear`).
- `RecapController`: the current year before 15 Dec (dev settings) still works and shows the unfinished window; only reachable from the developer settings.

## Steps
1. `build.gradle.kts` (kotlinx-datetime 0.8.0, same as the app), `user/recap/RecapService.kt` (window, beta tester end, kotlinx-datetime), `user/recap/RecapController.kt` (kotlinx-datetime), `src/test/.../RecapStatsTest.kt` (window edges: 14 Dec 23:59:59 Vienna counts, 15 Dec 00:00 doesn't, 15 Dec of last year counts; winter time UTC+1) - check: compile + `scripts/docker-test/run.sh unit` + `run.sh api` (recap route) - risk: day / hour buckets after the date library switch - rollback: revert.
2. Release before 15 Dec (server only).

## Done criteria + verification
- Tests above green; `run.sh` green.
- Debug server: a message sent "now" (after 15 Dec) does not change the Recap of the current year; the global leaderboard stays the same on reload.

## Open points
(none)
