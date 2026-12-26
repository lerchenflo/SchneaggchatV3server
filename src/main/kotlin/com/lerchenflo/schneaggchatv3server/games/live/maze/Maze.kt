package com.lerchenflo.schneaggchatv3server.games.live.maze

import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import kotlin.math.abs
import kotlin.math.roundToInt

enum class MazeDirection(val row: Int, val column: Int) {
    UP(-1, 0), DOWN(1, 0), LEFT(0, -1), RIGHT(0, 1);

    val opposite: MazeDirection
        get() = when (this) {
            UP -> DOWN
            DOWN -> UP
            LEFT -> RIGHT
            RIGHT -> LEFT
        }
}

/** The one maze: walls, starts and ways. A tile is row * [COLUMNS] + column. What is eaten is in [MazeRound]. */
object Maze {
    const val COLUMNS = 19
    const val ROWS = 21
    const val WALL = '#'
    const val DOT = '.'
    const val BIG_DOT = 'o'
    const val EMPTY = ' '
    const val DOOR = '='

    /** The row in the middle goes out on one side and in again on the other. */
    val LAYOUT: List<String> = """
        ###################
        #...#.........#...#
        #.#.#.###.###.#.#.#
        #o#...#.....#...#o#
        #.#####.#.#.#####.#
        #.......#.#.......#
        ###.#.###.###.#.###
        #...#.........#...#
        #.#.#.###=###.#.#.#
        _.#.#.#_____#.#.#._
        #.#.#.#######.#.#.#
        #.#.............#.#
        #.#####.#.#.#####.#
        #.....#.#.#.#.....#
        ###.#.#.#.#.#.#.###
        #...#.#.._..#.#...#
        #.#.#.#.###.#.#.#.#
        #o#...#.....#...#o#
        #.#.#.###.###.#.#.#
        #...#_......._#...#
        ###################
    """.trimIndent().replace('_', EMPTY).lines()

    /** One for each of up to three runners. */
    val RUNNER_STARTS: List<Int> = listOf(tileAt(15, 9), tileAt(19, 5), tileAt(19, 13))

    /** Where ghosts start and come back. The first one is below the door. */
    val HOUSE: List<Int> = listOf(9, 8, 10, 7, 11).map { tileAt(9, it) }

    private val DOOR_TILE: Int = LAYOUT.joinToString("").indexOf(DOOR)
    private val HOUSE_TILES: Set<Int> = HOUSE.toSet() + DOOR_TILE

    fun tileAt(row: Int, column: Int): Int = row * COLUMNS + column

    fun spotOf(tile: Int) = Spot((tile % COLUMNS).toDouble(), (tile / COLUMNS).toDouble())

    /** The one its middle is on. */
    fun tileOf(spot: Spot): Int = tileAt(spot.y.roundToInt(), spot.x.roundToInt().mod(COLUMNS))

    fun charAt(tile: Int): Char = LAYOUT[tile / COLUMNS][tile % COLUMNS]

    fun isHouse(tile: Int): Boolean = tile in HOUSE_TILES

    /** Null: a wall, or the house for a runner. */
    fun neighbour(tile: Int, direction: MazeDirection, isRunner: Boolean): Int? {
        val row = tile / COLUMNS + direction.row
        val column = (tile % COLUMNS + direction.column).mod(COLUMNS)
        val next = tileAt(row, column)
        return next.takeUnless { charAt(it) == WALL || isRunner && isHouse(it) }
    }

    /** Out on one side and in on the other. */
    fun isWrap(from: Int, to: Int): Boolean = from / COLUMNS == to / COLUMNS && abs(from - to) == COLUMNS - 1

    /** Steps from every tile to the nearest of [targets], on the ways of the ghosts. */
    fun distancesTo(targets: Collection<Int>): Map<Int, Int> {
        val distances = targets.associateWithTo(HashMap()) { 0 }
        val waiting = ArrayDeque(targets)
        while (waiting.isNotEmpty()) {
            val tile = waiting.removeFirst()
            MazeDirection.entries.mapNotNull { neighbour(tile, it, isRunner = false) }.filter { it !in distances }.forEach {
                distances[it] = distances.getValue(tile) + 1
                waiting += it
            }
        }
        return distances
    }
}
