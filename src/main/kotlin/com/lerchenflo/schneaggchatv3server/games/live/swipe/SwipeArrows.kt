package com.lerchenflo.schneaggchatv3server.games.live.swipe

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonInclude
import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import kotlin.math.pow
import kotlin.random.Random

/** The names are part of the protocol. */
enum class SwipeDirection {
    UP, DOWN, LEFT, RIGHT;

    val opposite: SwipeDirection
        get() = when (this) {
            UP -> DOWN
            DOWN -> UP
            LEFT -> RIGHT
            RIGHT -> LEFT
        }
}

/** What an arrow wants: a swipe where it points, the other way, or none. */
enum class SwipeRule { ALONG, AGAINST, DONT }

/** [turnsFrom]: the arrow first points there and has turned to [points] after half of the time; only [points] counts. */
data class SwipeArrow(val points: SwipeDirection, val rule: SwipeRule, @get:JsonInclude(JsonInclude.Include.NON_NULL) val turnsFrom: SwipeDirection? = null) {
    @get:JsonIgnore
    val wanted: SwipeDirection?
        get() = when (rule) {
            SwipeRule.ALONG -> points
            SwipeRule.AGAINST -> points.opposite
            SwipeRule.DONT -> null
        }
}

/** The swipes that are right, in order; none when all arrows say so. */
fun List<SwipeArrow>.wantedSwipes(): List<SwipeDirection> = mapNotNull { it.wanted }

/** How it gets harder from round to round, counted from 1: new rules first, less and less time all along. */
object SwipeCourse {
    private const val FIRST_MS = 2_000.0
    private const val SHORTEST_MS = 600L
    private const val FASTER = 0.93

    private const val AGAINST_FROM = 4
    private const val DONT_FROM = 8
    private const val TURNING_FROM = 11
    private const val PAIRS_FROM = 14

    private const val AGAINST_SHARE = 0.4
    private const val DONT_SHARE = 0.18
    private const val TURNING_SHARE = 0.25
    private const val PAIR_SHARE = 0.35

    /** Two arrows need more time than one. */
    private const val PAIR_FACTOR = 1.6

    fun arrows(round: Int, random: Random): List<SwipeArrow> {
        if (round < PAIRS_FROM || !random.chance(PAIR_SHARE)) return listOf(arrow(round, random, mayTurn = true))
        val pair = List(2) { arrow(round, random, mayTurn = false) }
        // One of them has to be swiped
        return if (pair.wantedSwipes().isEmpty()) listOf(pair[0], pair[1].copy(rule = SwipeRule.ALONG)) else pair
    }

    fun millis(round: Int, arrows: List<SwipeArrow>): Long =
        ((FIRST_MS * FASTER.pow(round - 1)).toLong().coerceAtLeast(SHORTEST_MS) * if (arrows.size > 1) PAIR_FACTOR else 1.0).toLong()

    private fun arrow(round: Int, random: Random, mayTurn: Boolean): SwipeArrow {
        val rule = when {
            round >= DONT_FROM && random.chance(DONT_SHARE) -> SwipeRule.DONT
            round >= AGAINST_FROM && random.chance(AGAINST_SHARE) -> SwipeRule.AGAINST
            else -> SwipeRule.ALONG
        }
        val points = SwipeDirection.entries.random(random)
        val isTurning = mayTurn && round >= TURNING_FROM && rule != SwipeRule.DONT && random.chance(TURNING_SHARE)
        return SwipeArrow(points, rule, if (isTurning) (SwipeDirection.entries - points).random(random) else null)
    }
}
