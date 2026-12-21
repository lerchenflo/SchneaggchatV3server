package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoUrls
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessRegionService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.RegionLevel
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoUtils
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlin.time.toJavaDuration

/** GET /games/schneaggguess/regions and POST /games/schneaggguess/start (docs/schneaggguess-plan.md, S3, S7, S14, S23). */
class SchneaggguessServiceTest {

    private val now = Instant.fromEpochSeconds(1_800_000_000)
    private val photoRepository = mockk<SchneaggguessPhotoRepository>()
    private val mapillary = mockk<MapillaryClient>()
    private val cache = mockk<ValueOperations<String, String>>(relaxed = true)
    private val redis = mockk<StringRedisTemplate> { every { opsForValue() } returns cache }
    private val photoUrls = SchneaggguessPhotoUrls(mapillary, redis).apply {
        clock = object : Clock {
            override fun now() = this@SchneaggguessServiceTest.now
        }
    }
    private val service = SchneaggguessService(SchneaggguessRegionService(), photoRepository, photoUrls).apply { random = Random(3) }
    private val player = ObjectId()

    private fun poolSizes(vararg sizes: Pair<String, Long>) {
        val byRegion = sizes.toMap()
        every { photoRepository.countByRegionId(any()) } answers { byRegion[firstArg()] ?: 0 }
    }

    @Test
    fun `only regions with at least 100 photos are listed`() {
        poolSizes("world" to 150, "europe" to 99, "AT-8" to 100)

        val regions = assertNotNull(service.regions(knownVersion = null).regions)

        assertEquals(listOf("world", "AT-8"), regions.map { it.id })
        val world = regions.first()
        assertNull(world.outline)
        assertNull(world.parentId)
        assertEquals(RegionLevel.WORLD, world.level)
        val vorarlberg = regions.last()
        assertEquals("AT", vorarlberg.parentId)
        assertEquals("Vorarlberg", vorarlberg.names.de)
        assertEquals(99_491, vorarlberg.diagonalMeters)
    }

    @Test
    fun `an app with the current version gets no regions`() {
        poolSizes("AT-8" to 500)
        val current = service.regions(knownVersion = null).version

        val answer = service.regions(knownVersion = current)

        assertEquals(current, answer.version)
        assertNull(answer.regions)
        assertNotNull(service.regions(knownVersion = "0123456789abcdef").regions)
    }

    @Test
    fun `the version changes when a region gets listed`() {
        poolSizes("AT-8" to 500)
        val before = service.regions(knownVersion = null).version

        poolSizes("AT-8" to 500, "AT-8-80301" to 120)

        assertNotEquals(before, service.regions(knownVersion = before).version)
        assertEquals(2, service.regions(knownVersion = before).regions?.size)
    }

    /** [count] photos 300 m apart in a row through Dornbirn, panoramas where [isPanorama] says so. */
    private fun dornbirnPool(count: Int, isPanorama: (Int) -> Boolean = { false }) = (0 until count).map {
        SchneaggguessPhoto(
            regionId = "AT-8-803", imageId = "${1000 + it}", lat = 47.400 + it / 10 * 0.0027, long = 9.725 + it % 10 * 0.004,
            photographer = "anna", panorama = isPanorama(it), compassAngle = 12.5, addedAt = now, lastCheckedAt = now,
        )
    }

    private fun urlOf(imageId: String) = MapillaryClient.PhotoUrl("https://cdn.example/$imageId.jpg?oe=x", now + 30.days)

    private fun givenDornbirnPool(pool: List<SchneaggguessPhoto>) {
        poolSizes("AT-8-803" to pool.size.toLong())
        every { photoRepository.findByRegionId("AT-8-803") } returns pool
        every { cache.multiGet(any()) } answers { firstArg<Collection<String>>().map { null } }
        every { mapillary.photoUrls(any()) } answers { firstArg<List<String>>().associateWith(::urlOf) }
    }

