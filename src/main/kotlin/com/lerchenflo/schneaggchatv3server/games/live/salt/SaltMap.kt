package com.lerchenflo.schneaggchatv3server.games.live.salt

import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import kotlin.math.roundToInt

/**
 * The farm: the garden with the bell in the middle, above it kitchen, cheese cellar and barn, below it
 * post office, hot tub and attic. `V` and `W` are vents, each leads to those with the same sign. A tile is row * [COLUMNS] + column.
 */
object SaltMap {
    const val COLUMNS = 27
    const val WALL = '#'

    val LAYOUT: List<String> = """
        ###########################
        #       #W        #       #
        # 1 ##  #  ## ##  #  ## 3 #
        #   ##     ## ##     ##   #
        #       #    2    #       #
        # ##    #  ## ##  #    ## #
        # ##    #  ## ##  #    ## #
        #      V#         #V      #
        #### ######## ######## ####
        #                        W#
        #  ##   ##       ##   ##  #
        #  ##   #  SSSSS  #   ##  #
        #          S   S          #
        # 7 ##     S B S     ## 8 #
        #          S   S          #
        #  ##   #  SSSSS  #   ##  #
        #  ##   ##       ##   ##  #
        #V                        #
        #### ######## ######## ####
        #      W#         #W      #
        # ##    #  ## ##  #    ## #
        # ##    #  ## ##  #    ## #
        #       #    5    #       #
        #   ##     ## ##     ##   #
        # 4 ##  #  ## ##  #  ## 6 #
        #       #        V#       #
        ###########################
    """.trimIndent().lines()

    private val TILES: String = LAYOUT.joinToString("")

    /** Number of a station to its tile. */
    val STATIONS: Map<Int, Int> = TILES.indices.filter { TILES[it].isDigit() }.associateBy { TILES[it].digitToInt() }
    val BELL: Int = TILES.indexOf('B')
    private val VENT_SIGNS = setOf('V', 'W')

    /** Tile of a vent to all vents of its group. */
    val VENTS: Map<Int, List<Int>> = TILES.indices.filter { TILES[it] in VENT_SIGNS }.groupBy(TILES::get).values.flatMap { group -> group.map { it to group } }.toMap()
    val LAYOUT_WITHOUT_VENTS: List<String> = LAYOUT.map { row -> row.map { if (it in VENT_SIGNS) ' ' else it }.joinToString("") }
    val STARTS: List<Int> = TILES.indices.filter { TILES[it] == 'S' }

    fun isWall(tile: Int): Boolean = TILES[tile] == WALL

    fun tileAt(row: Int, column: Int): Int = row * COLUMNS + column

    fun spotOf(tile: Int) = Spot((tile % COLUMNS).toDouble(), (tile / COLUMNS).toDouble())

    /** The one the middle is on. */
    fun tileOf(spot: Spot): Int = tileAt(spot.y.roundToInt(), spot.x.roundToInt())

    /** Within the walls that are all around. */
    fun contains(spot: Spot): Boolean = spot.x in 1.0..COLUMNS - 2.0 && spot.y in 1.0..LAYOUT.size - 2.0
}
