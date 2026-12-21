package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitService
import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitTier
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessDailyService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoPicker
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoUpdates
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDaily
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyAttempt
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyGuess
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessDailyAttemptRepository
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessDailyRepository
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.bson.types.ObjectId
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** The daily set and the player's attempt (docs/schneaggguess-plan.md, S13, S15, S16, S18). */
class SchneaggguessDailyTest {

    private val now = Instant.parse("2026-12-22T10:00:00Z")
    private val today = Instant.parse("2026-12-21T23:00:00Z").toEpochMilliseconds()
    private val player = ObjectId()

    private val photoRepository = mockk<SchneaggguessPhotoRepository>()
    private val dailyRepository = mockk<SchneaggguessDailyRepository>()
    private val attemptRepository = mockk<SchneaggguessDailyAttemptRepository>()
    private val photoUpdates = mockk<SchneaggguessPhotoUpdates>(relaxed = true)
    private val rateLimitService = mockk<RateLimitService>(relaxed = true)
    private val photoPicker = SchneaggguessPhotoPicker(mockk<MapillaryClient>(), photoUpdates).apply { random = Random(5) }
    private val service = SchneaggguessDailyService(
        photoRepository, dailyRepository, attemptRepository, photoPicker, photoUpdates, rateLimitService,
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
    }

    @Test
    fun `the first start of the day picks 5 panoramas no daily used yet and keeps their URLs`() {
        val pool = vorarlbergPool(100) { it % 10 == 0 }
        every { photoRepository.findByRegionId("AT-8") } returns pool
        every { dailyRepository.findAll() } returns listOf(dailyOf(today - 1.days.inWholeMilliseconds, listOf(pool[0], pool[10])))

        val game = service.start(player)

        val daily = insertedDaily.captured
        assertSame(daily, game.daily)
        assertEquals(today, daily.day)
        assertEquals(5, daily.photos.size)
        assertTrue(daily.photos.all { it.panorama })
        assertTrue(daily.photos.none { it.imageId in setOf("1000", "1010") })
        assertTrue(daily.photos.all { it.url == "https://cdn.example/${it.imageId}.jpg" && it.urlExpiresAt == now + 20.days })
        assertEquals(SchneaggguessDailyAttempt(insertedAttempt.captured.id, player, today, now), game.attempt)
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

        assertSame(daily, game.daily)
        assertSame(attempt, game.attempt)
        verify(exactly = 0) { dailyRepository.insert(any<SchneaggguessDaily>()) }
        verify(exactly = 0) { photoUpdates.markSeen(any(), any(), any()) }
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

        assertSame(faster, service.start(player).daily)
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
}
