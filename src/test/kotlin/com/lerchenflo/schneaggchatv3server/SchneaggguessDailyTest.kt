package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitService
import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitTier
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessDailyService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoPicker
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoUpdates
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessRegionService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDaily
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyAttempt
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyGuess
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.repository.GameScoreRepository
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessDailyAttemptRepository
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessDailyRepository
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import com.mongodb.client.result.UpdateResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.bson.Document
import org.bson.types.ObjectId
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.dao.DuplicateKeyException
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.UpdateDefinition
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** The daily set, the player's attempt and guesses (docs/schneaggguess-plan.md, S13, S15, S16, S18). */
class SchneaggguessDailyTest {

    private val now = Instant.parse("2026-12-22T10:00:00Z")
    private val today = Instant.parse("2026-12-21T23:00:00Z").toEpochMilliseconds()
    private val player = ObjectId()

    private val photoRepository = mockk<SchneaggguessPhotoRepository>()
    private val dailyRepository = mockk<SchneaggguessDailyRepository>()
    private val attemptRepository = mockk<SchneaggguessDailyAttemptRepository>()
    private val photoUpdates = mockk<SchneaggguessPhotoUpdates>(relaxed = true)
    private val rateLimitService = mockk<RateLimitService>(relaxed = true)
    private val mongoTemplate = mockk<MongoTemplate>()
    private val friendsLookupService = mockk<FriendsLookupService>()
    private val gameScoreRepository = mockk<GameScoreRepository>()
    private val photoPicker = SchneaggguessPhotoPicker(mockk<MapillaryClient>(), photoUpdates, SchneaggguessRegionService()).apply { random = Random(5) }
    private val service = SchneaggguessDailyService(
        photoRepository, dailyRepository, attemptRepository, photoPicker, photoUpdates, rateLimitService, mongoTemplate, friendsLookupService,
        gameScoreRepository,
    ).apply {
        random = Random(5)
        clock = object : Clock {
            override fun now() = this@SchneaggguessDailyTest.now
        }
    }

    private val insertedDaily = slot<SchneaggguessDaily>()
    private val insertedAttempt = slot<SchneaggguessDailyAttempt>()

    /** [count] Vorarlberg photos 300 m apart, with URLs valid for 20 more days. */
    private fun vorarlbergPool(count: Int, isPanorama: (Int) -> Boolean = { false }) = (0 until count).map {
        SchneaggguessPhoto(
            regionId = "AT-8", imageId = "${1000 + it}", lat = 47.400 + it / 10 * 0.0027, long = 9.725 + it % 10 * 0.004,
            photographer = "anna", panorama = isPanorama(it), compassAngle = 33.0, addedAt = now, lastCheckedAt = now,
            url = "https://cdn.example/${1000 + it}.jpg", urlExpiresAt = now + 20.days,
        )
    }

    private fun dailyOf(day: Long, photos: List<SchneaggguessPhoto>) = SchneaggguessDaily(
        day = day,
        photos = photos.map {
            SchneaggguessDailyPhoto(
                photoId = it.id, imageId = it.imageId, lat = it.lat, long = it.long, photographer = it.photographer,
                panorama = it.panorama, compassAngle = it.compassAngle, url = it.url!!, urlExpiresAt = it.urlExpiresAt!!,
            )
        },
        createdAt = Instant.fromEpochMilliseconds(day),
    )

    @BeforeEach
    fun noDailyYet() {
        every { dailyRepository.findByDay(any()) } returns null
        every { dailyRepository.findAll() } returns emptyList()
        every { dailyRepository.insert(capture(insertedDaily)) } answers { insertedDaily.captured }
        every { attemptRepository.findByUserIdAndDay(any(), any()) } returns null
        every { attemptRepository.insert(capture(insertedAttempt)) } answers { insertedAttempt.captured }
        every { gameScoreRepository.existsByUserIdAndDailyDay(any(), any()) } returns false
    }

    @Test
    fun `the first start of the day picks 5 panoramas no daily used yet and keeps their URLs`() {
        val pool = vorarlbergPool(100) { it % 10 == 0 }
        every { photoRepository.findByRegionId("AT-8") } returns pool
        every { dailyRepository.findAll() } returns listOf(dailyOf(today - 1.days.inWholeMilliseconds, listOf(pool[0], pool[10])))

        val game = service.start(player)

        val daily = insertedDaily.captured
        assertEquals(daily.photos.map { it.imageId }, game.photos.map { it.imageId })
        assertEquals(today, game.day)
        assertEquals("AT-8", game.regionId)
        assertEquals(today, daily.day)
        assertEquals(5, daily.photos.size)
        assertTrue(daily.photos.all { it.panorama })
        assertTrue(daily.photos.none { it.imageId in setOf("1000", "1010") })
        assertTrue(daily.photos.all { it.url == "https://cdn.example/${it.imageId}.jpg" && it.urlExpiresAt == now + 20.days })
        assertEquals(SchneaggguessDailyAttempt(insertedAttempt.captured.id, player, today, now), insertedAttempt.captured)
        assertTrue(game.guesses.isEmpty())
        verify { photoUpdates.markSeen(daily.photos.map { it.photoId }, player, now) }
        verify { rateLimitService.requireWithinUserLimit(player, RateLimitTier.SCHNEAGGGUESS_START) }
    }