    @Test
    fun `a start gets 5 photos far apart with fresh URLs, panoramas first`() {
        givenDornbirnPool(dornbirnPool(100) { it % 10 == 0 })

        val start = service.start(player, "AT-8-803")

        assertEquals("AT-8-803", start.regionId)
        assertEquals(5, start.photos.size)
        assertEquals(5, start.photos.count { it.panorama })
        val photo = start.photos.first()
        assertEquals("https://cdn.example/${photo.imageId}.jpg?oe=x", photo.url)
        assertEquals((now + 30.days).toEpochMilliseconds(), photo.urlExpiresAt)
        assertEquals("https://www.mapillary.com/app/?pKey=${photo.imageId}", photo.mapillaryUrl)
        assertEquals(12.5, photo.compassAngle)
        val positions = start.photos.map { LatLong(it.lat, it.long) }
        assertTrue(positions.all { a -> positions.none { b -> a != b && GeoUtils.haversineMeters(a, b) < 200 } })
    }

    @Test
    fun `normal photos fill up when the pool has too few panoramas`() {
        givenDornbirnPool(dornbirnPool(100) { it < 2 })

        assertEquals(2, service.start(player, "AT-8-803").photos.count { it.panorama })
    }

    @Test
    fun `photos Mapillary no longer publishes are replaced`() {
        givenDornbirnPool(dornbirnPool(100))
        // Only 10 of the 100 photos are still published
        every { mapillary.photoUrls(any()) } answers { firstArg<List<String>>().filter { it.toInt() >= 1090 }.associateWith(::urlOf) }

        val start = service.start(player, "AT-8-803")

        assertEquals(5, start.photos.size)
        assertTrue(start.photos.all { it.imageId.toInt() >= 1090 })
        verify(atLeast = 2) { mapillary.photoUrls(any()) }
    }

    @Test
    fun `cached URLs are used and new ones kept until a day before they expire, 20 days at most`() {
        // The only panorama, so it is always picked
        givenDornbirnPool(dornbirnPool(100) { it == 0 })
        val keys = slot<Collection<String>>()
        every { cache.multiGet(capture(keys)) } answers {
            keys.captured.map { key -> if (key == "schneaggguess:url:1000") "${(now + 5.days).epochSeconds} https://cdn.example/cached.jpg" else null }
        }

        val start = service.start(player, "AT-8-803")

        assertEquals("https://cdn.example/cached.jpg", start.photos.single { it.imageId == "1000" }.url)
        verify { mapillary.photoUrls(match { "1000" !in it }) }
        verify(exactly = 0) { cache.set("schneaggguess:url:1000", any<String>(), any<java.time.Duration>()) }
        verify(atLeast = 4) { cache.set(match { it != "schneaggguess:url:1000" }, any<String>(), 20.days.toJavaDuration()) }
    }

    @Test
    fun `a URL that expires soon is kept only until a day before`() {
        givenDornbirnPool(dornbirnPool(100))
        every { mapillary.photoUrls(any()) } answers {
            firstArg<List<String>>().associateWith { MapillaryClient.PhotoUrl("https://cdn.example/$it.jpg", now + 3.days) }
        }

        service.start(player, "AT-8-803")

        verify(atLeast = 5) { cache.set(any<String>(), any<String>(), 2.days.toJavaDuration()) }
    }

    @Test
    fun `an unknown or unlisted region is 404, a silent Mapillary 503`() {
        givenDornbirnPool(dornbirnPool(100))

        assertEquals(HttpStatus.NOT_FOUND, assertFailsWith<ResponseStatusException> { service.start(player, "AT-9") }.statusCode)
        assertEquals(HttpStatus.NOT_FOUND, assertFailsWith<ResponseStatusException> { service.start(player, "AT-8-80412") }.statusCode)

        every { mapillary.photoUrls(any()) } returns null
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertFailsWith<ResponseStatusException> { service.start(player, "AT-8-803") }.statusCode)
    }

    @Test
    fun `a broken cache doesn't stop a game`() {
        givenDornbirnPool(dornbirnPool(100))
        every { cache.multiGet(any()) } throws IllegalStateException("redis down")
        every { cache.set(any(), any(), any<java.time.Duration>()) } throws IllegalStateException("redis down")

        assertEquals(5, service.start(player, "AT-8-803").photos.size)
    }
}
