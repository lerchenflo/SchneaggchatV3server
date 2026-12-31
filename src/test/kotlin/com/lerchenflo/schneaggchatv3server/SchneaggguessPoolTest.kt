package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.MapillaryImage
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.PhotoUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.Recognition
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.PoolOutcome
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoGround
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoUpdates
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPoolService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.PhotoContent
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.gridCellOf
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.outcomeOf
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.planPool
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.poolSummary
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoBounds
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The photo pool of a region (docs/schneaggguess-plan.md, S1, S2, S7, S23, S26, S27, S32, S33) with a fake Mapillary and database. */
class SchneaggguessPoolTest {

    private val regionService = schneaggguessTestRegions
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

    /** 300 spots all over the district, about 220 m apart: with 3 photos each enough for a run to stop. */
    private val districtSpots = (0 until 200)
        .flatMap { row -> (0 until 220).map { column -> LatLong(lat = 46.95 + row * 0.002, long = 9.65 + column * 0.003) } }
        .filter(groundOf("AT-8-801")::accepts)
        .take(300)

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

    /** What Mapillary recognises from now on, by the id of the photo. */
    private fun photosShow(content: (String) -> PhotoContent) {
        every { mapillary.recognise(any()) } answers { firstArg<Collection<String>>().associateWith { Recognition(content(it), isSkiSlope = false) } }
    }

    private fun planned(stored: List<SchneaggguessPhoto>, found: List<MapillaryImage>, target: Int, areaMeters: Double, contentOf: (MapillaryImage) -> PhotoContent = { PhotoContent.UNKNOWN }) =
        planPool(stored, found, target, areaMeters, contentOf)

    private fun urlOf(imageId: String) = PhotoUrl("https://cdn.example/$imageId.jpg", now + 30.days)

