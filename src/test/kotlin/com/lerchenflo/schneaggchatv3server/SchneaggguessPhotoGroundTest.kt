package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.GridCell
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoGround
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPoolService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessRegionService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.areaMeters
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.gridCellOf
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.RegionLevel
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.RegionNames
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoBounds
import com.lerchenflo.schneaggchatv3server.util.GeoUtils
import com.lerchenflo.schneaggchatv3server.util.MultiPolygonCoordinates
import org.junit.jupiter.api.Test
import kotlin.math.min
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Where a region's photos come from and how it is split into areas (docs/schneaggguess-plan.md, S26, S27). */
class SchneaggguessPhotoGroundTest {

    private val regionService = SchneaggguessRegionService()

    private fun groundOf(regionId: String): SchneaggguessPhotoGround {
        val region = regionService.find(regionId)!!
        return SchneaggguessPhotoGround(region, regionService.settlementsOf(region))
    }

    private operator fun GeoBounds.contains(position: LatLong) = position.lat in south..north && position.long in west..east

    private fun GeoBounds.heightMeters() = GeoUtils.haversineMeters(LatLong(south, west), LatLong(north, west))

    private fun GeoBounds.widthMeters(): Double {
        val middle = (south + north) / 2
        return GeoUtils.haversineMeters(LatLong(middle, west), LatLong(middle, east))
    }

    private fun assertAbout(expected: Double, actual: Double, message: String) =
        assertEquals(expected, actual, absoluteTolerance = expected * 0.01, message)

    /** A made-up region of about 3 x 2.2 km between 9.70 and 9.74 east. */
    private val testRegion = SchneaggguessRegion(
        id = "test", parentId = null, level = RegionLevel.MUNICIPALITY, names = RegionNames("Test", "Test", "Test"),
        diagonalMeters = 3_750, outline = rectangle(west = 9.70, east = 9.74),
    )

    private fun rectangle(west: Double, east: Double): MultiPolygonCoordinates = listOf(
        listOf(listOf(listOf(west, 47.40), listOf(east, 47.40), listOf(east, 47.42), listOf(west, 47.42), listOf(west, 47.40))),
    )

    @Test
    fun `areas are a 25th of the diagonal wide, but at least 200 m`() {
        val world = regionService.find("world")!!
        assertEquals(world.diagonalMeters / 25.0, world.areaMeters(), absoluteTolerance = 0.001)
        assertEquals(200.0, regionService.find("AT-8-80412")!!.areaMeters(), "Mäder")
    }

    @Test
    fun `cells keep their size in meters from the equator to the north`() {
        for (lat in listOf(-60.0, 0.0, 47.4, 70.0)) {
            for (size in listOf(200.0, 5_000.0)) {
                val position = LatLong(lat = lat, long = 9.7)
                val cell = gridCellOf(position, size)
                val middle = cell.center(size)
                val eastern = GridCell(cell.row, cell.column + 1).center(size)
                val northern = GridCell(cell.row + 1, cell.column).center(size)

                assertEquals(cell, gridCellOf(middle, size), "$lat, $size m")
                assertAbout(size, GeoUtils.haversineMeters(middle, eastern), "width at $lat, $size m")
                assertAbout(size, GeoUtils.haversineMeters(middle, northern.copy(long = middle.long)), "height at $lat, $size m")
                assertTrue(GeoUtils.haversineMeters(position, middle) <= size * 0.72, "$lat, $size m: the position is in its cell")
            }
        }
    }

    @Test
    fun `a search box covers a small area as a whole and is at most 2 km wide`() {
        listOf("AT-8-80301", "AT-8-80412", "AT-8", "world").forEach { regionId ->
            val ground = groundOf(regionId)
            val box = ground.searchBoxAround(LatLong(lat = 47.4130, long = 9.7417))

            assertAbout(min(ground.areaMeters, 2_000.0), box.heightMeters(), regionId)
            assertAbout(min(ground.areaMeters, 2_000.0), box.widthMeters(), regionId)
        }
    }

    @Test
    fun `the search boxes of Dornbirn cover the town and leave the mountains out`() {
        val ground = groundOf("AT-8-80301")
        val boxes = ground.searchSpots().values.flatten().map(ground::searchBoxAround)
        val settled = (0 until 50)
            .flatMap { row -> (0 until 35).map { column -> LatLong(lat = 47.36 + row * 0.002, long = 9.70 + column * 0.003) } }
            .filter(ground::accepts)

        assertTrue(settled.size > 300, "${settled.size} settled spots")
        // The corner of a box may hold a sliver of a settlement too small to be found
        val covered = settled.count { spot -> boxes.any { spot in it } }
        assertTrue(covered >= settled.size * 0.98, "$covered of ${settled.size}")
        assertTrue(boxes.none { LatLong(lat = 47.3869, long = 9.7597) in it }, "Karren")
    }

    @Test
    fun `World, Europe and Austria are searched around their places`() {
        listOf("world", "europe", "AT").forEach { regionId ->
            val spots = groundOf(regionId).searchSpots().values.flatten()
            val places = regionService.find(regionId)!!.samplePoints.map { (long, lat) -> LatLong(lat = lat, long = long) }

            assertEquals(places.toSet(), spots.toSet(), regionId)
        }
    }

    @Test
    fun `one run can search every area of every region`() {
        regionService.regions.forEach { region ->
            assertTrue(groundOf(region.id).searchSpots().size <= SchneaggguessPoolService.SEARCHES_PER_RUN, region.id)
        }
    }

    @Test
    fun `settlements narrow a region down, without any its whole outline counts`() {
        val east = LatLong(lat = 47.41, long = 9.73)
        val west = LatLong(lat = 47.41, long = 9.71)
        val outside = LatLong(lat = 47.41, long = 9.75)

        val whole = SchneaggguessPhotoGround(testRegion, settlements = null)
        assertTrue(whole.accepts(east) && whole.accepts(west))
        assertFalse(whole.accepts(outside))
        assertTrue(whole.searchSpots().values.flatten().any { it.long > 9.73 })

        // The settlement goes on beyond the region's western border
        val western = SchneaggguessPhotoGround(testRegion, settlements = rectangle(west = 9.60, east = 9.72))
        assertTrue(western.accepts(west))
        assertFalse(western.accepts(east))
        assertFalse(western.accepts(LatLong(lat = 47.41, long = 9.65)), "in the settlement, but not in the region")
        // Half a box (about 0.0014 degrees) may reach over the borders
        val spots = western.searchSpots().values.flatten()
        assertTrue(spots.isNotEmpty() && spots.all { it.long in 9.698..9.722 }, "${spots.minOf { it.long }} to ${spots.maxOf { it.long }}")
    }
}
