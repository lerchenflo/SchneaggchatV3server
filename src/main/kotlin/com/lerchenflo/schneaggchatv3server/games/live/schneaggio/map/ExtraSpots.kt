package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.ExtraType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.random.Random

/** Where extras can lie. Every slice has the same spots at its own rotation, so all are equal. */
object ExtraSpots {
    private const val INSIDE_SPOTS = 2
    /** Next to the neighbour's spot, so the two fight over them. */
    private const val BORDER_SPOTS = 1
    /** From this share of the way to the slice's border on. */
    private const val BORDER_SHARE = 0.8

    /** Some spots for every type, each of them as one tile per slice. */
    fun choose(map: IoMap, random: Random): Map<ExtraType, List<List<Int>>> = ExtraType.entries.associateWith { type ->
        val (atBorder, inside) = spotsFor(type, map).partition { isAtBorder(it.first(), map.geometry) }
        inside.shuffled(random).take(INSIDE_SPOTS) + atBorder.shuffled(random).take(BORDER_SPOTS)
    }

    /** A tile of slice 0 and the same place in all others; only where every slice has the right ground and a tile of its own. */
    private fun spotsFor(type: ExtraType, map: IoMap): List<List<Int>> = (0 until map.tileCount)
        .filter { map.geometry.slicePosition(it).slice == 0 && isGroundFor(type, map, it) }
        .map { index -> map.geometry.slicePosition(index).let { place -> List(map.geometry.sliceCount) { map.geometry.indexAt(place.copy(slice = it)) } } }
        .filter { spot -> spot.toSet().size == spot.size && spot.all { isGroundFor(type, map, it) } }

    private fun isGroundFor(type: ExtraType, map: IoMap, index: Int): Boolean = !map.isBlocking(index) && when (map.regions[map.regionOf(index)].type) {
        RegionType.FIELD, RegionType.VILLAGE -> type == ExtraType.EXTRA_LIFE
        RegionType.HILL -> type == ExtraType.BOOST
        RegionType.FOREST -> type == ExtraType.LANTERN
        RegionType.HOME, RegionType.MOUNTAIN, RegionType.CENTER -> false
    }

    private fun isAtBorder(index: Int, geometry: SliceGeometry): Boolean =
        abs(geometry.slicePosition(index).angle) > BORDER_SHARE * PI / geometry.sliceCount
}
