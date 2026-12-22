package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.GamesService
import com.lerchenflo.schneaggchatv3server.games.model.Game
import com.lerchenflo.schneaggchatv3server.games.model.GameScore
import com.mongodb.client.MongoClients
import io.mockk.mockk
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.data.mongodb.core.MongoTemplate
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

/**
 * The region overview against a real MongoDB: one aggregation finds every player's best per region.
 * Only with the throwaway database of scripts/docker-test/run.sh, skipped in a plain Gradle run.
 */
class GamesSchneaggguessOverviewMongoTest {

    private val me = ObjectId()
    private val anna = ObjectId()
    private lateinit var mongoTemplate: MongoTemplate
    private lateinit var service: GamesService

    @BeforeEach
    fun connect() {
        val uri = System.getenv("SPRING_DATA_MONGODB_URI")
        assumeTrue(uri != null && "127.0.0.1" in uri, "needs the throwaway MongoDB of run.sh")
        mongoTemplate = MongoTemplate(MongoClients.create(uri!!), "games_schneaggguess_overview_test")
        service = GamesService(mockk(), mongoTemplate, mockk(), mockk(), mockk(), mockk(), mockk())
    }

    @AfterEach
    fun dropDatabase() {
        if (::mongoTemplate.isInitialized) mongoTemplate.db.drop()
    }

    private fun score(userId: ObjectId, regionId: String?, score: Long, timeMillis: Long = 60_000, game: Game = Game.SCHNEAGGGUESS) {
        mongoTemplate.insert(
            GameScore(userId = userId, game = game, score = score, timeMillis = timeMillis, regionId = regionId, createdAt = Instant.fromEpochSeconds(score)),
        )
    }

    @Test
    fun `per region my best and place and the leader, untouched regions empty`() {
        score(me, "AT-8", 12_000)
        score(me, "AT-8", 19_000)
        score(anna, "AT-8", 21_000)
        score(anna, "AT-8-803", 15_000, timeMillis = 90_000)
        score(me, "AT-8-803", 15_000, timeMillis = 70_000)
        score(me, "europe", 24_000)
        score(anna, "LI", 8_000)
        score(anna, null, 9_000, game = Game.TETRIS)

        val overview = service.getSchneaggguessOverview(me, listOf("AT-8", "AT-8-803", "AT", "LI")).associateBy { it.regionId }

        assertEquals(listOf("AT-8", "AT-8-803", "AT", "LI"), overview.keys.toList())
        assertEquals(19_000L, overview.getValue("AT-8").myBestScore)
        assertEquals(anna.toHexString(), overview.getValue("AT-8").topUserId)
        assertEquals(21_000L, overview.getValue("AT-8").topScore)
        assertEquals(me.toHexString(), overview.getValue("AT-8-803").topUserId)
        assertEquals(70_000L, overview.getValue("AT-8-803").myBestTimeMillis)
        assertNull(overview.getValue("AT").topUserId)
        assertNull(overview.getValue("AT").myBestScore)
        // Two scores of one player count once, and a faster round wins a tie.
        assertEquals(2 to 2, overview.getValue("AT-8").let { it.myRank to it.playerCount })
        assertEquals(1 to 2, overview.getValue("AT-8-803").let { it.myRank to it.playerCount })
        assertEquals(null to 0, overview.getValue("AT").let { it.myRank to it.playerCount })
        assertEquals(null to 1, overview.getValue("LI").let { it.myRank to it.playerCount })
    }
}
