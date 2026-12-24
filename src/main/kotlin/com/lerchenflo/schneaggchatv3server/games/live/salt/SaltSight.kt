package com.lerchenflo.schneaggchatv3server.games.live.salt

import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeStep
import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * What the walls leave to see. The app draws the dark parts itself, line by line from the middle of the
 * own snail. This is a little more generous, so nobody appears there too late.
 */
object SaltSight {
    private const val LINE_STEP = 0.1
    private const val TO_THE_SIDE = 0.35

    /** More than anybody can see, in tiles. */
    private const val FARTHEST = 9

    /** Of a tile, any of them is enough. */
    private val SEEN_POINTS = listOf(0.0 to 0.0, TO_THE_SIDE to 0.0, -TO_THE_SIDE to 0.0, 0.0 to TO_THE_SIDE, 0.0 to -TO_THE_SIDE)

    /** Parts of a step on which the viewer looks around. */
    private val LOOKS = listOf(0.0, 0.25, 0.5, 0.75, 1.0)

    /** Tiles in sight from any point between two tiles. */
    private val seenTiles = ConcurrentHashMap<Pair<Int, Int>, BitSet>()

    fun canSee(viewer: SaltActor, other: SaltActor, time: Long): Boolean =
        other.steps.any { canSee(viewer, it.from) || canSee(viewer, it.to) } || isAnySideInSight(viewer.positionAt(time), other.positionAt(time))

    fun canSee(viewer: SaltActor, tile: Int): Boolean = viewer.steps.any { seenFrom(it)[tile] }

    private val SaltActor.steps: List<MazeStep> get() = listOfNotNull(step, next)

    private fun seenFrom(step: MazeStep): BitSet = seenTiles.computeIfAbsent(step.from to step.to) { (from, to) ->
        val eyes = LOOKS.map { part -> rowOf(from) + (rowOf(to) - rowOf(from)) * part to columnOf(from) + (columnOf(to) - columnOf(from)) * part }
        BitSet().apply {
            for (tile in 0 until SaltMap.COLUMNS * SaltMap.LAYOUT.size) {
                val isNear = hypot(rowOf(tile) - rowOf(from), columnOf(tile) - columnOf(from)) <= FARTHEST
                if (isNear && !SaltMap.isWall(tile) && eyes.any { isTileInSight(it, tile) }) set(tile)
            }
        }
    }

    private fun isTileInSight(eye: Pair<Double, Double>, tile: Int): Boolean =
        SEEN_POINTS.any { (down, right) -> isLineFree(eye, rowOf(tile) + down to columnOf(tile) + right) } || isAnySideInSight(eye, rowOf(tile) to columnOf(tile))

    /** The app's own rule: the middle or one side, seen from the viewer. */
    internal fun isAnySideInSight(eye: Pair<Double, Double>, place: Pair<Double, Double>): Boolean {
        val (rows, columns) = place.first - eye.first to place.second - eye.second
        val length = hypot(rows, columns)
        if (length == 0.0) return true
        return listOf(0.0, TO_THE_SIDE, -TO_THE_SIDE).any { side ->
            isLineFree(eye, place.first - columns / length * side to place.second + rows / length * side)
        }
    }

    private fun isLineFree(from: Pair<Double, Double>, to: Pair<Double, Double>): Boolean {
        val (rows, columns) = to.first - from.first to to.second - from.second
        val pieces = ceil(hypot(rows, columns) / LINE_STEP).toInt().coerceAtLeast(1)
        return (0..pieces).none { piece ->
            val part = piece.toDouble() / pieces
            SaltMap.isWall((from.first + rows * part).roundToInt() * SaltMap.COLUMNS + (from.second + columns * part).roundToInt())
        }
    }

    private fun rowOf(tile: Int): Double = (tile / SaltMap.COLUMNS).toDouble()

    private fun columnOf(tile: Int): Double = (tile % SaltMap.COLUMNS).toDouble()
}
