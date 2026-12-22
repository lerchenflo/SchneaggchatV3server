package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.bot

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.IoMap

/** Shortest ways over the grid in the four directions. Reuses its memory: only for one thread. */
class PathFinder(private val map: IoMap) {
    private val cameFrom = IntArray(map.tileCount)
    private val open = IntArray(map.tileCount)

    /** Tiles from the one after [start] to the first tile that is a goal; empty when already there, null without a way. */
    fun findPath(start: Int, isOpen: (Int) -> Boolean, isGoal: (Int) -> Boolean): List<Int>? {
        val end = search(start, isOpen, isGoal)
        return if (isGoal(end)) pathTo(end, start) else null
    }

    /** The way to the open tile with the longest way: out of a dead end. */
    fun findLongestPath(start: Int, isOpen: (Int) -> Boolean): List<Int> = pathTo(search(start, isOpen) { false }, start)

    /** Breadth-first search; returns the goal it found or the last tile it reached. */
    private fun search(start: Int, isOpen: (Int) -> Boolean, isGoal: (Int) -> Boolean): Int {
        cameFrom.fill(UNSEEN)
        cameFrom[start] = start
        open[0] = start
        var count = 1
        var next = 0
        while (next < count) {
            val index = open[next++]
            if (isGoal(index)) return index
            for (neighbour in intArrayOf(index - 1, index - map.size, index + 1, index + map.size)) {
                if (map.isBlocking(neighbour) || cameFrom[neighbour] != UNSEEN || !isOpen(neighbour)) continue
                cameFrom[neighbour] = index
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
