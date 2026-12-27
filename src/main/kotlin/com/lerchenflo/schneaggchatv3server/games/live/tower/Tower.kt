package com.lerchenflo.schneaggchatv3server.games.live.tower

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.round

/** Both sides of the square field, the unit of every position and size. */
const val FIELD_SIZE = 300.0
const val BASE_SIZE = 80.0

/** A block this close to the one below counts as exactly on top and loses nothing. */
private const val PERFECT_DISTANCE = 3.0

/** After this many perfect blocks in a row, no matter by whom, the tower grows again on the axis of the third one. */
private const val PERFECTS_TO_GROW = 3
private const val GROWTH = 1.05

/** A thinner rest falls down too. */
private const val THINNEST_BLOCK = 1.0

private const val BLOCKS_PER_SPEED_UP = 5
private const val SPEED_UP = 1.1
private const val MAX_SPEED = 500.0

/** The directions bars come from in turn. The names go over the line. */
enum class Axis { X, Z }

/** [x] and [z] are the lower edges, [width] goes along x and [depth] along z. [userId] is null for the ground block. */
data class TowerBlock(val userId: String?, val x: Double, val z: Double, val width: Double, val depth: Double, val isPerfect: Boolean) {

    fun startOn(axis: Axis): Double = if (axis == Axis.X) x else z

    fun sizeOn(axis: Axis): Double = if (axis == Axis.X) width else depth

    /** Another place and size on [axis], the same on the other one. */
    fun with(axis: Axis, start: Double, size: Double): TowerBlock = if (axis == Axis.X) copy(x = start, width = size) else copy(z = start, depth = size)
}

/** A bar that slides along its [axis] from one side of the field to the other and back. [speed] in units per second. */
data class SlidingBar(val axis: Axis, val width: Double, val depth: Double, val speed: Double, val fromEnd: Boolean) {

    /** The lower edge on the [axis] after sliding for [millis]. */
    fun positionAt(millis: Long): Double {
        val travel = FIELD_SIZE - if (axis == Axis.X) width else depth
        val distance = (speed * millis / 1000) % (2 * travel)
        val fromStart = if (distance <= travel) distance else 2 * travel - distance
        return toHundredths(if (fromEnd) travel - fromStart else fromStart)
    }
}

/** The tower everybody builds together. Never changes: every block makes a new one. */
data class Tower(
    /** Units per second of the first bar. */
    val startSpeed: Double,
    /** From the ground up. */
    val blocks: List<TowerBlock> = listOf(TowerBlock(null, BASE_START, BASE_START, BASE_SIZE, BASE_SIZE, isPerfect = false)),
    private val perfectStreak: Int = 0,
) {
    /** Without the ground block. */
    val height: Int get() = blocks.size - 1

    /** Every second bar comes along the other axis, and every two bars the side they start from changes. */
    val nextBar: SlidingBar
        get() = SlidingBar(
            axis = if (height % 2 == 0) Axis.X else Axis.Z,
            width = blocks.last().width,
            depth = blocks.last().depth,
            speed = toHundredths((startSpeed * SPEED_UP.pow(height / BLOCKS_PER_SPEED_UP)).coerceAtMost(MAX_SPEED)),
            fromEnd = height / 2 % 2 == 1,
        )

    /** The next bar comes down at [position] on its axis; what hangs over there is cut off. Null: it missed and the tower falls. */
    fun place(userId: String, position: Double): Tower? {
        val top = blocks.last()
        val axis = nextBar.axis
        val isPerfect = abs(position - top.startOn(axis)) <= PERFECT_DISTANCE
        val streak = if (isPerfect) perfectStreak + 1 else 0
        val block = when {
            !isPerfect -> cutOff(top, axis, position) ?: return null
            streak == PERFECTS_TO_GROW -> grown(top, axis)
            else -> top
        }
        return copy(blocks = blocks + block.copy(userId = userId, isPerfect = isPerfect), perfectStreak = streak % PERFECTS_TO_GROW)
    }

    private fun cutOff(top: TowerBlock, axis: Axis, position: Double): TowerBlock? {
        val start = top.startOn(axis)
        val size = toHundredths(top.sizeOn(axis) - abs(position - start))
        return if (size < THINNEST_BLOCK) null else top.with(axis, maxOf(position, start), size)
    }

    private fun grown(top: TowerBlock, axis: Axis): TowerBlock {
        val before = top.sizeOn(axis)
        val size = toHundredths((before * GROWTH).coerceAtMost(BASE_SIZE))
        val start = toHundredths((top.startOn(axis) - (size - before) / 2).coerceIn(0.0, FIELD_SIZE - size))
        return top.with(axis, start, size)
    }

    private companion object {
        const val BASE_START = (FIELD_SIZE - BASE_SIZE) / 2
    }
}

/** What goes over the line is exactly what the server counts with. */
private fun toHundredths(value: Double): Double = round(value * 100) / 100
