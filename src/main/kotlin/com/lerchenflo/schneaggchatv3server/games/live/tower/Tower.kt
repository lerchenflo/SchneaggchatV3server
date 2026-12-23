package com.lerchenflo.schneaggchatv3server.games.live.tower

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.round

/** The field is this wide, the unit of every x and width. The same numbers as in the offline Tower Stack. */
const val FIELD_WIDTH = 300.0
const val BASE_WIDTH = 80.0

/** A block this close to the one below counts as exactly on top and loses nothing. */
private const val PERFECT_DISTANCE = 3.0

/** After this many perfect blocks in a row, no matter by whom, the tower gets wider again. */
private const val PERFECTS_TO_GROW = 3
private const val GROWTH = 1.05

/** A thinner rest falls down too. */
private const val THINNEST_BLOCK = 1.0

private const val BLOCKS_PER_SPEED_UP = 5
private const val SPEED_UP = 1.1
private const val MAX_SPEED = 500.0

/** [x] is the left edge. [userId] is null for the ground block. */
data class TowerBlock(val userId: String?, val x: Double, val width: Double, val isPerfect: Boolean)

/** A bar that slides from one side of the field to the other and back. [speed] in units per second. */
data class SlidingBar(val width: Double, val speed: Double, val fromRight: Boolean) {

    /** The left edge after sliding for [millis]. */
    fun xAt(millis: Long): Double {
        val travel = FIELD_WIDTH - width
        val distance = (speed * millis / 1000) % (2 * travel)
        val fromStart = if (distance <= travel) distance else 2 * travel - distance
        return toHundredths(if (fromRight) travel - fromStart else fromStart)
    }
}

/** The tower everybody builds together. Never changes: every block makes a new one. */
data class Tower(
    /** Units per second of the first bar. */
    val startSpeed: Double,
    /** From the ground up. */
    val blocks: List<TowerBlock> = listOf(TowerBlock(null, (FIELD_WIDTH - BASE_WIDTH) / 2, BASE_WIDTH, isPerfect = false)),
    private val perfectStreak: Int = 0,
) {
    /** Without the ground block. */
    val height: Int get() = blocks.size - 1

    val nextBar: SlidingBar
        get() = SlidingBar(
            width = blocks.last().width,
            speed = toHundredths((startSpeed * SPEED_UP.pow(height / BLOCKS_PER_SPEED_UP)).coerceAtMost(MAX_SPEED)),
            fromRight = height % 2 == 1,
        )

    /** The next bar comes down at [x]; what hangs over is cut off. Null: it missed and the tower falls. */
    fun place(userId: String, x: Double): Tower? {
        val top = blocks.last()
        val isPerfect = abs(x - top.x) <= PERFECT_DISTANCE
        val streak = if (isPerfect) perfectStreak + 1 else 0
        val block = when {
            !isPerfect -> cutOff(userId, x, top) ?: return null
            streak == PERFECTS_TO_GROW -> grown(userId, top)
            else -> top.copy(userId = userId, isPerfect = true)
        }
        return copy(blocks = blocks + block, perfectStreak = streak % PERFECTS_TO_GROW)
    }

    private fun cutOff(userId: String, x: Double, top: TowerBlock): TowerBlock? {
        val width = toHundredths(top.width - abs(x - top.x))
        return if (width < THINNEST_BLOCK) null else TowerBlock(userId, maxOf(x, top.x), width, isPerfect = false)
    }

    private fun grown(userId: String, top: TowerBlock): TowerBlock {
        val width = toHundredths((top.width * GROWTH).coerceAtMost(BASE_WIDTH))
        val x = toHundredths((top.x - (width - top.width) / 2).coerceIn(0.0, FIELD_WIDTH - width))
        return TowerBlock(userId, x, width, isPerfect = true)
    }
}

/** What goes over the line is exactly what the server counts with. */
private fun toHundredths(value: Double): Double = round(value * 100) / 100
