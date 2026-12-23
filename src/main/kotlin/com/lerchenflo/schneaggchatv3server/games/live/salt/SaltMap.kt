package com.lerchenflo.schneaggchatv3server.games.live.salt

import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeDirection

/**
 * The farm: the garden with the bell in the middle, above it kitchen, cheese cellar and barn, below it
 * post office, hot tub and attic. A tile is row * [COLUMNS] + column.
 */
object SaltMap {
    const val COLUMNS = 27
    const val WALL = '#'

    val LAYOUT: List<String> = """
        ###########################
        #       #         #       #
        # 1 ##  #  ## ##  #  ## 3 #
        #   ##     ## ##     ##   #
        #       #    2    #       #
        # ##    #  ## ##  #    ## #
        # ##    #  ## ##  #    ## #
        #       #         #       #
        #### ######## ######## ####
        #                         #
        #  ##   ##       ##   ##  #
        #  ##   #  SSSSS  #   ##  #
        #          S   S          #
        # 7 ##     S B S     ## 8 #
        #          S   S          #
        #  ##   #  SSSSS  #   ##  #
        #  ##   ##       ##   ##  #
        #                         #
        #### ######## ######## ####
        #       #         #       #
        # ##    #  ## ##  #    ## #
        # ##    #  ## ##  #    ## #
        #       #    5    #       #
        #   ##     ## ##     ##   #
        # 4 ##  #  ## ##  #  ## 6 #
        #       #         #       #
        ###########################
    """.trimIndent().lines()

    private val TILES: String = LAYOUT.joinToString("")

    /** Number of a station to its tile. */
    val STATIONS: Map<Int, Int> = TILES.indices.filter { TILES[it].isDigit() }.associateBy { TILES[it].digitToInt() }
    val BELL: Int = TILES.indexOf('B')
    val STARTS: List<Int> = TILES.indices.filter { TILES[it] == 'S' }

    fun isWall(tile: Int): Boolean = TILES[tile] == WALL

    /** Null: a wall. There are walls all around, so nobody gets out. */
    fun neighbour(tile: Int, direction: MazeDirection): Int? = (tile + direction.row * COLUMNS + direction.column).takeUnless(::isWall)
}
