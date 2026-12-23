package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.random.Random

/** Builds the map of a round: one equal slice per slot around a shared center. Same input, same map. */
object MapGenerator {
    private const val MAX_ATTEMPTS = 50

    fun generate(seed: Long, slots: Int, sizeModifier: Double = 1.0): IoMap {
        require(slots in IoTuning.MIN_SLOTS..IoTuning.MAX_SLOTS) { "No Schneagg.io map for $slots slots" }
        val geometry = SliceGeometry(radius = sqrt(slots * IoTuning.TILES_PER_SLOT * sizeModifier / PI), sliceCount = slots)
        return (0 until MAX_ATTEMPTS).firstNotNullOfOrNull { attempt ->
            MapDraft(geometry, SliceTemplate(Random(seed + attempt), geometry.radius, slots, sizeModifier), sizeModifier).finish()
        } ?: error("No playable Schneagg.io map for seed $seed")
    }
}

/** A map while it is painted. */
private class MapDraft(private val geometry: SliceGeometry, private val template: SliceTemplate, private val sizeModifier: Double) {
    private val centerRegion = geometry.sliceCount * template.cells.size
    private val tiles = MutableList(geometry.tileCount) { TileType.VOID }
    private val regionIds = IntArray(geometry.tileCount) { IoMap.NO_REGION }

    /** The finished map, null when it is not playable. */
    fun finish(): IoMap? {
        tiles.indices.forEach(::paint)
        closeNarrowGaps()
        val reachable = reachableFromCenter()
        if (!isPlayable(reachable)) return null
        closePockets(reachable)
        return IoMap(geometry, sizeModifier, regions(), tiles.toList(), regionIds)
    }

    private fun paint(index: Int) {
        val position = geometry.slicePosition(index)
        if (position.distance > geometry.radius) return
        val cell = template.cellAt(position)
        regionIds[index] =
            if (cell == SliceTemplate.CENTER_CELL) centerRegion else position.slice * template.cells.size + cell
        tiles[index] = if (position.distance < LANDMARK_RADIUS) TileType.LANDMARK else template.tileAt(position, cell)
    }

    /** Passages one tile wide are traps: a snail can't turn round in them. */
    private fun closeNarrowGaps() {
        do {
            val gaps = tiles.indices.filter(::isNarrowGap)
            gaps.forEach { tiles[it] = TileType.MOUNTAIN }
        } while (gaps.isNotEmpty())
    }

    /** Between two obstacles; the edge of the map doesn't count, or its corners would grow together. */
    private fun isNarrowGap(index: Int): Boolean {
        if (tiles[index].blocks) return false
        val isBetweenColumns = isObstacle(index - 1) && isObstacle(index + 1)
        val isBetweenRows = isObstacle(index - geometry.size) && isObstacle(index + geometry.size)
        return isBetweenColumns || isBetweenRows
    }

    private fun isObstacle(index: Int): Boolean = tiles[index].blocks && tiles[index] != TileType.VOID

    private fun reachableFromCenter(): BooleanArray {
        val reached = BooleanArray(tiles.size)
        val open = ArrayDeque<Int>()
        fun visit(index: Int) {
            if (tiles[index].blocks || reached[index]) return
            reached[index] = true
            open.add(index)
        }
        visit(tiles.size / 2)
        while (open.isNotEmpty()) {
            val index = open.removeFirst()
            visit(index - 1)
            visit(index + 1)
            visit(index - geometry.size)
            visit(index + geometry.size)
        }
        return reached
    }

    private fun isPlayable(reachable: BooleanArray): Boolean {
        val spawnsConnected = (0 until geometry.sliceCount).all { slice ->
            reachable[geometry.indexAt(geometry.onCenterLine(slice, IoTuning.SPAWN_RING * geometry.radius))]
        }
        val pocketTiles = tiles.indices.count { !tiles[it].blocks && !reachable[it] }
        return spawnsConnected && pocketTiles <= tiles.size * MAX_POCKET_SHARE
    }

    /** Tiles nobody can drive to become blocking. */
    private fun closePockets(reachable: BooleanArray) {
        tiles.indices.filter { !tiles[it].blocks && !reachable[it] }.forEach { tiles[it] = TileType.MOUNTAIN }
    }

    private fun regions(): List<IoRegion> {
        val claimable = IntArray(centerRegion + 1)
        tiles.forEachIndexed { index, tile -> if (!tile.blocks) claimable[regionIds[index]]++ }
        return List(centerRegion) { id ->
            val cell = template.cells[id % template.cells.size]
            IoRegion(id, cell.type, cell.ring, slice = id / template.cells.size, claimable[id])
        } + IoRegion(centerRegion, RegionType.CENTER, Ring.CENTER, slice = null, claimable[centerRegion])
    }

    private companion object {
        const val MAX_POCKET_SHARE = 0.01
        const val LANDMARK_RADIUS = 1.6
    }
}
