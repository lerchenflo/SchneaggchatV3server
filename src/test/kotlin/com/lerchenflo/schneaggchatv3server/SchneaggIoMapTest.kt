package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.ExtraType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.ExtraSpots
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.IoMap
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.MapGenerator
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.RegionType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.Ring
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.TileType
import org.junit.jupiter.api.Test
import kotlin.io.encoding.Base64
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Maps of Schneagg.io: the same for a seed, fair for every slice and playable. */
class SchneaggIoMapTest {

    private val maps = (2..8).flatMap { slots -> (1L..10L).map { seed -> MapGenerator.generate(seed, slots) } }

    @Test
    fun `the same seed gives the same map`() {
        val first = MapGenerator.generate(seed = 7, slots = 6)
        val second = MapGenerator.generate(seed = 7, slots = 6)

        assertEquals(first.encodeTiles(), second.encodeTiles())
        assertEquals(first.encodeRegionIds(), second.encodeRegionIds())
        assertEquals(first.regions, second.regions)
        assertNotEquals(first.encodeTiles(), MapGenerator.generate(seed = 8, slots = 6).encodeTiles())
    }

    @Test
    fun `every slice has nearly the same tiles`() = maps.forEach { map ->
        val slices = tilesPerSlice(map)
        TileType.entries.forEach { type ->
            val counts = slices.map { tiles -> tiles.count { it == type } }
            val allowed = maxOf(14.0, 0.15 * counts.average())
            assertTrue(counts.max() - counts.min() <= allowed, "$type per slice of ${slices.size}: $counts")
        }
    }

    @Test
    fun `every slice has the same regions`() = maps.forEach { map ->
        val slices = map.regions.filter { it.slice != null }.groupBy { it.slice }.values

        assertEquals(map.geometry.sliceCount, slices.size)
        slices.forEach { regions -> assertEquals(slices.first().map { it.type to it.ring }, regions.map { it.type to it.ring }) }
        assertEquals(1, map.regions.count { it.ring == Ring.CENTER })
        assertTrue(map.regions.all { it.claimableTiles > 0 })
    }

    @Test
    fun `every spawn and every free tile is connected to the center`() = maps.forEach { map ->
        val reached = reachableFrom(map, map.tileCount / 2)

        assertEquals((0 until map.tileCount).filterNot(map::isBlocking).toSet(), reached)
        (0 until map.geometry.sliceCount).forEach { assertTrue(map.geometry.indexAt(map.spawnPoint(it)) in reached) }
    }

    @Test
    fun `obstacles are no specks, homes have room and every region is worth driving to`() {
        val many = (2..8).flatMap { slots -> listOf(0.8, 1.0, 1.25).flatMap { size -> (1L..40L).toList().parallelStream().map { seed -> MapGenerator.generate(seed, slots, size) }.toList() } }
        many.forEach { map ->
            fun isObstacle(index: Int) = map.isBlocking(index) && map.tile(index) != TileType.VOID
            val squares = (0 until map.tileCount).filter(::isObstacle).filter { index ->
                listOf(0, -1).any { left -> listOf(0, -map.size).any { up -> listOf(0, 1, map.size, map.size + 1).all { isObstacle(index + left + up + it) } } }
            }.toSet()
            val alone = (0 until map.tileCount).filter(::isObstacle).filter { index -> index !in squares && neighbours(map, index).none(::isObstacle) }
            assertTrue(alone.isEmpty(), "$alone")
            (0 until map.geometry.sliceCount).forEach { slice ->
                val spawn = map.spawnPoint(slice)
                val room = (0 until map.tileCount).filter { map.geometry.tileMiddle(it).distanceTo(spawn) <= IoTuning.HOME_RADIUS + 1 }
                assertTrue(room.none(::isObstacle), "home of slice $slice")
            }
        }
        val smallest = many.flatMap { it.regions }.groupBy { it.type }.mapValues { (_, regions) -> regions.minOf { it.claimableTiles } }
        val freeShare = many.minOf { map -> map.regions.minOf { region -> region.claimableTiles.toDouble() / (0 until map.tileCount).count { map.regionOf(it) == region.id } } }
        val blocked = many.map { map -> (0 until map.tileCount).count { map.isBlocking(it) && map.tile(it) != TileType.VOID }.toDouble() / map.regions.sumOf { it.claimableTiles } }
        println("IO maps: ${many.size}, obstacles ${(blocked.average() * 1000).toInt() / 10.0} %, most ${(blocked.max() * 1000).toInt() / 10.0} %, fewest free tiles in a region $smallest, smallest free share $freeShare")
        assertTrue(freeShare >= 0.5, "$freeShare")
    }

