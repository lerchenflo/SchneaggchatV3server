package com.lerchenflo.schneaggchatv3server.games.live.racer

import kotlin.math.round
import kotlin.random.Random

/** Where a traffic jam stood when it came into sight. [from] is the end a driver reaches first. */
class Jam(val isOncoming: Boolean, val from: Double, val to: Double, val speed: Double)

/** Stands in a jam or comes up to one, with the emergency lane open beside it. */
val Vehicle.isQueued: Boolean get() = aside != null && kind != VehicleKind.WRECK

/** Only on the server: where the traffic jams are. [every]: meters from one to the next on the own side, null for none. */
class RacerJams(private val every: Double?, private val random: Random) {

    private val nextFrom = HashMap<Boolean, Double>()
    private val newest = HashMap<Boolean, Jam>()

    /**
     * The ones that begin between the last [horizon] and this one. [isHeld]: none on the own side for now, it comes later instead.
     * Keywords: jam, next, begin, horizon, held, delay
     */
    fun comeUp(horizon: Double, isHeld: Boolean = false): List<Jam> {
        if (every == null) return emptyList()
        return listOf(false, true).mapNotNull { isOncoming ->
            val from = nextFrom.getOrPut(isOncoming) { FIRST_AT + distance(isOncoming) * random.nextDouble(0.0, 0.7) }
            if (horizon < from || isHeld && !isOncoming) return@mapNotNull null
            nextFrom[isOncoming] = (if (horizon - from > HELD_FROM) horizon else from) + distance(isOncoming) * random.nextDouble(0.75, 1.25)
            Jam(isOncoming, horizon, horizon + random.nextDouble(SHORTEST, LONGEST), random.nextDouble(SLOWEST_KMH, FASTEST_KMH) * KMH)
                .also { newest[isOncoming] = it }
        }
    }

    /**
     * Where the newest jam of the own side ended when it came into sight. It has only gone on from there.
     * Keywords: jam, end, newest, own side, place
     */
    val lastEnd: Double get() = newest[false]?.to ?: Double.NEGATIVE_INFINITY

    fun at(isOncoming: Boolean, place: Double): Jam? = newest[isOncoming]?.takeIf { place in it.from..it.to }

    private fun distance(isOncoming: Boolean): Double = checkNotNull(every) * if (isOncoming) ONCOMING_RARER else 1.0

    companion object {
        /** Not before everybody has got going. */
        private const val FIRST_AT = 1_300.0
        /** Behind its time by more than this, a jam was held, and the next one keeps its distance to it. */
        private const val HELD_FROM = 50.0
        private const val SHORTEST = 200.0
        private const val LONGEST = 450.0
        /** Above the lowest speed of the drivers, so that one can stay behind it. */
        private const val SLOWEST_KMH = 21.0
        private const val FASTEST_KMH = 30.0
        private const val ONCOMING_RARER = 1.4
        private const val JAM_SPEED = 40 * KMH
        private const val JAM_SPEED_ON_PASS = 31 * KMH

        /** Whoever makes room and is slower than this is in a jam. On a pass all of them are slow. */
        fun fastestInJam(isPass: Boolean): Double = if (isPass) JAM_SPEED_ON_PASS else JAM_SPEED

        /**
         * The emergency lane is between the lane next to the middle of the road and the one beside it. With a single lane everybody
         * pulls over to the shoulder, and it is between them and the middle of the road.
         */
        fun emergencyLaneX(lanes: Int): Double = if (lanes == 1) SINGLE_EMERGENCY_LANE_X else LANE_WIDTH
        private const val SINGLE_EMERGENCY_LANE_X = 1.15
        private const val TO_RAIL = 0.1
        private const val EMERGENCY_LANE_WIDTH = 3.35
        private const val WIDEST = 2.5
        private const val GAP_BESIDE = 0.3

        /** Meters beside the middle of [lane], so that the emergency lane is open. */
        fun asideIn(lane: Int, kind: VehicleKind, lanes: Int): Double {
            val right = LANE_WIDTH + EMERGENCY_LANE_WIDTH / 2
            val x = when {
                lanes == 1 -> railX(lanes) - TO_RAIL - kind.width / 2
                lane == 0 -> LANE_WIDTH - EMERGENCY_LANE_WIDTH / 2 - kind.width / 2
                else -> right + (lane - 1) * (WIDEST + GAP_BESIDE) + kind.width / 2
            }
            return round((x - laneX(lane)) * 100) / 100
        }
    }
}
