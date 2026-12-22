package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.DAILY_REGION_ID
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.RegionLevel
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoUtils
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The region seed (docs/schneaggguess-plan.md, S4 to S7, S26, S30) and the outline math of [GeoUtils]. */
class SchneaggguessRegionTest {

    private val regionService = schneaggguessTestRegions

    private fun square(west: Double, south: Double, size: Double) = listOf(
        listOf(west, south), listOf(west + size, south), listOf(west + size, south + size),
        listOf(west, south + size), listOf(west, south),
    )

    private fun regionsAt(lat: Double, long: Double): List<String> = regionService.regions
        .filter { region -> region.outline?.let { GeoUtils.contains(it, LatLong(lat, long)) } ?: false }
        .map { it.id }

    @Test
    fun `a point counts as inside only within a border and outside of its holes`() {
        val withHoleAndIsland = listOf(
            listOf(square(0.0, 0.0, 10.0), square(4.0, 4.0, 2.0)),
            listOf(square(20.0, 0.0, 1.0)),
        )

        assertTrue(GeoUtils.contains(withHoleAndIsland, LatLong(lat = 1.0, long = 2.0)))
        assertFalse(GeoUtils.contains(withHoleAndIsland, LatLong(lat = 5.0, long = 5.0)), "inside the hole")
        assertTrue(GeoUtils.contains(withHoleAndIsland, LatLong(lat = 0.5, long = 20.5)), "on the island")
        assertFalse(GeoUtils.contains(withHoleAndIsland, LatLong(lat = 0.5, long = 15.0)), "between both polygons")
        assertFalse(GeoUtils.contains(withHoleAndIsland, LatLong(lat = 20.5, long = 0.5)), "lat and long swapped")
    }

    @Test
    fun `every region has a known parent of a wider level`() {
        val regions = regionService.regions

        assertEquals(regions.size, regions.map { it.id }.toSet().size)
        assertEquals(listOf("world"), regions.filter { it.parentId == null }.map { it.id })
        regions.filter { it.parentId != null }.forEach { region ->
            val parent = assertNotNull(regionService.find(region.parentId!!), "parent of ${region.id}")
            assertTrue(parent.level < region.level, "${region.id} below ${parent.id}")
        }
        assertEquals(RegionLevel.STATE, regionService.find(DAILY_REGION_ID)?.level)
        assertNull(regionService.find("AT-9"))
    }

    @Test
    fun `only the World has no outline, and the diagonal belongs to the outline`() {
        regionService.regions.forEach { region ->
            val outline = region.outline
            if (region.level == RegionLevel.WORLD) {
                assertNull(outline)
                return@forEach
            }
            val bounds = GeoUtils.boundsOf(assertNotNull(outline, region.id))
            val diagonal = GeoUtils.haversineMeters(LatLong(bounds.south, bounds.west), LatLong(bounds.north, bounds.east))
            assertTrue(abs(diagonal - region.diagonalMeters) <= 1, "${region.id}: $diagonal")
        }
    }

    @Test
    fun `known places lie in the right regions`() {
        assertEquals(listOf("europe", "AT", "AT-8", "AT-8-803", "AT-8-80301", "AT-8-80301-TOWN"), regionsAt(47.4130, 9.7417), "Dornbirn")
        assertEquals(listOf("europe", "AT", "AT-8", "AT-8-801"), regionsAt(47.2080, 10.1417), "Lech")
        assertEquals(listOf("europe", "AT"), regionsAt(48.2085, 16.3727), "Vienna")
        assertEquals(listOf("europe", "LI"), regionsAt(47.1410, 9.5215), "Vaduz")
        assertEquals(listOf("asia"), regionsAt(56.84, 60.6), "Yekaterinburg")
    }

    @Test
    fun `big cities lie in their continent and their country`() {
        assertEquals(listOf("europe", "IT"), regionsAt(41.9000, 12.5000), "Rome")
        assertEquals(listOf("europe", "FR"), regionsAt(48.8570, 2.3520), "Paris")
        assertEquals(listOf("europe", "GB"), regionsAt(51.5070, -0.1280), "London")
        assertEquals(listOf("north-america", "US"), regionsAt(40.7128, -74.0060), "New York")
        assertEquals(listOf("asia", "JP"), regionsAt(35.6812, 139.7671), "Tokyo")
        assertEquals(listOf("south-america", "BR"), regionsAt(-22.9068, -43.1729), "Rio")
        assertEquals(listOf("oceania", "AU"), regionsAt(-33.8688, 151.2093), "Sydney")
        assertEquals(listOf("africa"), regionsAt(-1.2864, 36.8172), "Nairobi")
        assertEquals(listOf("south-america"), regionsAt(-34.6037, -58.3816), "Buenos Aires")
        assertEquals(listOf("oceania"), regionsAt(-36.8485, 174.7633), "Auckland")
    }

