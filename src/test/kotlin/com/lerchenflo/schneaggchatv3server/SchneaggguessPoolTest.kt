package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.MapillaryImage
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.PhotoUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoGround
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoUpdates
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPoolService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessRegionService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.planPool
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** The photo pool of a region (docs/schneaggguess-plan.md, S1, S2, S7, S23, S26, S27) with a fake Mapillary and database. */
class SchneaggguessPoolTest {

    private val regionService = SchneaggguessRegionService()
    private val mader = regionService.find("AT-8-80412")!!
    private val mapillary = mockk<MapillaryClient>()
    private val repository = mockk<SchneaggguessPhotoRepository>()
    private val photoUpdates = mockk<SchneaggguessPhotoUpdates>(relaxed = true)
    private val now = Instant.fromEpochSeconds(1_800_000_000)
    private val pool = SchneaggguessPoolService(regionService, mapillary, repository, photoUpdates).apply {
        random = Random(1)
        clock = object : Clock {
            override fun now() = this@SchneaggguessPoolTest.now
        }
    }

    private val longAgo = Instant.fromEpochSeconds(1_700_000_000)
    private val saved = mutableListOf<SchneaggguessPhoto>()
    private val deleted = mutableListOf<SchneaggguessPhoto>()

    private val vienna = LatLong(lat = 48.2085, long = 16.3727)

    /** In the village up to 1,800 m; each step of 200 m of [offsetMeters] east is a new ~200 m cell. */
    private fun inMader(offsetMeters: Int) = LatLong(lat = 47.3510, long = 9.6095 + offsetMeters / 75_400.0)

    private val fieldInMader = LatLong(lat = 47.3477, long = 9.6019)

    private val bludenzDistrict = regionService.find("AT-8-801")!!

    /** 100 spots in Bludenz and its neighbours, about 300 m apart, so no two share a ~200 m cell. */
    private val bludenzSpots = (0 until 23)
        .flatMap { row -> (0 until 36).map { column -> LatLong(lat = 47.13 + row * 0.0027, long = 9.74 + column * 0.004) } }
        .filter(groundOf("AT-8-801")::accepts)
        .take(100)

    private fun groundOf(regionId: String): SchneaggguessPhotoGround {
        val region = regionService.find(regionId)!!
        return SchneaggguessPhotoGround(region, regionService.settlementsOf(region))
    }

    private fun spotCount(regionId: String) = groundOf(regionId).searchSpots().values.sumOf { it.size }

    private fun image(id: String, position: LatLong, panorama: Boolean) =
        MapillaryImage(imageId = id, position = position, photographer = "anna", panorama = panorama, compassAngle = 90.0)

    private fun stored(id: String, position: LatLong, panorama: Boolean) = SchneaggguessPhoto(
        regionId = mader.id, imageId = id, lat = position.lat, long = position.long, photographer = "bob",
        panorama = panorama, compassAngle = null, addedAt = longAgo, lastCheckedAt = longAgo,
    )

    private fun urlOf(imageId: String) = PhotoUrl("https://cdn.example/$imageId.jpg", now + 30.days)

    @BeforeEach
    fun fakes() {
        every { mapillary.isConfigured } returns true
        every { mapillary.photoUrls(any()) } answers { firstArg<List<String>>().associateWith(::urlOf) }
        val savedPhotos = slot<Iterable<SchneaggguessPhoto>>()
        every { repository.saveAll(capture(savedPhotos)) } answers { savedPhotos.captured.toList().also { saved += it } }
        val deletedPhotos = slot<Iterable<SchneaggguessPhoto>>()
        every { repository.deleteAll(capture(deletedPhotos)) } answers { deleted += deletedPhotos.captured }
    }

    @Test
    fun `the test spots lie where the tests need them`() {
        assertTrue((0..1_800 step 100).all { groundOf(mader.id).accepts(inMader(it)) })
        assertFalse(groundOf(mader.id).accepts(fieldInMader))
        assertEquals(100, bludenzSpots.size)
    }

    @Test
    fun `photos come from towns and villages only`() {
        val dornbirn = groundOf("AT-8-80301")
        assertTrue(dornbirn.accepts(LatLong(lat = 47.4130, long = 9.7417)), "Dornbirn's market square")
        assertFalse(dornbirn.accepts(LatLong(lat = 47.3869, long = 9.7597)), "Karren, a mountain in Dornbirn")
        assertFalse(dornbirn.accepts(LatLong(lat = 47.2080, long = 10.1417)), "Lech is not in Dornbirn")
        assertTrue(groundOf("AT-8").accepts(LatLong(lat = 47.2080, long = 10.1417)), "Lech is in Vorarlberg")
        // Austria searches around its towns and villages, it has no outlines of them
        assertNull(regionService.settlementsOf(regionService.find("AT")!!))
        assertTrue(groundOf("world").accepts(vienna))
    }

