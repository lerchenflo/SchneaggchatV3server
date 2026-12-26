package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.bot

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.IoMap
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Movement
import kotlin.math.PI
import kotlin.math.abs

/** Shortest ways over the grid in the four directions. Reuses its memory: only for one thread. */
class PathFinder(private val map: IoMap) {
    private val cameFrom = IntArray(map.tileCount)
    private val open = IntArray(map.tileCount)

    /** Heading of each direction and what it adds to the tile index. */
    private val directionSteps = listOf(0.0 to 1, PI / 2 to map.size, PI to -1, -PI / 2 to -map.size)

    /** Tiles from the one after [start] to the first tile that is a goal; empty when already there, null without a way. */
    fun findPath(start: Int, heading: Double, isOpen: (Int) -> Boolean, isGoal: (Int) -> Boolean): List<Int>? {
        val end = search(start, heading, isOpen, isGoal)
        return if (isGoal(end)) pathTo(end, start) else null
    }

    /** The way to the open tile with the longest way: out of a dead end. */
    fun findLongestPath(start: Int, heading: Double, isOpen: (Int) -> Boolean): List<Int> = pathTo(search(start, heading, isOpen) { false }, start)

    /**
     * Breadth-first search; returns the goal it found or the last tile it reached. Among equally short ways it goes
     * straight on first: a fixed order would pull all bots to the same side of the map.
     */
    private fun search(start: Int, heading: Double, isOpen: (Int) -> Boolean, isGoal: (Int) -> Boolean): Int {
        val directions = directionSteps.sortedBy { (angle, _) -> abs(Movement.angleBetween(heading, angle)) }.map { (_, step) -> step }.toIntArray()
        cameFrom.fill(UNSEEN)
        cameFrom[start] = start
        if (isGoal(start)) return start
        open[0] = start
        var count = 1
        var next = 0
        while (next < count) {
            val index = open[next++]
            for (direction in directions) {
                val neighbour = index + direction
                if (map.isBlocking(neighbour) || cameFrom[neighbour] != UNSEEN || !isOpen(neighbour)) continue
                cameFrom[neighbour] = index
                if (isGoal(neighbour)) return neighbour
                open[count++] = neighbour
            }
        }
        return open[count - 1]
    }

    private fun pathTo(end: Int, start: Int): List<Int> =
        generateSequence(end) { cameFrom[it] }.takeWhile { it != start }.toList().asReversed()

    private companion object {
        const val UNSEEN = -1
    }
}