    @BeforeEach
    fun fakes() {
        every { mapillary.isConfigured } returns true
        every { mapillary.photoUrls(any(), retry = true) } answers { firstArg<List<String>>().associateWith(::urlOf) }
        photosShow { PhotoContent.BUILDINGS }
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
        assertEquals(300, districtSpots.map { gridCellOf(it, SchneaggguessPoolService.CELL_METERS) }.toSet().size)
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
    fun `the World, every continent and Vorarlberg get a big pool`() {
        val large = regionService.regions.filter { SchneaggguessPoolService.targetPoolSize(it) == 1000 }.map { it.id }

        assertEquals(setOf("world", "europe", "asia", "africa", "north-america", "south-america", "oceania", "AT-8"), large.toSet())
        assertEquals(300, SchneaggguessPoolService.targetPoolSize(regionService.find("IT")!!))
    }

    @Test
    fun `panoramas come first and push stored normal photos out`() {
        val storedFlat = stored("1", inMader(0), panorama = false)
        val storedPanorama = stored("2", inMader(200), panorama = true)
        val foundPanoramas = listOf(image("3", inMader(400), true), image("4", inMader(600), true))
        val foundFlat = image("5", inMader(800), false)

        val change = planned(listOf(storedFlat, storedPanorama), foundPanoramas + foundFlat, target = 3, areaMeters = 200.0)

        assertEquals(listOf(storedFlat), change.removed)
        assertEquals(listOf("3", "4"), change.added.map { it.imageId })
    }

    @Test
    fun `at most 3 photos per cell, stored ones before found ones`() {
        val sameSpot = inMader(1_000)
        val storedPanorama = stored("1", sameSpot, panorama = true)
        val found = (2..5).map { image("$it", sameSpot, panorama = true) } + image("6", inMader(1_400), false)

        val change = planned(listOf(storedPanorama), found, target = 10, areaMeters = 200.0)

        assertEquals(emptyList(), change.removed)
        assertEquals(listOf("2", "3", "6"), change.added.map { it.imageId })
    }

    @Test
    fun `normal photos fill up when there are too few panoramas`() {
        val found = listOf(image("1", inMader(0), true)) + (1..4).map { image("f$it", inMader(it * 200), false) }

        assertEquals(listOf("1", "f1", "f2"), planned(emptyList(), found, target = 3, areaMeters = 200.0).added.map { it.imageId })
    }

    @Test
    fun `every area gets a photo before one gets a second, also when the pool was full of one area`() {
        val crowded = (0..3).map { stored("$it", inMader(it * 200), panorama = true) }

        val change = planned(crowded, listOf(image("vienna", vienna, true)), target = 3, areaMeters = 100_000.0)

        assertEquals(listOf("vienna"), change.added.map { it.imageId })
        assertEquals(crowded.drop(2), change.removed)
    }

    @Test
    fun `normal photos go to the areas without panoramas first`() {
        val panorama = image("1", inMader(0), true)
        val normal = listOf(image("f1", inMader(200), false), image("f2", vienna, false))

        val change = planned(emptyList(), listOf(panorama) + normal, target = 2, areaMeters = 100_000.0)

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
    fun `trekviewed photos stay out and leave the pool`() {
        val storedLogo = stored("1", inMader(0), panorama = true).copy(photographer = "trekviewed")
        every { repository.findByRegionId(mader.id) } returns listOf(storedLogo, stored("2", inMader(200), panorama = true))
        every { mapillary.searchImages(any(), any()) } returns
            listOf(image("3", inMader(400), true).copy(photographer = "trekviewed"), image("4", inMader(600), true))

        val refresh = pool.refreshRegion(mader, onlyEmpty = false)!!

        assertEquals(listOf(storedLogo), deleted)
        assertEquals(listOf("4"), saved.map { it.imageId })
        assertEquals(2, refresh.size)
    }

    @Test
    fun `other photos take the place of ski slopes and are checked too`() {
        every { repository.findByRegionId(bludenzDistrict.id) } returns emptyList()
        // 4 panoramas per spot, one more than fits; of the spots 0 to 9 all but the last one are slopes
        every { mapillary.searchImages(any(), any()) } returns
            bludenzSpots.flatMapIndexed { spot, position -> (0..3).map { image("$spot-$it", position, true) } }
        val asked = mutableListOf<String>()
        every { mapillary.recognise(any()) } answers {
            firstArg<Collection<String>>().also { asked += it }
                .associateWith { Recognition(PhotoContent.BUILDINGS, isSkiSlope = it.length == 3 && !it.endsWith("-3")) }
        }

        pool.refreshRegion(bludenzDistrict, onlyEmpty = true)

        val perSpot = saved.groupBy({ it.imageId.substringBefore("-").toInt() }, { it.imageId })
        assertTrue((0..9).all { perSpot[it] == listOf("$it-3") }, "$perSpot")
        assertEquals(10 + 90 * 3, saved.size)
        assertTrue(asked.containsAll(saved.map { it.imageId }))
        assertEquals(asked.size, asked.toSet().size, "each photo is asked once")
    }

    @Test
    fun `buildings come before unknown photos and nature, each with panoramas first`() {
        val found = listOf("nature-pano", "unknown-flat", "unknown-pano", "building-flat", "building-pano", "nature-flat")
            .mapIndexed { index, id -> image(id, inMader(index * 200), panorama = id.endsWith("pano")) }

        fun best(target: Int) = planned(emptyList(), found, target, areaMeters = 200.0) { image ->
            when (image.imageId.substringBefore("-")) {
                "building" -> PhotoContent.BUILDINGS
                "unknown" -> PhotoContent.UNKNOWN
                else -> PhotoContent.NATURE
            }
        }.added.map { it.imageId }

        assertEquals(listOf("building-pano", "building-flat", "unknown-pano", "unknown-flat", "nature-pano"), best(5))
    }

    @Test
    fun `nature fills a pool only up to the 50 photos a region needs`() {
        val towns = districtSpots.take(30).mapIndexed { index, spot -> image("town$index", spot, panorama = false) }
        val nature = districtSpots.drop(30).mapIndexed { index, spot -> image("nature$index", spot, panorama = true) }
        fun naturePhotos(towns: List<MapillaryImage>) = planned(emptyList(), towns + nature, target = 300, areaMeters = 200.0) {
            if (it.imageId.startsWith("town")) PhotoContent.BUILDINGS else PhotoContent.NATURE
        }.added.count { it.imageId.startsWith("nature") }

        assertEquals(20, naturePhotos(towns))
        assertEquals(50, naturePhotos(emptyList()))
        assertEquals(0, naturePhotos(towns + districtSpots.drop(100).take(30).mapIndexed { index, spot -> image("townB$index", spot, false) }))
    }

    @Test
    fun `stored nature makes room for a new photo with a building`() {
        val nature = stored("1", inMader(0), panorama = true).copy(content = PhotoContent.NATURE)
        every { repository.findByRegionId(mader.id) } returns listOf(nature) + (2..60).map { stored("$it", inMader(it * 200 % 1_800), panorama = true) }.take(20)
        every { mapillary.searchImages(any(), any()) } returns (0..9).flatMap { cell -> (0..2).map { image("9$cell$it", inMader(cell * 200), panorama = false) } }

        pool.refreshRegion(mader, onlyEmpty = false)

        assertTrue(saved.isNotEmpty() && saved.all { it.content == PhotoContent.BUILDINGS }, "$saved")
        assertTrue(nature in deleted)
    }

    @Test
    fun `other photos take the place of nature, and what a photo shows is stored`() {
        every { repository.findByRegionId(bludenzDistrict.id) } returns emptyList()
        every { mapillary.searchImages(any(), any()) } returns
            districtSpots.flatMapIndexed { spot, position -> listOf(image("$spot-0", position, true), image("$spot-1", position, false)) }
        // Every panorama shows nature, every normal photo a building
        photosShow { if (it.endsWith("-0")) PhotoContent.NATURE else PhotoContent.BUILDINGS }

        pool.refreshRegion(bludenzDistrict, onlyEmpty = true)

        assertEquals(300, saved.size)
        assertTrue(saved.none { it.panorama } && saved.all { it.content == PhotoContent.BUILDINGS })
    }

    @Test
    fun `a run asks about 4 times the pool at most, in calls of 50`() {
        every { repository.findByRegionId(bludenzDistrict.id) } returns emptyList()
        var call = 0
        every { mapillary.searchImages(any(), any()) } answers {
            call++
            districtSpots.mapIndexed { index, spot -> image("$call-$index", spot, true) }
        }
        val asked = mutableListOf<Collection<String>>()
        every { mapillary.recognise(any()) } answers {
            asked += firstArg<Collection<String>>()
            asked.last().associateWith { Recognition(PhotoContent.NATURE, isSkiSlope = false) }
        }

        pool.refreshRegion(bludenzDistrict, onlyEmpty = true)

        assertEquals(1_200, asked.sumOf { it.size })
        assertTrue(asked.all { it.size <= 50 })
        assertEquals(50, saved.size)
    }

    @Test
    fun `when Mapillary stops telling what photos show, the pool is filled without`() {
        every { repository.findByRegionId(mader.id) } returns emptyList()
        every { mapillary.searchImages(any(), any()) } returns (0..9).map { image("$it", inMader(it * 200), true) }
        every { mapillary.recognise(any()) } returns null

        pool.refreshRegion(mader, onlyEmpty = true)

        verify(exactly = 1) { mapillary.recognise(any()) }
        assertTrue(saved.size >= 9 && saved.all { it.content == PhotoContent.UNKNOWN })
    }

    @Test
    fun `every area is searched once, then searching stops when the region holds enough panoramas`() {
        every { repository.findByRegionId(bludenzDistrict.id) } returns emptyList()
        var call = 0
        every { mapillary.searchImages(any(), any()) } answers {
            call++
            districtSpots.mapIndexed { index, spot -> image("$call-$index", spot, true) }
        }

        pool.refreshRegion(bludenzDistrict, onlyEmpty = false)

        // 300 cells x 3 panoramas are enough after 3 searches, but the other areas get their turn too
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
            val panoramas = if (call == 1) districtSpots.take(10).mapIndexed { i, spot -> image("p$i", spot, true) } else emptyList()
            panoramas + districtSpots.mapIndexed { i, spot -> image("$call-$i", spot, false) }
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
                in 1..3 -> districtSpots.mapIndexed { i, spot -> image("$call-$i", spot, false) }
                spots -> districtSpots.take(10).mapIndexed { i, spot -> image("p$i", spot, true) }
                else -> emptyList()
            }
        }

        pool.refreshRegion(bludenzDistrict, onlyEmpty = false)

        // Full after 3 searches, the panoramas come with the very last one
        verify(exactly = spots) { mapillary.searchImages(any(), any()) }
        assertEquals(10, saved.count { it.panorama })
        assertEquals(300, saved.size)
    }

