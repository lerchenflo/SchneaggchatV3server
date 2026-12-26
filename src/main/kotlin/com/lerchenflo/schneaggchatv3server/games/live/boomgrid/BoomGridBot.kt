package com.lerchenflo.schneaggchatv3server.games.live.boomgrid

import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import kotlin.random.Random

/** Knows what everybody sees: where all stand and which ring falls next. Where the others go is a guess. */
object BoomGridBot {

    fun choose(grid: BoomGrid, userId: String, random: Random): BoomChoice {
        val self = grid.players.first { it.userId == userId }
        val others = grid.players.filter { it.isAlive && it.userId != userId }
        val move = if (self.isAlive) chooseMove(grid, self, others, random) else null
        val ownTile = move ?: self.tile
        val aims = others.shuffled(random).firstOrNull()?.let { listOf(it.tile) + grid.neighbours(it.tile) }.orEmpty()
        val bomb = aims.filter { grid.canAimAt(it) && !(self.isAlive && it == ownTile) }.randomOrNull(random)
        return BoomChoice(move, bomb)
    }

    /** Null: stay. */
    private fun chooseMove(grid: BoomGrid, self: BoomPlayer, others: List<BoomPlayer>, random: Random): Int? {
        val options = grid.neighbours(self.tile) + listOfNotNull(self.tile.takeUnless { grid.mustMove })
        val falls = { tile: Int -> grid.fallsAfter && ringOf(tile, grid.size) == grid.rings }
        val safe = if (random.chance(OVERLOOKS_THE_FALL)) options else options.filterNot(falls).ifEmpty { options }
        val chosen = safe.maxBy { tile ->
            val crowd = others.count { distanceOf(it.tile, tile, grid.size) <= 1 }
            ringOf(tile, grid.size) * MIDDLE_VALUE - crowd * CROWD_COST + random.nextDouble() * WHIM
        }
        return chosen.takeIf { it != self.tile }
    }

    private const val OVERLOOKS_THE_FALL = 0.08
    private const val MIDDLE_VALUE = 0.4
    private const val CROWD_COST = 0.3
    private const val WHIM = 1.5
}
