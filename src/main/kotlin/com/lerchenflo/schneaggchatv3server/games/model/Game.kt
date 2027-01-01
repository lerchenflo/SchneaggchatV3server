package com.lerchenflo.schneaggchatv3server.games.model

import com.lerchenflo.schneaggchatv3server.games.GamesService
import org.springframework.data.domain.Sort

enum class Game(
    val higherScoreWins: Boolean,
    val lowerTimeWins: Boolean,
    // Offline party games keep their own boards but never feed the cross-game ranking
    val countsForGlobalRanking: Boolean = true,
    // Win-counting games: every submission carries a number of wins (score >= 1, at most maxScore)
    // and the board ranks the sum per user instead of the best single submission
    val sumsWins: Boolean = false,
    // Highest score this game can possibly produce; anything above it is a forged submission.
    // null = no known upper bound (endless games).
    val maxScore: Long? = null,
    // Lowest score this game can produce. Only matters for boards ranked ascending
    // (higherScoreWins = false), where a forged small score would otherwise top the board.
    val minScore: Long = 0,
    // Most points a run can earn per second of its reported timeMillis (plus one second of grace);
    // for endless games whose ceiling depends on how long the run lasted. null = no rate limit.
    val maxPointsPerSecond: Long? = null,
    // Shortest timeMillis a real run can take. Only matters for games ranked by time alone,
    // where a forged tiny time would otherwise top the board. 0 = no floor.
    val minTimeMillis: Long = 0,
    // Online games whose client may also submit a score for a friend of the player through
    // /games/upsertbatch (Schneagg Rodeo: a lassoed friend rides along and gets the run's score),
    // even though the game counts for the global ranking.
    val allowsFriendScores: Boolean = false,
    // The server plays the game itself (games/live) and writes the results; clients can't submit any.
    val serverOnly: Boolean = false,
) {
    TETRIS(higherScoreWins = true, lowerTimeWins = true),
    TOWERSTACK(higherScoreWins = true, lowerTimeWins = true),
    SCHNEAGGAHUS(higherScoreWins = true, lowerTimeWins = false),
    MORSE(higherScoreWins = true, lowerTimeWins = true),
    GRIDRUSH(higherScoreWins = true, lowerTimeWins = true),
    ODDONEOUT(higherScoreWins = true, lowerTimeWins = true),
    GAME_2048(higherScoreWins = true, lowerTimeWins = true),

    // Puzzles are drawn at random and differ in size, so the score is the number of letters the
    // grid took to fill - a denser grid is worth more, the solve time ranks equal grids.
    // Difficulty encodes the puzzle language (LOW = German, HIGH = English), not hardness.
    CROSSWORD(higherScoreWins = true, lowerTimeWins = true),

    // Score is the number of letters typed to solve it (5 on the first guess, 30 on the sixth),
    // so FEWER wins here; time breaks ties. Difficulty encodes the word language.
    // Ranked ascending, so the floor is what needs guarding, not just the ceiling.
    WORDLE(higherScoreWins = false, lowerTimeWins = true, minScore = 5, maxScore = 30),

    // Endless runner without a difficulty setting (always MEDIUM). More points win; on equal points
    // the shorter run wins. Points are distance / 10 (at most 18 per second at top speed) plus 25 per
    // lassoed snail (one throw per 0.8 s at most, so at most 31.25 per second) - 50 per second of run
    // time is out of reach. The flat cap equals ~2.8 hours at that impossible pace.
    // A friend lassoed during a run rides along; the client submits the run's score for them too
    // via /games/upsertbatch (allowsFriendScores), with the same limits.
    SCHNEAGG_RODEO(higherScoreWins = true, lowerTimeWins = true, maxScore = 500_000, maxPointsPerSecond = 50, allowsFriendScores = true),

    // Snail Rush alone on the phone, without a difficulty (always MEDIUM); the online match is RUNNER_LIVE
    // and writes no score here. 1 point per metre plus 10 per coin, 20 with double points. The run gets faster
    // without end: 56 metres per second after 5 minutes, on average about 35 until then. With a magnet and double points a moment
    // can bring more than the limit, but the limit is for the average of the whole run, far above what coins and metres reach there.
    SNAIL_RUSH(higherScoreWins = true, lowerTimeWins = true, maxScore = 2_000_000, maxPointsPerSecond = 450),

    // Offline games played on one phone; the host submits every player's result via /games/upsertbatch.
    // Final score of a finished game; timeMillis is always 0.
    // Theoretical maximum of this variant is 424 (105 upper + 35 bonus + 284 lower); the cap leaves headroom.
    YATZI(higherScoreWins = true, lowerTimeWins = true, countsForGlobalRanking = false, maxScore = 1000),

    // Three-dart average x100 of a finished game; timeMillis is always 0.
    // Difficulty encodes the countdown (LOW = 301, HIGH = 501), not hardness.
    // A three-dart average can never exceed 180.00, so 18000 is the hard ceiling.
    DART_COUNTER(higherScoreWins = true, lowerTimeWins = true, countsForGlobalRanking = false, maxScore = 18000),

    // One submission per winning player (score = 1); the board shows the number of wins. timeMillis is always 0.
    UNDERCOVER(higherScoreWins = true, lowerTimeWins = true, countsForGlobalRanking = false, sumsWins = true, maxScore = 1),

    // One submission per finished match carrying the player's won rounds; the board shows the total
    // number of wins. timeMillis is always 0. 100 wins in one match is already far beyond a real evening.
    TIC_TAC_TOE(higherScoreWins = true, lowerTimeWins = true, countsForGlobalRanking = false, sumsWins = true, maxScore = 100),

    // Same as TIC_TAC_TOE: one submission per finished match with the player's won rounds, summed on the board.
    // In a 2 vs 2 match every team member gets the team's wins. timeMillis is always 0, difficulty always MEDIUM.
    FOUR_IN_A_ROW(higherScoreWins = true, lowerTimeWins = true, countsForGlobalRanking = false, sumsWins = true, maxScore = 100),

    // Jass counter played on one phone: every member of the winning team (platform users only) gets one
    // submission with score 1 via /games/upsertbatch; a game has one winner team, so one upload carries at
    // most one win per player. The board shows the sum of wins. timeMillis is always 0, difficulty always MEDIUM.
    JASS_COUNTER(higherScoreWins = true, lowerTimeWins = true, countsForGlobalRanking = false, sumsWins = true, maxScore = 1),

    // Daily C puzzle without a difficulty (always MEDIUM): 100 / 60 / 30 points for solving on the
    // first / second / third try, failed runs submit nothing. The solve time ranks equal points.
    C_CHALLENGE(higherScoreWins = true, lowerTimeWins = true, maxScore = 100),

    // Feature quiz without a difficulty (always MEDIUM): score = correct answers of a round, timeMillis
    // = the round's answering time (paused while the player votes on feedback entries). No upper cap,
    // so the client can change the round size without a server change.
    FEATURE_QUIZ(higherScoreWins = true, lowerTimeWins = true),

    // Solo logic puzzle generated on the device; difficulty is the board size (three separate boards).
    // Score is always 0, so only the time ranks: solve time plus 30 s per hint, lower wins. Sent once
    // per solved puzzle. Even the smallest board (19 cells) cannot be solved in under 5 seconds.
    HONEYCOMB(higherScoreWins = true, lowerTimeWins = true, maxScore = 0, minTimeMillis = 5_000),

    // Photo location guessing without a difficulty (always MEDIUM): 5 rounds of at most 5,000 points.
    // A score belongs to one region (regionId) or to one daily (dailyDay, counted for Vorarlberg too).
    SCHNEAGGGUESS(higherScoreWins = true, lowerTimeWins = true, maxScore = 25_000),

    // Live game over /gamews: one win per match for every human of the winning team, summed on the board.
    // timeMillis is always 0, difficulty always MEDIUM.
    SCHNEAGG_IO(higherScoreWins = true, lowerTimeWins = true, sumsWins = true, maxScore = 1, serverOnly = true);

    /** Best result first: score, then time as tiebreaker, earliest submission wins full ties. */
    fun leaderboardSort(): Sort = Sort.by(
        Sort.Order(if (higherScoreWins) Sort.Direction.DESC else Sort.Direction.ASC, "score"),
        Sort.Order(if (lowerTimeWins) Sort.Direction.ASC else Sort.Direction.DESC, "timeMillis"),
        Sort.Order(Sort.Direction.ASC, "createdAt"),
    )

    /** Same ordering as [leaderboardSort], for ranking per-user bests in memory. */
    fun leaderboardComparator(): Comparator<GamesService.UserBestScore> {
        val byScore =
            if (higherScoreWins) compareByDescending<GamesService.UserBestScore> { it.score }
            else compareBy<GamesService.UserBestScore> { it.score }
        val byTime =
            if (lowerTimeWins) compareBy<GamesService.UserBestScore> { it.timeMillis }
            else compareByDescending<GamesService.UserBestScore> { it.timeMillis }
        return byScore.then(byTime).thenBy { it.achievedAt }
    }

    companion object {
        fun fromId(id: String): Game? = entries.find { it.name.equals(id, ignoreCase = true) }
    }
}