    @Test
    fun `a later start the same day resumes the same daily and attempt`() {
        val daily = dailyOf(today, vorarlbergPool(5))
        val attempt = SchneaggguessDailyAttempt(
            userId = player, day = today, startedAt = now - 1.days / 4,
            guesses = listOf(SchneaggguessDailyGuess(1, 47.4, 9.7, 4200, 9000, now)),
        )
        every { dailyRepository.findByDay(today) } returns daily
        every { attemptRepository.findByUserIdAndDay(player, today) } returns attempt

        val game = service.start(player)

        assertEquals(daily.photos.map { it.imageId }, game.photos.map { it.imageId })
        assertEquals(listOf(1 to 4200), game.guesses.map { it.round to it.points })
        assertFalse(game.scoreSubmitted)
        verify(exactly = 0) { dailyRepository.insert(any<SchneaggguessDaily>()) }
        verify(exactly = 0) { photoUpdates.markSeen(any(), any(), any()) }
    }

    @Test
    fun `after the final score upload the start says the daily is over`() {
        every { dailyRepository.findByDay(today) } returns dailyOf(today, vorarlbergPool(5))
        every { attemptRepository.findByUserIdAndDay(player, today) } returns SchneaggguessDailyAttempt(
            userId = player, day = today, startedAt = now - 1.days / 4,
            guesses = (1..5).map { SchneaggguessDailyGuess(it, 47.4, 9.7, 4000, 9000, now) },
        )
        every { gameScoreRepository.existsByUserIdAndDailyDay(player, today) } returns true

        assertTrue(service.start(player).scoreSubmitted)
    }

    @Test
    fun `when every photo was in a daily, the ones of the oldest dailies come back`() {
        val pool = vorarlbergPool(7)
        every { photoRepository.findByRegionId("AT-8") } returns pool
        every { dailyRepository.findAll() } returns listOf(
            dailyOf(today - 2.days.inWholeMilliseconds, pool.take(5)),
            // Photo 1000 was in both, so it counts as used on the later day
            dailyOf(today - 1.days.inWholeMilliseconds, listOf(pool[5], pool[6], pool[0])),
        )

        service.start(player)

        val chosen = insertedDaily.captured.photos.map { it.imageId }.toSet()
        assertTrue(chosen.containsAll(setOf("1001", "1002", "1003", "1004")), chosen.toString())
        assertEquals(5, chosen.size)
    }

    @Test
    fun `two first starts at the same moment play the same daily`() {
        val faster = dailyOf(today, vorarlbergPool(5))
        every { photoRepository.findByRegionId("AT-8") } returns vorarlbergPool(100)
        every { dailyRepository.findByDay(today) } returnsMany listOf(null, faster)
        every { dailyRepository.insert(any<SchneaggguessDaily>()) } throws DuplicateKeyException("day")

        assertEquals(faster.photos.map { it.imageId }, service.start(player).photos.map { it.imageId })
    }

