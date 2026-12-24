package com.lerchenflo.schneaggchatv3server.games.live.rodeo

import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import kotlin.random.Random

/** The run of a computer player: gallops like the app's horse, jumps, lassoes snails and falls some time. */
class RodeoBot(private val rider: RodeoRider, private val level: RodeoLevel, private val random: Random) {
    private var seconds = 0.0
    private var fallsAfter = random.nextInt(level.botSeconds.first, level.botSeconds.last + 1).toDouble()
    private var ridden = 0.0
    private var snails = 0
    private var jumpedAt = 0.0
    private var nextJump = JUMP_PAUSE

    val hasFallen: Boolean get() = seconds >= fallsAfter

    fun gallop(passedMillis: Long, now: Long) {
        val passed = passedMillis / 1000.0
        seconds += passed
        ridden += passed * minOf(TOP_SPEED, START_SPEED + ACCELERATION * seconds) * level.speedFactor
        if (random.chance(passed / SECONDS_PER_SNAIL)) snails++
        if (seconds >= nextJump) {
            jumpedAt = seconds
            nextJump = seconds + JUMP_PAUSE * (1 + random.nextDouble())
        }
        val score = (ridden * level.pointsFactor / UNITS_PER_POINT).toInt() + snails * POINTS_PER_SNAIL
        rider.report(RodeoFrame.Place(rider.hex, score, ridden.toInt(), height(), RodeoRider.HORSE, wounds = 0), now)
    }

    /** Every third snail. */
    val chargesEarned: Int get() = snails / 3

    /** With the ravens closer it is over earlier. */
    fun strike(strength: Int) {
        fallsAfter -= strength * SECONDS_PER_UNIT
    }

    private fun height(): Int {
        val share = (seconds - jumpedAt) / JUMP_SECONDS
        return if (jumpedAt == 0.0 || share >= 1) 0 else (4 * JUMP_HEIGHT * share * (1 - share)).toInt()
    }

    private companion object {
        /** Of the app's engine (games/presentation/schneaggrodeo/engine/RodeoDifficulty.kt). */
        const val START_SPEED = 80.0
        const val TOP_SPEED = 135.0
        const val ACCELERATION = 1.1
        const val UNITS_PER_POINT = 10
        const val POINTS_PER_SNAIL = 60

        const val SECONDS_PER_SNAIL = 5.0
        const val SECONDS_PER_UNIT = 0.6
        const val JUMP_PAUSE = 2.0
        const val JUMP_SECONDS = 0.6
        const val JUMP_HEIGHT = 12
    }
}