    @Test
    fun `every region has many areas to search, with boxes Mapillary accepts`() {
        regionService.regions.forEach { region ->
            val ground = groundOf(region.id)
            val spots = ground.searchSpots()

            assertTrue(spots.size in 40..450, "${region.id}: ${spots.size} areas")
            assertTrue(
                spots.values.flatten().map(ground::searchBoxAround).all { (it.north - it.south) * (it.east - it.west) < 0.01 },
                region.id,
            )
        }
    }
    @Test
    fun `panoramas come first and push stored normal photos out`() {
        val storedFlat = stored("1", inMader(0), panorama = false)
        val storedPanorama = stored("2", inMader(200), panorama = true)
        val foundPanoramas = listOf(image("3", inMader(400), true), image("4", inMader(600), true))
        val foundFlat = image("5", inMader(800), false)

        val change = planPool(listOf(storedFlat, storedPanorama), foundPanoramas + foundFlat, target = 3, areaMeters = 200.0)

        assertEquals(listOf(storedFlat), change.removed)
        assertEquals(listOf("3", "4"), change.added.map { it.imageId })
    }

    @Test
    fun `at most 3 photos per cell, stored ones before found ones`() {
        val sameSpot = inMader(1_000)
        val storedPanorama = stored("1", sameSpot, panorama = true)
        val found = (2..5).map { image("$it", sameSpot, panorama = true) } + image("6", inMader(1_400), false)

        val change = planPool(listOf(storedPanorama), found, target = 10, areaMeters = 200.0)

        assertEquals(emptyList(), change.removed)
        assertEquals(listOf("2", "3", "6"), change.added.map { it.imageId })
    }

    @Test
    fun `normal photos fill up when there are too few panoramas`() {
        val found = listOf(image("1", inMader(0), true)) + (1..4).map { image("f$it", inMader(it * 200), false) }

        assertEquals(listOf("1", "f1", "f2"), planPool(emptyList(), found, target = 3, areaMeters = 200.0).added.map { it.imageId })
    }

    @Test
    fun `every area gets a photo before one gets a second, also when the pool was full of one area`() {
        val crowded = (0..3).map { stored("$it", inMader(it * 200), panorama = true) }

        val change = planPool(crowded, listOf(image("vienna", vienna, true)), target = 3, areaMeters = 100_000.0)

        assertEquals(listOf("vienna"), change.added.map { it.imageId })
        assertEquals(crowded.drop(2), change.removed)
    }

    @Test
    fun `normal photos go to the areas without panoramas first`() {
        val panorama = image("1", inMader(0), true)
        val normal = listOf(image("f1", inMader(200), false), image("f2", vienna, false))

        val change = planPool(emptyList(), listOf(panorama) + normal, target = 2, areaMeters = 100_000.0)

        assertEquals(listOf("1", "f2"), change.added.map { it.imageId })
    }

    @Test
    fun `an empty pool is filled from the settlements of the region only`() {
        every { repository.findByRegionId(mader.id) } returns emptyList()
        every { mapillary.searchImages(any(), any()) } returns listOf(
            image("in", inMader(0), true),
            image("field", fieldInMader, true),
            image("vienna", vienna, true),
        )

        pool.refreshRegion(mader, onlyEmpty = true)

        assertEquals(listOf("in"), saved.map { it.imageId })
        assertEquals(mader.id, saved.single().regionId)
        assertEquals(90.0, saved.single().compassAngle)
        assertEquals(urlOf("in"), PhotoUrl(saved.single().url!!, saved.single().urlExpiresAt!!))
        // Far from full: every spot is searched, each one once
        verify(exactly = spotCount(mader.id)) { mapillary.searchImages(any(), any()) }
    }

    @Test
    fun `every area is searched once, then searching stops when the region holds enough panoramas`() {
        every { repository.findByRegionId(bludenzDistrict.id) } returns emptyList()
        var call = 0
        every { mapillary.searchImages(any(), any()) } answers {
            call++
            bludenzSpots.mapIndexed { index, spot -> image("$call-$index", spot, true) }
        }

        pool.refreshRegion(bludenzDistrict, onlyEmpty = false)

        // 100 cells x 3 panoramas are enough after 3 searches, but the other areas get their turn too
        val areas = groundOf(bludenzDistrict.id).searchSpots().size
        assertTrue(areas < spotCount(bludenzDistrict.id))
        verify(exactly = areas) { mapillary.searchImages(any(), any()) }
        assertEquals(300, saved.size)
    }

    @Test
    fun `a full cell takes no more photos`() {
        every { repository.findByRegionId(mader.id) } returns emptyList()
        var call = 0
        every { mapillary.searchImages(any(), any()) } answers {
            call++
            (0 until 50).map { image("$call-$it", inMader(it % 7 * 300), panorama = false) }
        }

        pool.refreshRegion(mader, onlyEmpty = false)

        assertEquals(21, saved.size)
    }

