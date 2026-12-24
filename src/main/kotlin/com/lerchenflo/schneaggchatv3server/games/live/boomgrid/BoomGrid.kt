package com.lerchenflo.schneaggchatv3server.games.live.boomgrid

import com.lerchenflo.schneaggchatv3server.games.live.protocol.LiveFeatures
import kotlin.math.abs
import kotlin.random.Random

/** For up to [PLAYERS_ON_SMALLEST_GRID] players, and all that apps without [LiveFeatures.BOOM_GRID_SIZE] can draw. */
const val SMALLEST_GRID = 6
const val PLAYERS_ON_SMALLEST_GRID = 8

/** About one player on five tiles. A phone can't show more tiles that are big enough to tap. */
private val BIGGER_GRIDS = listOf(10 to 7, 13 to 8, 16 to 9)
const val MOST_PLAYERS = 16

fun gridSizeFor(players: Int): Int =
    if (players <= PLAYERS_ON_SMALLEST_GRID) SMALLEST_GRID else BIGGER_GRIDS.first { (most, _) -> players <= most }.second

/** After this many turns nobody has won the round. */
const val MAX_TURNS = 20

/** After every third turn the outer ring falls, until only 2x2 or 3x3 tiles in the middle are left. */
private const val TURNS_PER_RING = 3

/** More is not needed, and with less the same corners would come every time. */
private const val START_DISTANCE = 5

/** [move] is the target tile, null: stay. [bomb] null: none. */
data class BoomChoice(val move: Int?, val bomb: Int?)

/** [outIn] is the turn this player got out in, 0: not there when the round began; [tile] is where that was. */
data class BoomPlayer(val userId: String, val tile: Int, val outIn: Int? = null) {
    val isAlive: Boolean get() = outIn == null
}

/** Somebody who didn't get to [target] bounced back: then [to] is [from]. */
data class BoomMove(val userId: String, val from: Int, val target: Int, val to: Int)

data class BoomBomb(val userId: String, val tile: Int)

/** What happened in a turn, in this order: [moves], [bombs], the ring falls. */
class BoomOutcome(
    val moves: List<BoomMove>,
    val bombs: List<BoomBomb>,
    val hitIds: List<String>,
    val ringFalls: Boolean,
    val fallenIds: List<String>,
    val leftIds: List<String>,
    /** The grid of the next turn, or what is left when the round [isOver]. */
    val next: BoomGrid,
    val isOver: Boolean,
)

/** The grid at the start of a turn. Tiles count row by row from 0. Never changes: every turn makes a new one. */
data class BoomGrid(
    val players: List<BoomPlayer>,
    /** From 1. */
    val turn: Int = 1,
    /** Outer rings that are gone. */
    val rings: Int = 0,
    /** Tiles per side. */
    val size: Int = SMALLEST_GRID,
    /** Nobody can stand still, and nobody throws at a tile somebody stands on. */
    val mustMove: Boolean = false,
) {
    private val alive: List<BoomPlayer> get() = players.filter { it.isAlive }

    val fallsAfter: Boolean get() = turn % TURNS_PER_RING == 0 && turn / TURNS_PER_RING <= (size - 2) / 2

    /** Null for a draw, and as long as nobody has won. */
    val winnerId: String? get() = alive.singleOrNull()?.userId

    fun isAllowed(userId: String, choice: BoomChoice): Boolean {
        val player = players.first { it.userId == userId }
        val canMove = choice.move == null || player.isAlive && isStanding(choice.move) && distanceOf(player.tile, choice.move, size) == 1
        return canMove && (choice.bomb == null || canAimAt(choice.bomb))
    }

    fun canAimAt(tile: Int): Boolean = isStanding(tile) && !(mustMove && alive.any { it.tile == tile })

    private fun isStanding(tile: Int): Boolean = tile in 0 until size * size && ringOf(tile, size) >= rings

    /** That still stand. */
    fun neighbours(tile: Int): List<Int> = (0 until size * size).filter { isStanding(it) && distanceOf(it, tile, size) == 1 }

    /**
     * [choices] have to be allowed; who has none stays, or is pushed to a [random] tile when everybody [mustMove].
     * [leftIds] have left the lobby: they stand still and are out afterwards.
     */
    fun reveal(choices: Map<String, BoomChoice>, leftIds: Set<String>, random: Random = Random): BoomOutcome {
        val counted = choices - leftIds
        val chosen = counted.mapNotNull { (userId, choice) -> choice.move?.let { userId to it } }.toMap()
        val standing = alive.filter { mustMove && it.userId !in chosen && it.userId !in leftIds }
        val moves = resolveMoves(alive.associate { it.userId to it.tile }, chosen + standing.associate { it.userId to neighbours(it.tile).random(random) })
        val bombs = players.mapNotNull { player -> counted[player.userId]?.bomb?.let { BoomBomb(player.userId, it) } }
        val left = alive.map { it.userId }.filter { it in leftIds }
        val hit = moves.filter { move -> move.userId !in left && bombs.any { it.tile == move.to } }.map { it.userId }

        val afterBombs = moves.filter { it.userId !in left && it.userId !in hit }
        val ringFalls = fallsAfter && afterBombs.size > 1
        val fallen = afterBombs.filter { ringFalls && ringOf(it.to, size) == rings }.map { it.userId }
        val out = left + hit + fallen
        return BoomOutcome(
            moves = moves,
            bombs = bombs,
            hitIds = hit,
            ringFalls = ringFalls,
            fallenIds = fallen,
            leftIds = left,
            next = copy(players = playersAfter(moves, out), turn = turn + 1, rings = if (ringFalls) rings + 1 else rings),
            isOver = moves.size - out.size <= 1 || turn == MAX_TURNS,
        )
    }

    private fun playersAfter(moves: List<BoomMove>, out: List<String>): List<BoomPlayer> {
        val tiles = moves.associate { it.userId to it.to }
        return players.map { player -> player.copy(tile = tiles[player.userId] ?: player.tile, outIn = if (player.userId in out) turn else player.outIn) }
    }

    /** For the place in this round: how many were out before. */
    fun pointsOf(player: BoomPlayer): Int = players.count { it.lastTurn < player.lastTurn }

    private val BoomPlayer.lastTurn: Int get() = outIn ?: Int.MAX_VALUE

    companion object {
        /** On random tiles, as far apart as the number of players allows. [missingIds] are out from the start. */
        fun start(random: Random, userIds: List<String>, missingIds: Set<String> = emptySet(), mustMove: Boolean = false): BoomGrid {
            val size = gridSizeFor(userIds.size)
            val tiles = (0 until size * size).shuffled(random)
            val spread = (START_DISTANCE downTo 1).map { distance -> tilesApart(tiles, distance, size) }.first { it.size >= userIds.size }
            return BoomGrid(userIds.zip(spread) { userId, tile -> BoomPlayer(userId, tile, outIn = 0.takeIf { userId in missingIds }) }, size = size, mustMove = mustMove)
        }

        private fun tilesApart(tiles: List<Int>, distance: Int, size: Int): List<Int> =
            tiles.fold(emptyList()) { chosen, tile -> if (chosen.all { distanceOf(it, tile, size) >= distance }) chosen + tile else chosen }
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
internal fun ringOf(tile: Int, size: Int = SMALLEST_GRID): Int {
    val (row, column) = tile / size to tile % size
    return minOf(row, size - 1 - row, column, size - 1 - column)
}

/** In steps. */
internal fun distanceOf(tile: Int, other: Int, size: Int = SMALLEST_GRID): Int = abs(tile / size - other / size) + abs(tile % size - other % size)