    @Test
    fun `villages touch neither each other nor the center`() = maps.forEach { map ->
        val valuable = map.regions.filter { it.type == RegionType.VILLAGE || it.type == RegionType.CENTER }.map { it.id }.toSet()
        (0 until map.tileCount).filter { map.regionOf(it) in valuable }.forEach { index ->
            val touching = neighbours(map, index).map(map::regionOf).filter { it in valuable && it != map.regionOf(index) }
            assertTrue(touching.isEmpty(), "regions ${map.regionOf(index)} and $touching touch")
        }
    }

    @Test
    fun `every slice has the same extras on the right ground`() = maps.forEach { map ->
        val ground = mapOf(
            ExtraType.EXTRA_LIFE to setOf(RegionType.FIELD, RegionType.VILLAGE),
            ExtraType.BOOST to setOf(RegionType.HILL),
            ExtraType.LANTERN to setOf(RegionType.FOREST),
        )
        val spotsByType = ExtraSpots.choose(map, Random(1))
        assertEquals(ground.keys, spotsByType.keys)
        spotsByType.forEach { (type, spots) ->
            assertTrue(spots.isNotEmpty(), "$type has a place")
            spots.forEach { spot ->
                assertEquals(map.geometry.sliceCount, spot.toSet().size)
                assertTrue(spot.none(map::isBlocking))
                assertTrue(spot.all { map.regions[map.regionOf(it)].type in ground.getValue(type) })
                assertTrue(spot.maxOf(map::centerDistance) - spot.minOf(map::centerDistance) < 1.5, "as far from the middle for everybody")
            }
        }
    }

    @Test
    fun `the encoding holds every tile and region`() {
        val map = MapGenerator.generate(seed = 3, slots = 5)
        val tiles = 0 until map.tileCount

        assertEquals(tiles.map { map.tile(it).code }, map.encodeTiles().toList())
        assertEquals(tiles.map(map::regionOf), Base64.decode(map.encodeRegionIds()).map { it.toInt() and 0xFF })
    }

    @Test
    fun `the map grows with its slots and its size setting`() {
        val normal = MapGenerator.generate(seed = 1, slots = 4)

        assertTrue(MapGenerator.generate(seed = 1, slots = 8).radius > normal.radius)
        assertTrue(MapGenerator.generate(seed = 1, slots = 4, sizeModifier = 0.8).radius < normal.radius)
        assertTrue(abs(normal.regions.sumOf { it.claimableTiles } - 4 * 1_500) < 600)
    }

    private fun tilesPerSlice(map: IoMap): List<List<TileType>> = (0 until map.tileCount)
        .filter { map.regionOf(it) != IoMap.NO_REGION && map.regions[map.regionOf(it)].slice != null }
        .groupBy { map.regions[map.regionOf(it)].slice }.values.map { tiles -> tiles.map(map::tile) }

    private fun reachableFrom(map: IoMap, start: Int): Set<Int> {
        val reached = mutableSetOf(start)
        val open = ArrayDeque(listOf(start))
        while (open.isNotEmpty()) {
            neighbours(map, open.removeFirst()).filter { !map.isBlocking(it) && reached.add(it) }.forEach(open::add)
        }
        return reached
    }

    private fun neighbours(map: IoMap, index: Int) = listOf(index - 1, index + 1, index - map.size, index + map.size)
}
