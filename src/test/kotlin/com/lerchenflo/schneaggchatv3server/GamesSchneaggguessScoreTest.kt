package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.GamesService
import com.lerchenflo.schneaggchatv3server.games.model.Difficulty
import com.lerchenflo.schneaggchatv3server.games.model.Game
import com.lerchenflo.schneaggchatv3server.games.model.GameScore
import com.lerchenflo.schneaggchatv3server.games.model.LeaderboardPeriod
import com.lerchenflo.schneaggchatv3server.repository.GameScoreRepository
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessDailyRepository
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.usermodel.User
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.bson.Document
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import org.springframework.dao.DuplicateKeyException
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.aggregate
import org.springframework.data.mongodb.core.aggregation.Aggregation
import org.springframework.data.mongodb.core.aggregation.AggregationResults
import org.springframework.data.mongodb.core.getCollectionName
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class GamesSchneaggguessScoreTest {

    private val today = 1_766_358_000_000L
    private val user = ObjectId()
    private val scoreRepository = mockk<GameScoreRepository>()
    private val dailyRepository = mockk<SchneaggguessDailyRepository>()
    private val mongoTemplate = mockk<MongoTemplate>()
    private val userLookupService = mockk<UserLookupService>()
    private val service = GamesService(
        gameScoreRepository = scoreRepository,
        mongoTemplate = mongoTemplate,
        userLookupService = userLookupService,
        loggingService = mockk(relaxed = true),
        friendsLookupService = mockk(),
        schneaggguessRegionService = schneaggguessTestRegions,
        schneaggguessDailyRepository = dailyRepository,
    )

    init {
        every { scoreRepository.save(any<GameScore>()) } answers { firstArg() }
        every { dailyRepository.findByDay(any()) } returns null
        every { dailyRepository.findByDay(today) } returns mockk()
    }

    private fun submit(
        game: Game = Game.SCHNEAGGGUESS,
        difficulty: Difficulty = Difficulty.MEDIUM,
        score: Long = 18_000,
        regionId: String? = null,
        dailyDay: Long? = null,
    ) = service.submitScore(game, difficulty, score, timeMillis = 90_000, requesterId = user, regionId = regionId, dailyDay = dailyDay)

    @Test
    fun `region score is saved with its region`() {
        val saved = submit(regionId = "AT-8-803")

        assertEquals("AT-8-803", saved.regionId)
        assertNull(saved.dailyDay)
    }

    @Test
    fun `daily score counts for Vorarlberg`() {
        val saved = submit(dailyDay = today)

        assertEquals("AT-8", saved.regionId)
        assertEquals(today, saved.dailyDay)
    }

    @Test
    fun `second daily score of a day is refused with 409`() {
        every { scoreRepository.save(any<GameScore>()) } throws DuplicateKeyException("daily_day_user_idx")

        val error = assertFailsWith<ResponseStatusException> { submit(dailyDay = today) }

        assertEquals(HttpStatus.CONFLICT, error.statusCode)
    }

    @Test
    fun `refuses a daily score without a daily for that day`() {
        assertFailsWith<IllegalArgumentException> { submit(dailyDay = today + 86_400_000) }
        verify(exactly = 0) { scoreRepository.save(any<GameScore>()) }
    }

    @Test
    fun `needs exactly one of region and daily`() {
        assertFailsWith<IllegalArgumentException> { submit() }
        assertFailsWith<IllegalArgumentException> { submit(regionId = "AT-8", dailyDay = today) }
    }

    @Test
    fun `refuses an unknown region, a difficulty and more than 25000 points`() {
        assertFailsWith<IllegalArgumentException> { submit(regionId = "AT-9") }
        assertFailsWith<IllegalArgumentException> { submit(regionId = "AT-8", difficulty = Difficulty.HIGH) }
        assertFailsWith<IllegalArgumentException> { submit(regionId = "AT-8", score = 25_001) }
    }

    @Test
    fun `other games keep working and may not name a region or daily`() {
        val saved = submit(game = Game.TETRIS, score = 1234)

        assertNull(saved.regionId)
        assertFailsWith<IllegalArgumentException> { submit(game = Game.TETRIS, regionId = "AT-8") }
        assertFailsWith<IllegalArgumentException> { submit(game = Game.TETRIS, dailyDay = today) }
    }

    @Test
    fun `region board only for Schneaggguess and known regions`() {
        assertFailsWith<IllegalArgumentException> {
            service.getHighscores(Game.TETRIS, Difficulty.MEDIUM, LeaderboardPeriod.ALL_TIME, user, regionId = "AT-8")
        }
        assertFailsWith<IllegalArgumentException> {
            service.getHighscores(Game.SCHNEAGGGUESS, Difficulty.MEDIUM, LeaderboardPeriod.ALL_TIME, user, regionId = "AT-9")
        }
    }

    @Test
    fun `daily ranking lists every score of that day, best first`() {
        val anna = ObjectId()
        val ben = ObjectId()
        val pipeline = slot<Aggregation>()
        every { mongoTemplate.getCollectionName<GameScore>() } returns "scores"
        every {
            mongoTemplate.aggregate<GamesService.UserBestScore>(capture(pipeline), "scores")
        } returns AggregationResults(
            listOf(
                GamesService.UserBestScore(ben, 12_000, 80_000, Instant.fromEpochSeconds(2)),
                GamesService.UserBestScore(anna, 21_000, 95_000, Instant.fromEpochSeconds(1)),
            ),
            Document(),
        )
        every { userLookupService.findAllById(any()) } returns listOf(
            mockk<User> { every { id } returns anna; every { username } returns "anna" },
            mockk<User> { every { id } returns ben; every { username } returns "ben" },
        )

        val entries = service.getSchneaggguessDailyRanking(today)

        assertEquals(listOf("anna" to 1, "ben" to 2), entries.map { it.username to it.rank })
        assertTrue(pipeline.captured.toString().contains("\"dailyDay\" : $today"), pipeline.captured.toString())
    }
}
