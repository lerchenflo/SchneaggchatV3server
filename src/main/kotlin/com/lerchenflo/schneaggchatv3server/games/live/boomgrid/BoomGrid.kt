package com.lerchenflo.schneaggchatv3server.games.live.boomgrid

import kotlin.math.abs
import kotlin.random.Random

const val GRID_SIZE = 6
const val TILES = GRID_SIZE * GRID_SIZE

/** After this many rounds nobody has won. */
const val MAX_ROUNDS = 20

/** The outer ring falls after these rounds; the 2x2 tiles in the middle stay. */
private val FALL_ROUNDS = setOf(3, 6)

/** More is not needed, and with less the same corners would come every time. */
private const val START_DISTANCE = 5

/** [move] is the target tile, null: stay. [bomb] null: none. */
data class BoomChoice(val move: Int?, val bomb: Int?)

/** [outIn] is the round this player got out in; [tile] is where that was. */
data class BoomPlayer(val userId: String, val tile: Int, val outIn: Int? = null) {
    val isAlive: Boolean get() = outIn == null
}

/** Somebody who didn't get to [target] bounced back: then [to] is [from]. */
data class BoomMove(val userId: String, val from: Int, val target: Int, val to: Int)

data class BoomBomb(val userId: String, val tile: Int)

/** What happened in a round, in this order: [moves], [bombs], the ring falls. */
class BoomOutcome(
    val moves: List<BoomMove>,
    val bombs: List<BoomBomb>,
    val hitIds: List<String>,
    val ringFalls: Boolean,
    val fallenIds: List<String>,
    val leftIds: List<String>,
    /** The grid of the next round, or what is left when it [isOver]. */
    val next: BoomGrid,
    val isOver: Boolean,
)

/** The grid at the start of a round. Tiles count row by row from 0. Never changes: every round makes a new one. */
data class BoomGrid(
    val players: List<BoomPlayer>,
    /** From 1. */
    val round: Int = 1,
    /** Outer rings that are gone. */
    val rings: Int = 0,
) {
    private val alive: List<BoomPlayer> get() = players.filter { it.isAlive }

    val fallsAfter: Boolean get() = round in FALL_ROUNDS

    /** Null for a draw, and as long as nobody has won. */
    val winnerId: String? get() = alive.singleOrNull()?.userId

    fun isAllowed(userId: String, choice: BoomChoice): Boolean {
        val player = players.first { it.userId == userId }
        val canMove = choice.move == null || player.isAlive && isStanding(choice.move) && areNeighbours(player.tile, choice.move)
        return canMove && (choice.bomb == null || isStanding(choice.bomb))
    }

    private fun isStanding(tile: Int): Boolean = tile in 0 until TILES && ringOf(tile) >= rings

    /** [choices] have to be allowed; who has none stays. [leftIds] have left the lobby: they stand still and are out afterwards. */
    fun reveal(choices: Map<String, BoomChoice>, leftIds: Set<String>): BoomOutcome {
        val counted = choices - leftIds
        val moves = resolveMoves(alive.associate { it.userId to it.tile }, counted.mapNotNull { (userId, choice) -> choice.move?.let { userId to it } }.toMap())
        val bombs = players.mapNotNull { player -> counted[player.userId]?.bomb?.let { BoomBomb(player.userId, it) } }
        val left = alive.map { it.userId }.filter { it in leftIds }
        val hit = moves.filter { move -> move.userId !in left && bombs.any { it.tile == move.to } }.map { it.userId }

        val afterBombs = moves.filter { it.userId !in left && it.userId !in hit }
        val ringFalls = fallsAfter && afterBombs.size > 1
        val fallen = afterBombs.filter { ringFalls && ringOf(it.to) == rings }.map { it.userId }
        val out = left + hit + fallen
        return BoomOutcome(
            moves = moves,
            bombs = bombs,
            hitIds = hit,
            ringFalls = ringFalls,
            fallenIds = fallen,
            leftIds = left,
            next = BoomGrid(playersAfter(moves, out), round + 1, if (ringFalls) rings + 1 else rings),
            isOver = moves.size - out.size <= 1 || round == MAX_ROUNDS,
        )
    }

    private fun playersAfter(moves: List<BoomMove>, out: List<String>): List<BoomPlayer> {
        val tiles = moves.associate { it.userId to it.to }
        return players.map { player -> player.copy(tile = tiles[player.userId] ?: player.tile, outIn = if (player.userId in out) round else player.outIn) }
    }

    companion object {
        /** On random tiles, as far apart as the number of players allows. */
        fun start(random: Random, userIds: List<String>): BoomGrid {
            val tiles = (0 until TILES).shuffled(random)
            val spread = (START_DISTANCE downTo 1).map { distance -> tilesApart(tiles, distance) }.first { it.size >= userIds.size }
            return BoomGrid(userIds.zip(spread, ::BoomPlayer))
        }

        private fun tilesApart(tiles: List<Int>, distance: Int): List<Int> =
            tiles.fold(emptyList()) { chosen, tile -> if (chosen.all { distanceOf(it, tile) >= distance }) chosen + tile else chosen }
    }
}

/**
 * Everybody moves at the same time. Who would share a tile or swap tiles with somebody goes back, which can
 * be in the way of the next one, so this repeats until nobody has to go back any more.
 */
internal fun resolveMoves(from: Map<String, Int>, targets: Map<String, Int>): List<BoomMove> {
    var to = from + targets
    while (true) {
        val bounced = to.keys.filter { it.isBlocked(from, to) }
        if (bounced.isEmpty()) break
        to = to + bounced.associateWith(from::getValue)
    }
    return from.map { (userId, tile) -> BoomMove(userId, tile, targets[userId] ?: tile, to.getValue(userId)) }
}

private fun String.isBlocked(from: Map<String, Int>, to: Map<String, Int>): Boolean {
    val (start, target) = from.getValue(this) to to.getValue(this)
    if (start == target) return false
    return to.any { (other, tile) -> other != this && (tile == target || from[other] == target && tile == start) }
}

/** 0 is the outer one. */
internal fun ringOf(tile: Int): Int {
    val (row, column) = tile / GRID_SIZE to tile % GRID_SIZE
    return minOf(minOf(row, GRID_SIZE - 1 - row), minOf(column, GRID_SIZE - 1 - column))
}

private fun areNeighbours(tile: Int, other: Int): Boolean = distanceOf(tile, other) == 1

/** In steps. */
internal fun distanceOf(tile: Int, other: Int): Int = abs(tile / GRID_SIZE - other / GRID_SIZE) + abs(tile % GRID_SIZE - other % GRID_SIZE)
