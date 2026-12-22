package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitService
import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitTier
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoPicker
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoUpdates
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessRegionService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.RegionLevel
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessSeen
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoUtils
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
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
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * GET /games/schneaggguess/regions and POST /games/schneaggguess/start with the real photo choice of
 * [SchneaggguessPhotoPicker] (docs/schneaggguess-plan.md, S3, S7, S13, S14, S15, S23, S28).
 */
class SchneaggguessServiceTest {

    private val now = Instant.fromEpochSeconds(1_800_000_000)
    private val photoRepository = mockk<SchneaggguessPhotoRepository>()
    private val mapillary = mockk<MapillaryClient>()
    private val photoUpdates = mockk<SchneaggguessPhotoUpdates>(relaxed = true)
    private val rateLimitService = mockk<RateLimitService>(relaxed = true)
    private val regionService = SchneaggguessRegionService()
    private val photoPicker = SchneaggguessPhotoPicker(mapillary, photoUpdates, regionService).apply { random = Random(3) }
    private val service = SchneaggguessService(regionService, photoRepository, photoPicker, photoUpdates, rateLimitService).apply {
        random = Random(3)
        clock = object : Clock {
            override fun now() = this@SchneaggguessServiceTest.now
        }
    }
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

    /** [count] photos 300 m apart in a row through Dornbirn, with URLs valid for 20 more days. */
    private fun dornbirnPool(count: Int, isPanorama: (Int) -> Boolean = { false }) = (0 until count).map {
        SchneaggguessPhoto(
            regionId = "AT-8-803", imageId = "${1000 + it}", lat = 47.400 + it / 10 * 0.0027, long = 9.725 + it % 10 * 0.004,
            photographer = "anna", panorama = isPanorama(it), compassAngle = 12.5, addedAt = now, lastCheckedAt = now,
            url = "https://cdn.example/stored-${1000 + it}.jpg", urlExpiresAt = now + 20.days,
        )
    }

    private fun urlOf(imageId: String) = MapillaryClient.PhotoUrl("https://cdn.example/$imageId.jpg?oe=x", now + 30.days)

    private fun givenDornbirnPool(pool: List<SchneaggguessPhoto>) {
        poolSizes("AT-8-803" to pool.size.toLong())
        every { photoRepository.findByRegionId("AT-8-803") } returns pool
        every { mapillary.photoUrls(any()) } answers { firstArg<List<String>>().associateWith(::urlOf) }
    }

    private fun startIds() = service.start(player, "AT-8-803").photos.map { it.imageId }.toSet()

    @Test
    fun `a start gets 5 photos with stored URLs, panoramas first even when they are close together, and marks them seen`() {
        val pool = dornbirnPool(100) { it % 10 == 0 }
        givenDornbirnPool(pool)

        val start = service.start(player, "AT-8-803")

        assertEquals("AT-8-803", start.regionId)
        assertEquals(5, start.photos.size)
        assertEquals(5, start.photos.count { it.panorama })
        val photo = start.photos.first()
        assertEquals("https://cdn.example/stored-${photo.imageId}.jpg", photo.url)
        assertEquals((now + 20.days).toEpochMilliseconds(), photo.urlExpiresAt)
        assertEquals("https://www.mapillary.com/app/?pKey=${photo.imageId}", photo.mapillaryUrl)
        assertEquals(12.5, photo.compassAngle)
        val positions = start.photos.map { LatLong(it.lat, it.long) }
        assertTrue(positions.all { a -> positions.none { b -> a != b && GeoUtils.haversineMeters(a, b) < 200 } })
        verify(exactly = 0) { mapillary.photoUrls(any()) }
        val chosenIds = pool.filter { it.imageId in start.photos.map { p -> p.imageId } }.map { it.id }
        verify { photoUpdates.markSeen(match { it.toSet() == chosenIds.toSet() }, player, now) }
    }

    @Test
    fun `the photos of a game lie as far apart as the region's areas are wide`() {
        // Every 500 m over about 4.5 x 4.5 km, the areas of the Dornbirn district are about 1 km wide
        givenDornbirnPool(dornbirnPool(100).mapIndexed { i, photo -> photo.copy(lat = 47.400 + i / 10 * 0.0045, long = 9.700 + i % 10 * 0.0067) })

        val positions = service.start(player, "AT-8-803").photos.map { LatLong(it.lat, it.long) }

        assertTrue(positions.all { a -> positions.none { b -> a != b && GeoUtils.haversineMeters(a, b) < 1_000 } })
    }

    @Test
    fun `normal photos fill up when the pool has too few panoramas`() {
        givenDornbirnPool(dornbirnPool(100) { it < 2 })

        assertEquals(2, service.start(player, "AT-8-803").photos.count { it.panorama })
    }