    @Test
    fun `without 5 loadable photos the daily is 503 and nothing is stored`() {
        every { photoRepository.findByRegionId("AT-8") } returns vorarlbergPool(3)

        val refusal = assertFailsWith<ResponseStatusException> { service.start(player) }

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, refusal.statusCode)
        verify(exactly = 0) { dailyRepository.insert(any<SchneaggguessDaily>()) }
        verify(exactly = 0) { attemptRepository.insert(any<SchneaggguessDailyAttempt>()) }
    }

    @Test
    fun `the day starts at midnight in Vienna, also in summer`() {
        assertEquals(today, SchneaggguessDailyService.dayOf(Instant.parse("2026-12-22T22:59:59Z")))
        assertEquals(Instant.parse("2026-12-22T23:00:00Z").toEpochMilliseconds(), SchneaggguessDailyService.dayOf(Instant.parse("2026-12-22T23:00:00Z")))
        assertEquals(Instant.parse("2026-06-30T22:00:00Z").toEpochMilliseconds(), SchneaggguessDailyService.dayOf(Instant.parse("2026-07-01T21:59:00Z")))
    }

    private fun attemptWith(vararg rounds: Int) = SchneaggguessDailyAttempt(
        userId = player, day = today, startedAt = now,
        guesses = rounds.map { SchneaggguessDailyGuess(it, 47.4, 9.7, 1000 * it, 5000L * it, now) },
    )

    private fun guess(round: Int, points: Int = 1000 * round, day: Long = today) =
        service.guess(player, day = day, round = round, lat = 47.4, long = 9.7, points = points, timeMillis = 5000L * round)

    @Test
    fun `a guess is saved only as the next round`() {
        every { attemptRepository.findByUserIdAndDay(player, today) } returns attemptWith(1)
        val query = slot<Query>()
        every { mongoTemplate.updateFirst(capture(query), any<UpdateDefinition>(), any<Class<*>>()) } returns UpdateResult.acknowledged(1, 1, null)

        assertEquals(2000, guess(2).points)

        assertEquals(1, (query.captured.queryObject["guesses"] as Document)["\$size"])
    }

    @Test
    fun `the same guess again answers like the first time, another one for that round is refused`() {
        every { attemptRepository.findByUserIdAndDay(player, today) } returns attemptWith(1, 2)

        assertEquals(2000, guess(2).points)
        assertEquals(HttpStatus.CONFLICT, assertFailsWith<ResponseStatusException> { guess(2, points = 2500) }.statusCode)
        verify(exactly = 0) { mongoTemplate.updateFirst(any<Query>(), any<UpdateDefinition>(), any<Class<*>>()) }
    }

    @Test
    fun `rounds must be guessed in order`() {
        every { attemptRepository.findByUserIdAndDay(player, today) } returns attemptWith(1)

        assertEquals(HttpStatus.CONFLICT, assertFailsWith<ResponseStatusException> { guess(3) }.statusCode)
    }

    @Test
    fun `a past day is over, a day without a started daily is unknown`() {
        assertEquals(HttpStatus.CONFLICT, assertFailsWith<ResponseStatusException> { guess(1, day = today - 1.days.inWholeMilliseconds) }.statusCode)
        assertEquals(HttpStatus.NOT_FOUND, assertFailsWith<ResponseStatusException> { guess(1) }.statusCode)
    }

    @Test
    fun `everyone's pins of a round only after the own guess, without the own one`() {
        val anna = ObjectId()
        val stranger = ObjectId()
        every { attemptRepository.findByUserIdAndDay(player, today) } returns attemptWith(1, 2)
        every { friendsLookupService.getFriends(player) } returns listOf(anna)
        every { attemptRepository.findByDay(today) } returns listOf(
            attemptWith(1, 2),
            // The stranger is further, Anna hasn't guessed round 2 yet
            attemptWith(1, 2, 3).copy(userId = stranger),
            attemptWith(1).copy(userId = anna),
        )

        assertEquals(HttpStatus.FORBIDDEN, assertFailsWith<ResponseStatusException> { service.othersGuesses(player, today, 3) }.statusCode)
        assertEquals(listOf(stranger.toHexString() to 2000), service.othersGuesses(player, today, 2).map { it.userId to it.points })
        assertEquals(listOf(anna, stranger).map { it.toHexString() }, service.othersGuesses(player, today, 1).map { it.userId })
    }

    @Test
    fun `at most 50 pins, every friend and then the best of the others`() {
        fun attemptOf(userId: ObjectId, points: Int, timeMillis: Long = 5000) = SchneaggguessDailyAttempt(
            userId = userId, day = today, startedAt = now, guesses = listOf(SchneaggguessDailyGuess(1, 47.4, 9.7, points, timeMillis, now)),
        )
        val friends = List(60) { ObjectId() }
        val strangers = List(60) { ObjectId() }
        val slowBest = ObjectId()
        every { attemptRepository.findByUserIdAndDay(player, today) } returns attemptWith(1)
        every { attemptRepository.findByDay(today) } returns
            strangers.mapIndexed { i, id -> attemptOf(id, points = 1000 + i) } +
            attemptOf(slowBest, points = 1059, timeMillis = 9000) +
            friends.map { attemptOf(it, points = 0) }

        every { friendsLookupService.getFriends(player) } returns friends.take(2)
        val pins = service.othersGuesses(player, today, 1).map { it.userId }
        val bestFirst = listOf(strangers.last(), slowBest) + strangers.dropLast(1).reversed()
        assertEquals((friends.take(2) + bestFirst.take(48)).map { it.toHexString() }, pins)

        every { friendsLookupService.getFriends(player) } returns friends
        assertEquals(friends.map { it.toHexString() }, service.othersGuesses(player, today, 1).map { it.userId })
    }

    @Test
    fun `without a started daily there are no pins`() {
        assertEquals(HttpStatus.FORBIDDEN, assertFailsWith<ResponseStatusException> { service.othersGuesses(player, today, 1) }.statusCode)
        verify(exactly = 0) { attemptRepository.findByDay(any()) }
    }
}
