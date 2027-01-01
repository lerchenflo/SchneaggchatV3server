@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.games

import com.lerchenflo.schneaggchatv3server.games.model.Difficulty
import com.lerchenflo.schneaggchatv3server.games.model.Game
import com.lerchenflo.schneaggchatv3server.games.model.GameScore
import com.lerchenflo.schneaggchatv3server.games.model.GlobalRankingEntryResponse
import com.lerchenflo.schneaggchatv3server.games.model.GlobalRankingResponse
import com.lerchenflo.schneaggchatv3server.games.model.HighscoreEntryResponse
import com.lerchenflo.schneaggchatv3server.games.model.HighscoresResponse
import com.lerchenflo.schneaggchatv3server.games.model.LeaderboardPeriod
import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessRegionService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.DAILY_REGION_ID
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegionOverviewResponse
import com.lerchenflo.schneaggchatv3server.repository.GameScoreRepository
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessDailyRepository
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import com.lerchenflo.schneaggchatv3server.util.LogType
import com.lerchenflo.schneaggchatv3server.util.LoggingService
import com.lerchenflo.schneaggchatv3server.util.refuse
import org.bson.types.ObjectId
import org.springframework.dao.DuplicateKeyException
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.aggregate
import org.springframework.data.mongodb.core.aggregation.Aggregation
import org.springframework.data.mongodb.core.getCollectionName
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import kotlin.math.roundToLong
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

private const val LEADERBOARD_SIZE = 20