    /** Photos on a fixed grid of about 330 x 230 m over the whole country, like the fake Mapillary of the docker test. */
    private fun gridPhotosIn(box: GeoBounds): List<MapillaryImage> {
        val rows = (box.south / 0.003).toInt() + 1..(box.north / 0.003).toInt()
        val columns = (box.west / 0.003).toInt() + 1..(box.east / 0.003).toInt()
        return rows.flatMap { row ->
            columns.map { column -> image("$row-$column", LatLong(lat = row * 0.003, long = column * 0.003), panorama = true) }
        }
    }

    @Test
    fun `the pool of Dornbirn comes from all over the town, not from a few spots`() {
        val dornbirn = regionService.find("AT-8-80301")!!
        val ground = groundOf(dornbirn.id)
        every { repository.findByRegionId(dornbirn.id) } returns emptyList()
        every { mapillary.searchImages(any(), any()) } answers { gridPhotosIn(firstArg()) }

        pool.refreshRegion(dornbirn, onlyEmpty = true)

        val positions = saved.map { LatLong(it.lat, it.long) }
        assertTrue(positions.all(ground::accepts))
        val perArea = positions.groupingBy(ground::areaOf).eachCount()
        assertTrue(perArea.size >= 35, "${perArea.size} areas")
        assertTrue(perArea.values.max() <= saved.size / 10, "$perArea")
    }