    @Test
    fun `a full pool stops searching once new panoramas stop coming`() {
        every { repository.findByRegionId(bludenzDistrict.id) } returns emptyList()
        var call = 0
        every { mapillary.searchImages(any(), any()) } answers {
            call++
            // Panoramas only in the first search, in 10 spots; normal photos everywhere fill the pool
            val panoramas = if (call == 1) bludenzSpots.take(10).mapIndexed { i, spot -> image("p$i", spot, true) } else emptyList()
            panoramas + bludenzSpots.mapIndexed { i, spot -> image("$call-$i", spot, false) }
        }

        pool.refreshRegion(bludenzDistrict, onlyEmpty = false)

        verify(exactly = groundOf(bludenzDistrict.id).searchSpots().size) { mapillary.searchImages(any(), any()) }
        assertEquals(10, saved.count { it.panorama })
        assertEquals(300, saved.size)
    }

    @Test
    fun `empty spots don't end the hunt for panoramas`() {
        every { repository.findByRegionId(bludenzDistrict.id) } returns emptyList()
        val spots = spotCount(bludenzDistrict.id)
        var call = 0
        every { mapillary.searchImages(any(), any()) } answers {
            call++
            when (call) {
                in 1..3 -> bludenzSpots.mapIndexed { i, spot -> image("$call-$i", spot, false) }
                spots -> bludenzSpots.take(10).mapIndexed { i, spot -> image("p$i", spot, true) }
                else -> emptyList()
            }
        }

        pool.refreshRegion(bludenzDistrict, onlyEmpty = false)

        // Full after 3 searches, the panoramas come with the very last one
        verify(exactly = spots) { mapillary.searchImages(any(), any()) }
        assertEquals(10, saved.count { it.panorama })
        assertEquals(300, saved.size)
    }

    @Test
    fun `a failed search is skipped, three in a row end the run`() {
        every { repository.findByRegionId(mader.id) } returns emptyList()
        var call = 0
        every { mapillary.searchImages(any(), any()) } answers {
            call++
            if (call == 3) listOf(image("in", inMader(0), true)) else null
        }

        pool.refreshRegion(mader, onlyEmpty = true)

        // Two failures, the photo, then three failures
        verify(exactly = 6) { mapillary.searchImages(any(), any()) }
        assertEquals(listOf("in"), saved.map { it.imageId })
    }

    @Test
    fun `the weekly run drops photos outside of the settlements`() {
        val inVillage = stored("1", inMader(0), true)
        val inField = stored("2", fieldInMader, true)
        every { repository.findByRegionId(mader.id) } returns listOf(inVillage, inField)
        every { mapillary.searchImages(any(), any()) } returns emptyList()

        pool.refreshRegion(mader, onlyEmpty = false)

        assertEquals(listOf(inField), deleted)
    }

    @Test
    fun `at startup only empty pools are filled`() {
        every { repository.findByRegionId(mader.id) } returns listOf(stored("1", inMader(0), true))

        pool.refreshRegion(mader, onlyEmpty = true)

        verify(exactly = 0) { mapillary.searchImages(any(), any()) }
        verify(exactly = 0) { mapillary.photoUrls(any()) }
    }

    @Test
    fun `the weekly run drops photos Mapillary no longer publishes and renews the URLs of the others`() {
        val kept = stored("1", inMader(0), true)
        val gone = stored("2", inMader(200), true)
        every { repository.findByRegionId(mader.id) } returns listOf(kept, gone)
        every { mapillary.photoUrls(listOf("1", "2")) } returns mapOf("1" to urlOf("1"))
        every { mapillary.searchImages(any(), any()) } returns emptyList()

        pool.refreshRegion(mader, onlyEmpty = false)

        assertEquals(listOf(gone), deleted)
        verify { photoUpdates.storeUrls(mapOf(kept.id to urlOf("1")), now) }
        // Only field updates on stored photos: a whole save would wipe players marked meanwhile
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `the weekly run forgets who got a photo more than 30 days ago`() {
        every { repository.findByRegionId(mader.id) } returns listOf(stored("1", inMader(0), true))
        every { mapillary.searchImages(any(), any()) } returns emptyList()

        pool.refreshRegion(mader, onlyEmpty = false)

        verify { photoUpdates.forgetSeenBefore(mader.id, now - 30.days) }
    }

    @Test
    fun `a new photo Mapillary gives no URL for yet is still added`() {
        every { repository.findByRegionId(mader.id) } returns emptyList()
        every { mapillary.searchImages(any(), any()) } returns listOf(image("in", inMader(0), true))
        every { mapillary.photoUrls(any()) } returns null

        pool.refreshRegion(mader, onlyEmpty = true)

        assertNull(saved.single().url)
    }

    @Test
    fun `when Mapillary can't tell which photos still exist, the pool stays as it is`() {
        every { repository.findByRegionId(mader.id) } returns listOf(stored("1", inMader(0), true))
        every { mapillary.photoUrls(any()) } returns null

        pool.refreshRegion(mader, onlyEmpty = false)

        verify(exactly = 0) { mapillary.searchImages(any(), any()) }
        verify(exactly = 0) { photoUpdates.storeUrls(any(), any()) }
        assertTrue(saved.isEmpty() && deleted.isEmpty())
    }

    @Test
    fun `without a token no pool is touched`() {
        every { mapillary.isConfigured } returns false

        pool.refreshPools(onlyEmpty = false)

        verify(exactly = 0) { repository.findByRegionId(any()) }
    }
}