@Service
class GamesService(
    private val gameScoreRepository: GameScoreRepository,
    private val mongoTemplate: MongoTemplate,
    private val userLookupService: UserLookupService,
    private val loggingService: LoggingService,
    private val friendsLookupService: FriendsLookupService,
    private val schneaggguessRegionService: SchneaggguessRegionService,
    private val schneaggguessDailyRepository: SchneaggguessDailyRepository,
) {

    /** One user's best result for a game, reduced from the full submission history. */
    data class UserBestScore(
        val userId: ObjectId,
        val score: Long,
        val timeMillis: Long,
        val achievedAt: Instant,
    )

    /** One user's aggregated standing across all (game, difficulty) boards. */
    data class GlobalRankingRow(
        val userId: ObjectId,
        val points: Double,
        val boardsPlayed: Int,
        val gamesPlayed: Int,
    )

    companion object {
        /**
         * Converts per-board rankings into comparable global points: on each board a user earns
         * the share of other players they beat (0-100), so the board winner always gets 100
         * regardless of the game's score scale. Boards must be best-first; result is best-first.
         */
        internal fun accumulateGlobalPoints(boards: List<Pair<Game, List<UserBestScore>>>): List<GlobalRankingRow> {
            val points = mutableMapOf<ObjectId, Double>()
            val boardCounts = mutableMapOf<ObjectId, Int>()
            val games = mutableMapOf<ObjectId, MutableSet<Game>>()

            for ((game, ranked) in boards) {
                ranked.forEachIndexed { index, best ->
                    val boardPoints = if (ranked.size == 1) {
                        100.0
                    } else {
                        (ranked.size - 1 - index) / (ranked.size - 1).toDouble() * 100
                    }
                    points.merge(best.userId, boardPoints, Double::plus)
                    boardCounts.merge(best.userId, 1, Int::plus)
                    games.getOrPut(best.userId) { mutableSetOf() }.add(game)
                }
            }

            return points.map { (userId, total) ->
                GlobalRankingRow(
                    userId = userId,
                    points = total,
                    boardsPlayed = boardCounts.getValue(userId),
                    gamesPlayed = games.getValue(userId).size,
                )
            }.sortedWith(
                compareByDescending<GlobalRankingRow> { it.points }
                    .thenByDescending { it.boardsPlayed }
                    .thenBy { it.userId }
            )
        }
    }

    fun submitScore(
        game: Game,
        difficulty: Difficulty,
        score: Long,
        timeMillis: Long,
        requesterId: ObjectId,
        regionId: String? = null,
        dailyDay: Long? = null,
    ): GameScore {
        requireClientScores(game)
        requireValidScore(game, score, timeMillis)
        val place = requireValidPlace(game, difficulty, regionId, dailyDay)
        val saved = try {
            gameScoreRepository.save(
                GameScore(
                    userId = requesterId,
                    game = game,
                    difficulty = difficulty,
                    score = score,
                    timeMillis = timeMillis,
                    regionId = place.regionId,
                    dailyDay = place.dailyDay,
                )
            )
        } catch (e: DuplicateKeyException) {
            refuse(HttpStatus.CONFLICT, "The daily score of that day is already submitted")
        }
        loggingService.log(userId = requesterId, logType = LogType.GAME_SCORE_SUBMITTED, message = "${game.name} (${difficulty.name})")
        return saved
    }

    /** One player's result inside a batch submission. */
    data class BatchScore(
        val userId: ObjectId,
        val score: Long,
        val timeMillis: Long,
    )

    /**
     * Saves the results of a game played by several people on the requester's device, or of a
     * friend riding along in the requester's run ([Game.allowsFriendScores]). Restricted to games
     * outside the global ranking or explicitly allowing friend scores, and to the requester plus
     * accepted friends. Validation happens before anything is saved.
     */
    fun submitBatchScores(game: Game, difficulty: Difficulty, scores: List<BatchScore>, requesterId: ObjectId): List<GameScore> {
        requireClientScores(game)
        if (game.countsForGlobalRanking && !game.allowsFriendScores) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Batch submission is not allowed for ${game.name}")
        }
        require(scores.map { it.userId }.toSet().size == scores.size) { "Each player may only appear once per batch" }
        scores.forEach { requireValidScore(game, it.score, it.timeMillis) }

        val friends = friendsLookupService.getFriends(requesterId).toSet()
        val unauthorized = scores.map { it.userId }.filter { it != requesterId && it !in friends }
        if (unauthorized.isNotEmpty()) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Scores can only be submitted for yourself and your friends")
        }

        val saved = gameScoreRepository.saveAll(
            scores.map {
                GameScore(
                    userId = it.userId,
                    game = game,
                    difficulty = difficulty,
                    score = it.score,
                    timeMillis = it.timeMillis,
                )
            }
        )
        loggingService.log(
            userId = requesterId,
            logType = LogType.GAME_SCORE_SUBMITTED,
            message = "${game.name} (${difficulty.name}), batch of ${scores.size}",
        )
        return saved
    }

    private fun requireClientScores(game: Game) {
        require(!game.serverOnly) { "Results of ${game.name} are recorded by the server" }
    }

    /** Results of one live match, computed by the server itself, so nothing about them is checked. */
    fun recordServerScores(scores: List<ServerScore>) {
        gameScoreRepository.saveAll(
            scores.map {
                GameScore(userId = it.userId, game = it.game, score = it.score, timeMillis = it.timeMillis, regionId = it.regionId)
            }
        )
        scores.forEach { loggingService.log(userId = it.userId, logType = LogType.GAME_SCORE_SUBMITTED, message = "${it.game.name} (live)") }
    }

    /**
     * Rejects scores the game cannot actually produce. Win-counting games only accept at least one
     * win (their [Game.maxScore] caps how many one submission may carry), every game with a known
     * ceiling refuses anything above it, and games with a scoring rate ([Game.maxPointsPerSecond])
     * refuse more points than [timeMillis] allows, and games ranked by time ([Game.minTimeMillis])
     * refuse times faster than possible, so a patched client cannot own a board with an impossible
     * submission.
     */
    private fun requireValidScore(game: Game, score: Long, timeMillis: Long) {
        require(!game.sumsWins || score >= 1L) { "${game.name} only accepts a positive number of wins" }
        require(score >= game.minScore) { "${game.name} scores cannot be below ${game.minScore}" }
        game.maxScore?.let { max ->
            require(score <= max) { "${game.name} scores cannot exceed $max" }
        }
        game.maxPointsPerSecond?.let { rate ->
            // One second of grace for rounding; timeMillis / 1000 is at most ~9.2e15, so with the
            // small rates used here the product stays far below Long.MAX_VALUE
            val allowed = (timeMillis / 1000 + 1) * rate
            require(score <= allowed) { "${game.name} scores cannot exceed $rate points per second of run time" }
        }
        require(timeMillis >= game.minTimeMillis) { "${game.name} times cannot be below ${game.minTimeMillis} ms" }
    }

    private data class ScorePlace(val regionId: String?, val dailyDay: Long?)

    /** Where a SCHNEAGGGUESS score was played: a region, or a daily, which counts for Vorarlberg too. */
    private fun requireValidPlace(game: Game, difficulty: Difficulty, regionId: String?, dailyDay: Long?): ScorePlace {
        if (game != Game.SCHNEAGGGUESS) {
            require(regionId == null && dailyDay == null) { "regionId and dailyDay are only for SCHNEAGGGUESS" }
            return ScorePlace(regionId = null, dailyDay = null)
        }
        require(difficulty == Difficulty.MEDIUM) { "SCHNEAGGGUESS has no difficulty" }
        require((regionId == null) != (dailyDay == null)) { "SCHNEAGGGUESS needs either regionId or dailyDay" }
        if (dailyDay != null) {
            require(schneaggguessDailyRepository.findByDay(dailyDay) != null) { "No daily for that day" }
            return ScorePlace(regionId = DAILY_REGION_ID, dailyDay = dailyDay)
        }
        requireKnownRegion(regionId!!)
        return ScorePlace(regionId = regionId, dailyDay = null)
    }

    private fun requireKnownRegion(regionId: String) {
        require(schneaggguessRegionService.find(regionId) != null) { "Unknown region: $regionId" }
    }

    /**
     * One user's best result (or total wins, see [Game.sumsWins]) per (game, difficulty) board, best first;
     * only the scores of one SCHNEAGGGUESS region or daily when [regionId] or [dailyDay] is given.
     * Keywords: games, scores, best, ranking, highscore, board, user
     */
    private fun rankedBests(
        game: Game,
        difficulty: Difficulty,
        cutoffEpochSeconds: Long?,
        regionId: String? = null,
        dailyDay: Long? = null,
    ): List<UserBestScore> {
        // kotlin.time.Instant is stored as a nested {epochSeconds, nanosecondsOfSecond} doc,
        // so the period cutoff has to match on the epochSeconds field.
        var criteria = Criteria.where("game").`is`(game.name).and("difficulty").`is`(difficulty.name)
        cutoffEpochSeconds?.let { criteria = criteria.and("createdAt.epochSeconds").gte(it) }
        regionId?.let { criteria = criteria.and("regionId").`is`(it) }
        dailyDay?.let { criteria = criteria.and("dailyDay").`is`(it) }

        val aggregation = if (game.sumsWins) {
            // Total wins in the period; achievedAt is the latest win
            Aggregation.newAggregation(
                Aggregation.match(criteria),
                Aggregation.group("userId")
                    .first("userId").`as`("userId")
                    .sum("score").`as`("score")
                    .sum("timeMillis").`as`("timeMillis")
                    .max("createdAt").`as`("achievedAt"),
            )
        } else {
            Aggregation.newAggregation(
                Aggregation.match(criteria),
                Aggregation.sort(game.leaderboardSort()),
                Aggregation.group("userId")
                    .first("userId").`as`("userId")
                    .first("score").`as`("score")
                    .first("timeMillis").`as`("timeMillis")
                    .first("createdAt").`as`("achievedAt"),
            )
        }
        return mongoTemplate.aggregate<UserBestScore>(aggregation, mongoTemplate.getCollectionName<GameScore>())
            .mappedResults
            .sortedWith(game.leaderboardComparator())
    }

    fun getHighscores(
        game: Game,
        difficulty: Difficulty,
        period: LeaderboardPeriod,
        requesterId: ObjectId,
        regionId: String? = null,
    ): HighscoresResponse {
        if (regionId != null) {
            require(game == Game.SCHNEAGGGUESS) { "regionId is only for SCHNEAGGGUESS" }
            requireKnownRegion(regionId)
        }
        val ranked = rankedBests(game, difficulty, period.startEpochSeconds(), regionId = regionId)

        // Ranks are zero-based indexes into the full ranking, so the requester keeps their true
        // rank even when appended below the top entries.
        val rows = buildList {
            addAll(ranked.take(LEADERBOARD_SIZE).mapIndexed { index, best -> index to best })
            val requesterIndex = ranked.indexOfFirst { it.userId == requesterId }
            if (requesterIndex >= LEADERBOARD_SIZE) add(requesterIndex to ranked[requesterIndex])
        }

        return HighscoresResponse(
            gameId = game.name,
            difficulty = difficulty.name,
            period = period.name,
            entries = toHighscoreEntries(rows),
        )
    }

    /** Every daily score of [day] (epoch millis of 00:00 Europe/Vienna), best first. */
    fun getSchneaggguessDailyRanking(day: Long): List<HighscoreEntryResponse> {
        val ranked = rankedBests(Game.SCHNEAGGGUESS, Difficulty.MEDIUM, cutoffEpochSeconds = null, dailyDay = day)
        return toHighscoreEntries(ranked.mapIndexed { index, best -> index to best })
    }

    private data class RegionBestScore(
        val regionId: String,
        val userId: ObjectId,
        val score: Long,
        val timeMillis: Long,
        val achievedAt: Instant,
    )

    /**
     * Per region of [regionIds]: the requester's best SCHNEAGGGUESS result and place and the leader (a daily counts for Vorarlberg).
     * Keywords: schneaggguess, regions, overview, best, score, place, leader
     */
    fun getSchneaggguessOverview(requesterId: ObjectId, regionIds: List<String>): List<SchneaggguessRegionOverviewResponse> {
        val game = Game.SCHNEAGGGUESS
        val aggregation = Aggregation.newAggregation(
            Aggregation.match(Criteria.where("game").`is`(game.name).and("regionId").`in`(regionIds)),
            Aggregation.sort(game.leaderboardSort()),
            Aggregation.group("regionId", "userId")
                .first("regionId").`as`("regionId")
                .first("userId").`as`("userId")
                .first("score").`as`("score")
                .first("timeMillis").`as`("timeMillis")
                .first("createdAt").`as`("achievedAt"),
        )
        val bestsByRegion = mongoTemplate.aggregate<RegionBestScore>(aggregation, mongoTemplate.getCollectionName<GameScore>())
            .mappedResults
            .groupBy({ it.regionId }, { UserBestScore(it.userId, it.score, it.timeMillis, it.achievedAt) })

        return regionIds.map { regionId ->
            val ranked = bestsByRegion[regionId].orEmpty().sortedWith(game.leaderboardComparator())
            val myIndex = ranked.indexOfFirst { it.userId == requesterId }
            val mine = ranked.getOrNull(myIndex)
            val top = ranked.firstOrNull()
            SchneaggguessRegionOverviewResponse(
                regionId = regionId,
                myBestScore = mine?.score,
                myBestTimeMillis = mine?.timeMillis,
                myRank = mine?.let { myIndex + 1 },
                playerCount = ranked.size,
                topUserId = top?.userId?.toHexString(),
                topScore = top?.score,
            )
        }
    }

    private fun toHighscoreEntries(rows: List<Pair<Int, UserBestScore>>): List<HighscoreEntryResponse> {
        val usernames = userLookupService.findAllById(rows.map { it.second.userId })
            .associate { (val id, val username) -> id to username }
        return rows.map { [index, best] ->
            HighscoreEntryResponse(
                rank = index + 1,
                userId = best.userId.toHexString(),
                username = usernames[best.userId] ?: "Unknown",
                score = best.score,
                timeMillis = best.timeMillis,
                achievedAt = best.achievedAt.toEpochMilliseconds(),
            )
        }
    }

    fun getGlobalRanking(period: LeaderboardPeriod, requesterId: ObjectId): GlobalRankingResponse {
        val cutoff = period.startEpochSeconds()
        val boards = Game.entries.filter { it.countsForGlobalRanking }.flatMap { game ->
            Difficulty.entries.map { difficulty -> game to rankedBests(game, difficulty, cutoff) }
        }
        val ranked = accumulateGlobalPoints(boards)

        // Ranks are zero-based indexes into the full ranking, so the requester keeps their true
        // rank even when appended below the top entries.
        val rows = buildList {
            addAll(ranked.take(LEADERBOARD_SIZE).mapIndexed { index, row -> index to row })
            val requesterIndex = ranked.indexOfFirst { it.userId == requesterId }
            if (requesterIndex >= LEADERBOARD_SIZE) add(requesterIndex to ranked[requesterIndex])
        }

        val usernames = userLookupService.findAllById(rows.map { it.second.userId })
            .associate { it.id to it.username }

        return GlobalRankingResponse(
            period = period.name,
            entries = rows.map { (index, row) ->
                GlobalRankingEntryResponse(
                    rank = index + 1,
                    userId = row.userId.toHexString(),
                    username = usernames[row.userId] ?: "Unknown",
                    points = row.points.roundToLong(),
                    boardsPlayed = row.boardsPlayed,
                    gamesPlayed = row.gamesPlayed,
                )
            },
        )
    }
}
