package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.PhotoUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoUpdates
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessSeen
import com.mongodb.client.MongoClients
import org.bson.types.ObjectId
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.findById
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * The field updates against a real MongoDB (S3, S15): only with the throwaway database of
 * scripts/docker-test/run.sh, skipped in a plain Gradle run.
 */
class SchneaggguessPhotoUpdatesTest {

    private val now = Instant.fromEpochSeconds(1_800_000_000)
    private val anna = ObjectId()
    private val bob = ObjectId()
    private lateinit var mongoTemplate: MongoTemplate
    private lateinit var updates: SchneaggguessPhotoUpdates

    @BeforeEach
    fun connect() {
        val uri = System.getenv("SPRING_DATA_MONGODB_URI")
        assumeTrue(uri != null && "127.0.0.1" in uri, "needs the throwaway MongoDB of run.sh")
        mongoTemplate = MongoTemplate(MongoClients.create(uri!!), "schneaggguess_photo_updates_test")
        updates = SchneaggguessPhotoUpdates(mongoTemplate)
    }

    @AfterEach
    fun dropDatabase() {
        if (::mongoTemplate.isInitialized) mongoTemplate.db.drop()
    }

    private fun photo(regionId: String, vararg seenBy: SchneaggguessSeen) = mongoTemplate.insert(
        SchneaggguessPhoto(
            regionId = regionId, imageId = "${ObjectId()}", lat = 47.4, long = 9.7, photographer = "anna",
            panorama = true, compassAngle = null, addedAt = now - 60.days, lastCheckedAt = now - 60.days, seenBy = seenBy.toList(),
        ),
    )

    private fun reload(photo: SchneaggguessPhoto) = mongoTemplate.findById<SchneaggguessPhoto>(photo.id)!!

    @Test
    fun `new URLs keep the players who got the photo`() {
        val photo = photo("AT-8", SchneaggguessSeen(anna, now - 2.days))

        updates.storeUrls(mapOf(photo.id to PhotoUrl("https://cdn.example/1.jpg", now + 30.days)), checkedAt = now)

        val stored = reload(photo)
        assertEquals("https://cdn.example/1.jpg", stored.url)
        assertEquals(now + 30.days, stored.urlExpiresAt)
        assertEquals(now, stored.lastCheckedAt)
        assertEquals(listOf(SchneaggguessSeen(anna, now - 2.days)), stored.seenBy)
    }

    @Test
    fun `a player is kept once per photo, with the latest time`() {
        val photo = photo("AT-8", SchneaggguessSeen(anna, now - 20.days), SchneaggguessSeen(bob, now - 3.days))

        updates.markSeen(listOf(photo.id), anna, now)

        assertEquals(listOf(SchneaggguessSeen(bob, now - 3.days), SchneaggguessSeen(anna, now)), reload(photo).seenBy)
    }

    @Test
    fun `a live match marks its photo for every player at once`() {
        val cleo = ObjectId()
        val photo = photo("AT-8", SchneaggguessSeen(cleo, now - 9.days), SchneaggguessSeen(anna, now - 20.days))

        updates.markSeenByAll(listOf(photo.id), listOf(anna, bob), now)

        assertEquals(listOf(SchneaggguessSeen(cleo, now - 9.days), SchneaggguessSeen(anna, now), SchneaggguessSeen(bob, now)), reload(photo).seenBy)
    }

    @Test
    fun `old entries are forgotten in the given region only`() {
        val old = SchneaggguessSeen(anna, now - 40.days)
        val recent = SchneaggguessSeen(bob, now - 3.days)
        val vorarlberg = photo("AT-8", old, recent)
        val dornbirn = photo("AT-8-803", old)

        updates.forgetSeenBefore("AT-8", now - 30.days)

        assertEquals(listOf(recent), reload(vorarlberg).seenBy)
        assertEquals(listOf(old), reload(dornbirn).seenBy)
    }

    @Test
    fun `a deleted player is forgotten in every region`() {
        val annas = SchneaggguessSeen(anna, now - 2.days)
        val bobs = SchneaggguessSeen(bob, now - 3.days)
        val vorarlberg = photo("AT-8", annas, bobs)
        val europe = photo("europe", annas)

        updates.forgetPlayer(anna)

        assertEquals(listOf(bobs), reload(vorarlberg).seenBy)
        assertEquals(emptyList(), reload(europe).seenBy)
    }
}
