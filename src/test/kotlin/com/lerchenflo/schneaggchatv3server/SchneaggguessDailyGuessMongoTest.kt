package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessDailyService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyAttempt
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyGuess
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessDailyAttemptRepository
import com.mongodb.client.MongoClients
import io.mockk.every
import io.mockk.mockk
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.findById
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Daily guesses against a real MongoDB (S18): two requests can't both save a round. Only with the
 * throwaway database of scripts/docker-test/run.sh, skipped in a plain Gradle run.
 */
class SchneaggguessDailyGuessMongoTest {

    private val now = Instant.parse("2026-12-22T10:00:00Z")
    private val today = SchneaggguessDailyService.dayOf(now)
    private val player = ObjectId()
    private val attemptRepository = mockk<SchneaggguessDailyAttemptRepository>()
    private lateinit var mongoTemplate: MongoTemplate
    private lateinit var service: SchneaggguessDailyService

    @BeforeEach
    fun connect() {
        val uri = System.getenv("SPRING_DATA_MONGODB_URI")
        assumeTrue(uri != null && "127.0.0.1" in uri, "needs the throwaway MongoDB of run.sh")
        mongoTemplate = MongoTemplate(MongoClients.create(uri!!), "schneaggguess_daily_guess_test")
        service = SchneaggguessDailyService(mockk(), mockk(), attemptRepository, mockk(), mockk(), mockk(), mongoTemplate, mockk(), mockk()).apply {
            clock = object : Clock {
                override fun now() = this@SchneaggguessDailyGuessMongoTest.now
            }
        }
    }

    @AfterEach
    fun dropDatabase() {
        if (::mongoTemplate.isInitialized) mongoTemplate.db.drop()
    }

    private fun guessOf(round: Int, points: Int) = SchneaggguessDailyGuess(round, 47.4, 9.7, points, 9000, now)

    private fun stored(attempt: SchneaggguessDailyAttempt) = mongoTemplate.findById<SchneaggguessDailyAttempt>(attempt.id)!!

    private fun guess(round: Int, points: Int) =
        service.guess(player, day = today, round = round, lat = 47.4, long = 9.7, points = points, timeMillis = 9000)

    @Test
    fun `guesses are saved round after round`() {
        val attempt = mongoTemplate.insert(SchneaggguessDailyAttempt(userId = player, day = today, startedAt = now))
        every { attemptRepository.findByUserIdAndDay(player, today) } answers { stored(attempt) }

        guess(1, 3000)
        guess(2, 4000)

        assertEquals(listOf(guessOf(1, 3000), guessOf(2, 4000)), stored(attempt).guesses)
    }

    @Test
    fun `a guess saved meanwhile by another request wins`() {
        val attempt = mongoTemplate.insert(
            SchneaggguessDailyAttempt(userId = player, day = today, startedAt = now, guesses = listOf(guessOf(1, 3000))),
        )
        // The first read still sees the attempt without the other request's guess
        every { attemptRepository.findByUserIdAndDay(player, today) } returns attempt.copy(guesses = emptyList()) andThenAnswer { stored(attempt) }

        assertEquals(HttpStatus.CONFLICT, assertFailsWith<ResponseStatusException> { guess(1, 2500) }.statusCode)
        assertEquals(listOf(guessOf(1, 3000)), stored(attempt).guesses)

        every { attemptRepository.findByUserIdAndDay(player, today) } returns attempt.copy(guesses = emptyList()) andThenAnswer { stored(attempt) }
        assertEquals(3000, guess(1, 3000).points)
    }
}
