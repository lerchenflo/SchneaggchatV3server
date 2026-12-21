package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.MapillaryImage
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.PhotoUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoUpdates
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPoolService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessRegionService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.planPool
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoUtils
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** The photo pool of a region (docs/schneaggguess-plan.md, S1, S2, S7, S23) with a fake Mapillary and database. */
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

    /** Mäder's centre; each step of [offsetMeters] east is a new ~200 m cell. */
    private fun inMader(offsetMeters: Int) = LatLong(lat = 47.3477, long = 9.6019 + offsetMeters / 75_400.0)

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
    fun `the test spots lie in Maeder`() {
        assertTrue((0..2_000 step 200).all { GeoUtils.contains(mader.outline!!, inMader(it)) })
    }

    @Test
    fun `panoramas come first and push stored normal photos out`() {
        val storedFlat = stored("1", inMader(0), panorama = false)
        val storedPanorama = stored("2", inMader(200), panorama = true)
        val foundPanoramas = listOf(image("3", inMader(400), true), image("4", inMader(600), true))
        val foundFlat = image("5", inMader(800), false)

        val change = planPool(listOf(storedFlat, storedPanorama), foundPanoramas + foundFlat, target = 3)

        assertEquals(listOf(storedFlat), change.removed)
        assertEquals(listOf("3", "4"), change.added.map { it.imageId })
    }

    @Test
    fun `at most 3 photos per cell, stored ones before found ones`() {
        val sameSpot = inMader(1_000)
        val storedPanorama = stored("1", sameSpot, panorama = true)
        val found = (2..5).map { image("$it", sameSpot, panorama = true) } + image("6", inMader(1_400), false)

        val change = planPool(listOf(storedPanorama), found, target = 10)

        assertEquals(emptyList(), change.removed)
        assertEquals(listOf("2", "3", "6"), change.added.map { it.imageId })
    }

    @Test
    fun `normal photos fill up when there are too few panoramas`() {
        val found = listOf(image("1", inMader(0), true)) + (1..4).map { image("f$it", inMader(it * 200), false) }

        assertEquals(listOf("1", "f1", "f2"), planPool(emptyList(), found, target = 3).added.map { it.imageId })
    }

    @Test
    fun `an empty pool is filled from searches inside the region only`() {
        every { repository.findByRegionId(mader.id) } returns emptyList()
        every { mapillary.searchImages(any(), any()) } returns listOf(
            image("in", inMader(0), true),
            image("vienna", LatLong(lat = 48.2085, long = 16.3727), true),
        )

        pool.refreshRegion(mader, onlyEmpty = true)

        assertEquals(listOf("in"), saved.map { it.imageId })
        assertEquals(mader.id, saved.single().regionId)
        assertEquals(90.0, saved.single().compassAngle)
        assertEquals(urlOf("in"), PhotoUrl(saved.single().url!!, saved.single().urlExpiresAt!!))
        // Nothing new after the first search: it gives up after 15 fruitless ones in a row
        verify(exactly = 16) { mapillary.searchImages(any(), any()) }
    }

    @Test
    fun `searching stops once the region holds enough panoramas`() {
        val dornbirn = regionService.find("AT-8-803")!!
        // 300 m apart, so no two share a ~200 m cell: 100 cells, 3 panoramas each fill the 300
        val spots = (0 until 100).map { LatLong(lat = 47.400 + it / 10 * 0.0027, long = 9.725 + it % 10 * 0.004) }
        assertTrue(spots.all { GeoUtils.contains(dornbirn.outline!!, it) })
        every { repository.findByRegionId(dornbirn.id) } returns emptyList()
        var call = 0
        every { mapillary.searchImages(any(), any()) } answers {
            call++
            spots.mapIndexed { index, spot -> image("$call-$index", spot, true) }
        }

        pool.refreshRegion(dornbirn, onlyEmpty = false)

        verify(exactly = 3) { mapillary.searchImages(any(), any()) }
        assertEquals(300, saved.size)
    }

    @Test
    fun `new photos in full cells count as nothing new`() {
        every { repository.findByRegionId(mader.id) } returns emptyList()
        var call = 0
        every { mapillary.searchImages(any(), any()) } answers {
            call++
            (0 until 50).map { image("$call-$it", inMader(it % 7 * 300), panorama = false) }
        }

        pool.refreshRegion(mader, onlyEmpty = false)

        // 7 spots x 3 after the first search, then 15 searches with only full cells
        verify(exactly = 16) { mapillary.searchImages(any(), any()) }
        assertEquals(21, saved.size)
    }

    @Test
    fun `a full pool stops searching once new panoramas stop coming`() {
        val dornbirn = regionService.find("AT-8-803")!!
        val spots = (0 until 100).map { LatLong(lat = 47.400 + it / 10 * 0.0027, long = 9.725 + it % 10 * 0.004) }
        every { repository.findByRegionId(dornbirn.id) } returns emptyList()
        var call = 0
        every { mapillary.searchImages(any(), any()) } answers {
            call++
            // Panoramas only in the first search, in 10 spots; normal photos everywhere fill the pool
            val panoramas = if (call == 1) spots.take(10).mapIndexed { i, spot -> image("p$i", spot, true) } else emptyList()
            panoramas + spots.mapIndexed { i, spot -> image("$call-$i", spot, false) }
        }

        pool.refreshRegion(dornbirn, onlyEmpty = false)

        // Full after 3 searches (100 cells x 3), then 10 more without a new panorama
        verify(exactly = 11) { mapillary.searchImages(any(), any()) }
        assertEquals(10, saved.count { it.panorama })
        assertEquals(300, saved.size)
    }

    @Test
    fun `empty spots don't end the hunt for panoramas`() {
        val dornbirn = regionService.find("AT-8-803")!!
        val spots = (0 until 100).map { LatLong(lat = 47.400 + it / 10 * 0.0027, long = 9.725 + it % 10 * 0.004) }
        every { repository.findByRegionId(dornbirn.id) } returns emptyList()
        var call = 0
        every { mapillary.searchImages(any(), any()) } answers {
            call++
            when (call) {
                in 1..3 -> spots.mapIndexed { i, spot -> image("$call-$i", spot, false) }
                16 -> spots.take(10).mapIndexed { i, spot -> image("p$i", spot, true) }
                else -> emptyList()
            }
        }

        pool.refreshRegion(dornbirn, onlyEmpty = false)

        // Full after 3 searches; 12 empty spots, the panoramas, then 15 searches without anything usable
        verify(exactly = 31) { mapillary.searchImages(any(), any()) }
        assertEquals(10, saved.count { it.panorama })
        assertEquals(300, saved.size)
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