    @Test
    fun `the weekly run spreads a pool that came from one place`() {
        val vorarlberg = regionService.find("AT-8")!!
        val ground = groundOf(vorarlberg.id)
        val crowded = (0 until 1_000).map { stored("old$it", bludenzSpots[it % 100], panorama = true).copy(regionId = vorarlberg.id) }
        every { repository.findByRegionId(vorarlberg.id) } returns crowded
        every { mapillary.searchImages(any(), any()) } answers { gridPhotosIn(firstArg()) }

        pool.refreshRegion(vorarlberg, onlyEmpty = false)

        val gone = deleted.mapTo(HashSet()) { it.imageId }
        val kept = crowded.filter { it.imageId !in gone }.map { LatLong(it.lat, it.long) } + saved.map { LatLong(it.lat, it.long) }
        assertEquals(1_000, kept.size)
        assertTrue(kept.groupingBy(ground::areaOf).eachCount().size >= 80)
    }

    @Test
    fun `a run ends after 500 searches, also when nothing is found`() {
        val austria = regionService.find("AT")!!
        every { repository.findByRegionId(austria.id) } returns emptyList()
        every { mapillary.searchImages(any(), any()) } returns emptyList()

        val refresh = pool.refreshRegion(austria, onlyEmpty = true)!!

        assertTrue(spotCount(austria.id) > 500)
        assertEquals(500, refresh.searches)
        assertEquals(0, refresh.size)
        assertTrue(saved.isEmpty())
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
        verify(exactly = 0) { mapillary.photoUrls(any(), any()) }
    }

    @Test
    fun `the weekly run drops photos Mapillary no longer publishes and renews the URLs of the others`() {
        val kept = stored("1", inMader(0), true)
        val gone = stored("2", inMader(200), true)
        every { repository.findByRegionId(mader.id) } returns listOf(kept, gone)
        every { mapillary.photoUrls(listOf("1", "2"), retry = true) } returns mapOf("1" to urlOf("1"))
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
        every { mapillary.photoUrls(any(), retry = true) } returns null

        pool.refreshRegion(mader, onlyEmpty = true)

        assertNull(saved.single().url)
    }

    @Test
    fun `when Mapillary can't tell which photos still exist, the pool stays as it is`() {
        every { repository.findByRegionId(mader.id) } returns listOf(stored("1", inMader(0), true))
        every { mapillary.photoUrls(any(), retry = true) } returns null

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

    private fun refreshed(regionId: String, size: Int) = SchneaggguessPoolService.PoolRefresh(regionId, size, target = 300, added = size, removed = 0, searches = 10)

    @Test
    fun `the closing log line says whether the pools are filled`() {
        val italy = refreshed("IT", 300)
        val nothing = refreshed("FR", 0)

        assertEquals(PoolOutcome.FINISHED, outcomeOf(listOf(italy, refreshed("AT-8-80412", 23)), emptyList()))
        assertEquals(PoolOutcome.FINISHED, outcomeOf(emptyList(), emptyList()), "every pool was filled before")
        assertEquals(PoolOutcome.INCOMPLETE, outcomeOf(listOf(italy, nothing), emptyList()))
        assertEquals(PoolOutcome.INCOMPLETE, outcomeOf(listOf(italy), listOf("FR")))
        assertEquals(PoolOutcome.FAILED, outcomeOf(listOf(nothing), emptyList()), "Mapillary refused every search")
        assertEquals(PoolOutcome.FAILED, outcomeOf(emptyList(), listOf("FR")))
    }

    @Test
    fun `the closing log line names the regions without enough photos and the failed ones`() {
        val summary = poolSummary(listOf(refreshed("IT", 300), refreshed("AT-8-80412", 23)), listOf("FR"), 125.seconds)

        assertEquals("2 regions, 323 photos (+323 -0), 20 searches, 2 min; too few photos to be listed: AT-8-80412 23; not refreshed: FR", summary)
    }
}
