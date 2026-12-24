package com.lerchenflo.schneaggchatv3server.games.live.salt

import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * What the walls leave to see. The app draws the dark parts itself, line by line from the middle of the
 * own snail. This is a little more generous, so nobody appears there too late: the app is already a bit
 * further than the server, so it counts what can be seen from anywhere on the tile.
 */
object SaltSight {
    private const val LINE_STEP = 0.1
    private const val TO_THE_SIDE = 0.35

    /** More than anybody can see, in tiles. */
    private const val FARTHEST = 9

    /** Of a tile, any of them is enough. */
    private val POINTS = listOf(0.0 to 0.0, TO_THE_SIDE to 0.0, -TO_THE_SIDE to 0.0, 0.0 to TO_THE_SIDE, 0.0 to -TO_THE_SIDE)

    /** Tiles in sight from any point of a tile. */
    private val seenTiles = ConcurrentHashMap<Int, BitSet>()

    fun canSee(eye: Spot, place: Spot): Boolean = canSee(eye, SaltMap.tileOf(place)) || isAnySideInSight(eye, place)

    fun canSee(eye: Spot, tile: Int): Boolean = seenFrom(SaltMap.tileOf(eye))[tile] || isAnySideInSight(eye, SaltMap.spotOf(tile))

    private fun seenFrom(tile: Int): BitSet = seenTiles.computeIfAbsent(tile) {
        val eyes = pointsOf(tile)
        BitSet().apply {
            for (other in 0 until SaltMap.COLUMNS * SaltMap.LAYOUT.size) {
                val isNear = SaltWays.distance(SaltMap.spotOf(tile), SaltMap.spotOf(other)) <= FARTHEST
                if (isNear && !SaltMap.isWall(other) && eyes.any { isTileInSight(it, other) }) set(other)
            }
        }
    }

    private fun pointsOf(tile: Int): List<Spot> = SaltMap.spotOf(tile).let { middle -> POINTS.map { (right, down) -> Spot(middle.x + right, middle.y + down) } }

    private fun isTileInSight(eye: Spot, tile: Int): Boolean = pointsOf(tile).any { isLineFree(eye, it) } || isAnySideInSight(eye, SaltMap.spotOf(tile))

    /** The app's own rule: the middle or one side, seen from the viewer. */
    internal fun isAnySideInSight(eye: Spot, place: Spot): Boolean {
        val length = SaltWays.distance(eye, place)
        if (length == 0.0) return true
        val (toRight, toBottom) = (place.x - eye.x) / length to (place.y - eye.y) / length
        return listOf(0.0, TO_THE_SIDE, -TO_THE_SIDE).any { side -> isLineFree(eye, Spot(place.x + toBottom * side, place.y - toRight * side)) }
    }

    private fun isLineFree(from: Spot, to: Spot): Boolean {
        val pieces = ceil(hypot(to.x - from.x, to.y - from.y) / LINE_STEP).toInt().coerceAtLeast(1)
        return (0..pieces).none { piece ->
            val part = piece.toDouble() / pieces
            SaltMap.isWall(SaltMap.tileOf(Spot(from.x + (to.x - from.x) * part, from.y + (to.y - from.y) * part)))
        }
    }
}