    @Test
    fun `photos the player got in the last 30 days are skipped, other players' don't count`() {
        val other = ObjectId()
        val pool = dornbirnPool(100).mapIndexed { i, photo ->
            when {
                i < 95 -> photo.copy(seenBy = listOf(SchneaggguessSeen(player, now - 29.days)))
                i < 98 -> photo.copy(seenBy = listOf(SchneaggguessSeen(player, now - 31.days)))
                else -> photo.copy(seenBy = listOf(SchneaggguessSeen(other, now - 1.hours)))
            }
        }
        givenDornbirnPool(pool)

        assertEquals((1095..1099).map { "$it" }.toSet(), startIds())
    }

    @Test
    fun `when too few are left, the ones seen longest ago come back first`() {
        val pool = dornbirnPool(100).mapIndexed { i, photo ->
            if (i < 3) photo else photo.copy(seenBy = listOf(SchneaggguessSeen(player, now - (i / 4.0).days)))
        }
        givenDornbirnPool(pool)

        assertEquals(setOf("1000", "1001", "1002", "1099", "1098"), startIds())
    }

    @Test
    fun `missing or soon expiring URLs are asked in one call and stored, unpublished photos replaced`() {
        val pool = dornbirnPool(100).mapIndexed { i, photo ->
            when {
                i % 3 == 0 -> photo.copy(url = null, urlExpiresAt = null)
                i % 3 == 1 -> photo.copy(urlExpiresAt = now + 20.hours)
                else -> photo
            }
        }
        givenDornbirnPool(pool)
        // Every second photo is no longer published
        every { mapillary.photoUrls(any()) } answers { firstArg<List<String>>().filter { it.toInt() % 2 == 0 }.associateWith(::urlOf) }

        val start = service.start(player, "AT-8-803")

        assertEquals(5, start.photos.size)
        val renewed = start.photos.filter { it.url.startsWith("https://cdn.example/1") }
        assertTrue(renewed.all { it.imageId.toInt() % 2 == 0 })
        renewed.forEach { photo ->
            val id = pool.single { it.imageId == photo.imageId }.id
            verify { photoUpdates.storeUrls(match { it[id] == urlOf(photo.imageId) }, now) }
        }
        assertTrue(start.photos.all { it.urlExpiresAt > (now + 1.days).toEpochMilliseconds() })
    }

    @Test
    fun `when Mapillary doesn't answer, photos with a stored URL still make a game`() {
        val pool = dornbirnPool(100).mapIndexed { i, photo -> if (i % 2 == 0) photo.copy(url = null, urlExpiresAt = null) else photo }
        givenDornbirnPool(pool)
        every { mapillary.photoUrls(any()) } returns null

        val start = service.start(player, "AT-8-803")

        assertTrue(start.photos.all { it.imageId.toInt() % 2 == 1 })
        verify(exactly = 1) { mapillary.photoUrls(any()) }
    }

    @Test
    fun `an unknown or unlisted region is 404, no URLs and no Mapillary 503, and nobody is marked`() {
        givenDornbirnPool(dornbirnPool(100).map { it.copy(url = null, urlExpiresAt = null) })

        assertEquals(HttpStatus.NOT_FOUND, assertFailsWith<ResponseStatusException> { service.start(player, "AT-9") }.statusCode)
        assertEquals(HttpStatus.NOT_FOUND, assertFailsWith<ResponseStatusException> { service.start(player, "AT-8-80412") }.statusCode)

        every { mapillary.photoUrls(any()) } returns null
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertFailsWith<ResponseStatusException> { service.start(player, "AT-8-803") }.statusCode)
        verify(exactly = 0) { photoUpdates.markSeen(any(), any(), any()) }
    }

    @Test
    fun `starts count against the player's own start limit, over it nothing is loaded`() {
        givenDornbirnPool(dornbirnPool(100))
        service.start(player, "AT-8-803")
        verify { rateLimitService.requireWithinUserLimit(player, RateLimitTier.SCHNEAGGGUESS_START) }

        every { rateLimitService.requireWithinUserLimit(player, RateLimitTier.SCHNEAGGGUESS_START) } throws
            ResponseStatusException(HttpStatusCode.valueOf(429), "Too many requests. Please try again later.")

        assertEquals(429, assertFailsWith<ResponseStatusException> { service.start(player, "AT-8-803") }.statusCode.value())
        verify(exactly = 1) { photoRepository.findByRegionId(any()) }
        verify(exactly = 1) { photoUpdates.markSeen(any(), any(), any()) }
    }
}
