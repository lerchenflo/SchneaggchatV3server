package com.lerchenflo.schneaggchatv3server.games.live.schneaggguess

import kotlin.math.exp
import kotlin.math.roundToInt

/** The points of the single-player game; must stay the same as the app's SchneaggguessScoring.kt. */
object GuessScoring {
    const val MAX_ROUND_POINTS = 5000
    private const val PERFECT_RADIUS_METERS = 25.0
    private const val DISTANCE_DECAY = 10.0

    const val START_HEALTH = 6000
    private const val ROUNDS_WITHOUT_MULTIPLIER = 3

    fun points(distanceMeters: Double, diagonalMeters: Long): Int = when {
        distanceMeters <= PERFECT_RADIUS_METERS -> MAX_ROUND_POINTS
        diagonalMeters <= 0 -> 0
        else -> (MAX_ROUND_POINTS * exp(-DISTANCE_DECAY * distanceMeters / diagonalMeters)).toInt()
    }

    /** 1.0 in rounds 1 to 3, then half a step more per round. */
    fun multiplier(round: Int): Double = 1.0 + (round - ROUNDS_WITHOUT_MULTIPLIER).coerceAtLeast(0) * 0.5

    fun damage(bestPoints: Int, ownPoints: Int, multiplier: Double): Int = ((bestPoints - ownPoints) * multiplier).roundToInt()
}