    @Test
    fun `overseas areas count to no country`() {
        assertEquals(listOf("north-america"), regionsAt(21.3069, -157.8583), "Honolulu")
        assertEquals(listOf("south-america"), regionsAt(4.9224, -52.3135), "Cayenne")
        assertEquals(emptyList(), regionsAt(28.12, -15.43), "Las Palmas")
    }

    @Test
    fun `sample points exist down to countries without settlements and lie inside of their region`() {
        regionService.regions.forEach { region ->
            val hasSamplePoints = region.level <= RegionLevel.COUNTRY && regionService.settlementsOf(region) == null
            assertEquals(hasSamplePoints, region.samplePoints.isNotEmpty(), region.id)
            region.outline?.let { outline ->
                assertTrue(region.samplePoints.all { (long, lat) -> GeoUtils.contains(outline, LatLong(lat, long)) }, region.id)
            }
        }
    }

    @Test
    fun `Vorarlberg with every region in it and Liechtenstein have settlements, the others none`() {
        val ofVorarlberg = assertNotNull(regionService.settlementsOf(regionService.find("AT-8")!!))
        val ofLiechtenstein = assertNotNull(regionService.settlementsOf(regionService.find("LI")!!))
        assertTrue(GeoUtils.contains(ofLiechtenstein, LatLong(47.1410, 9.5215)), "Vaduz")

        regionService.regions.forEach { region ->
            val expected = when {
                region.id.startsWith("AT-8") -> ofVorarlberg
                region.id == "LI" -> ofLiechtenstein
                else -> null
            }
            assertEquals(expected, regionService.settlementsOf(region), region.id)
        }
    }

    @Test
    fun `settlements are closed outlines around the towns, not the mountains`() {
        val settlements = regionService.settlementsOf(regionService.find("AT-8")!!)!!

        assertTrue(settlements.size >= 50, "${settlements.size} settlements")
        assertTrue(settlements.flatten().all { ring -> ring.size >= 4 && ring.first() == ring.last() })
        listOf(
            "Dornbirn" to LatLong(47.4130, 9.7417), "Bregenz" to LatLong(47.5031, 9.7471),
            "Feldkirch" to LatLong(47.2377, 9.5985), "Lech" to LatLong(47.2080, 10.1417),
        ).forEach { (name, position) -> assertTrue(GeoUtils.contains(settlements, position), name) }
        listOf(
            "Karren" to LatLong(47.3869, 9.7597), "Hoher Freschen" to LatLong(47.3083, 9.7806), "Piz Buin" to LatLong(46.8442, 10.1186),
        ).forEach { (name, position) -> assertFalse(GeoUtils.contains(settlements, position), name) }
    }

    @Test
    fun `every municipality has its main town as a smaller region of its own`() {
        val municipalities = regionService.regions.filter { it.level == RegionLevel.MUNICIPALITY }
        val towns = regionService.regions.filter { it.level == RegionLevel.TOWN }

        assertEquals(municipalities.map { it.id }, towns.map { it.parentId })
        towns.forEach { town ->
            assertEquals("${town.parentId}-TOWN", town.id)
            assertEquals(1, town.outline!!.single().size, "${town.id}: one outline without holes")
            assertTrue(town.diagonalMeters < regionService.find(town.parentId!!)!!.diagonalMeters, town.id)
        }
    }

    @Test
    fun `the town of Dornbirn ends before Ebnit and the mountains`() {
        assertEquals(listOf("europe", "AT", "AT-8", "AT-8-803", "AT-8-80301"), regionsAt(47.3500, 9.7474), "Ebnit")
        assertEquals(listOf("europe", "AT", "AT-8", "AT-8-803", "AT-8-80301"), regionsAt(47.3869, 9.7597), "Karren")
    }

    @Test
    fun `the version follows the listed regions, not their order`() {
        val version = regionService.versionOf(listOf("world", "AT-8"))

        assertTrue(version.matches(Regex("[0-9a-f]{16}")), version)
        assertEquals(version, regionService.versionOf(listOf("AT-8", "world")))
        assertNotEquals(version, regionService.versionOf(listOf("AT-8")))
    }
}
