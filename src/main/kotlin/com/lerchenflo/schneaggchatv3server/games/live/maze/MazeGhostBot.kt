package com.lerchenflo.schneaggchatv3server.games.live.maze

import kotlin.random.Random

/** Where a computer ghost goes at a tile. */
object MazeGhostBot {

    /** At this many of all crossings it goes anywhere, or all of them would come the same way. */
    private const val RANDOM_SHARE = 0.25

    /** [runnerTiles]: who can be caught now. Never turns around in a way, and never goes back into the house. */
    fun chooseDirection(ghost: MazeActor, tile: Int, runnerTiles: List<Int>, isScared: Boolean, random: Random): MazeDirection? {
        val open = MazeDirection.entries.filter { direction ->
            val next = Maze.neighbour(tile, direction, isRunner = false)
            next != null && (Maze.isHouse(tile) || !Maze.isHouse(next))
        }
        val ahead = (open - ghost.direction.opposite).ifEmpty { open }
        // Inside the house there is only the way out
        val isRandom = !Maze.isHouse(tile) && (runnerTiles.isEmpty() || ahead.size > 1 && random.nextDouble() < RANDOM_SHARE)
        if (isRandom) return ahead.randomOrNull(random)
        val distances = Maze.distancesTo(runnerTiles.ifEmpty { Maze.RUNNER_STARTS })
        val choices = if (Maze.isHouse(tile)) open else ahead
        fun distance(direction: MazeDirection): Int = distances[Maze.neighbour(tile, direction, isRunner = false)] ?: Int.MAX_VALUE
        return if (isScared && !Maze.isHouse(tile)) choices.maxByOrNull(::distance) else choices.minByOrNull(::distance)
    }
}
