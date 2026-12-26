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

    /** The ones that begin between the last [horizon] and this one. */
    fun comeUp(horizon: Double): List<Jam> {
        if (every == null) return emptyList()
        return listOf(false, true).mapNotNull { isOncoming ->
            val from = nextFrom.getOrPut(isOncoming) { FIRST_AT + distance(isOncoming) * random.nextDouble(0.0, 0.7) }
            if (horizon < from) return@mapNotNull null
            nextFrom[isOncoming] = from + distance(isOncoming) * random.nextDouble(0.75, 1.25)
            Jam(isOncoming, horizon, horizon + random.nextDouble(SHORTEST, LONGEST), random.nextDouble(SLOWEST_KMH, FASTEST_KMH) * KMH)
                .also { newest[isOncoming] = it }
        }
    }

    fun at(isOncoming: Boolean, place: Double): Jam? = newest[isOncoming]?.takeIf { place in it.from..it.to }

    private fun distance(isOncoming: Boolean): Double = checkNotNull(every) * if (isOncoming) ONCOMING_RARER else 1.0

    companion object {
        /** Not before everybody has got going. */
        private const val FIRST_AT = 1_300.0
        private const val SHORTEST = 200.0
        private const val LONGEST = 450.0
        private const val SLOWEST_KMH = 4.0
        private const val FASTEST_KMH = 18.0
        private const val ONCOMING_RARER = 1.4

        /** The emergency lane is between the lane next to the middle of the road and the one beside it. */
        const val EMERGENCY_LANE_X = LANE_WIDTH
        private const val EMERGENCY_LANE_WIDTH = 3.35
        private const val WIDEST = 2.5
        private const val GAP_BESIDE = 0.3

        /** Meters beside the middle of [lane], so that the emergency lane is open. */
        fun asideIn(lane: Int, kind: VehicleKind): Double {
            val right = EMERGENCY_LANE_X + EMERGENCY_LANE_WIDTH / 2
            val x = when (lane) {
                0 -> EMERGENCY_LANE_X - EMERGENCY_LANE_WIDTH / 2 - kind.width / 2
                1 -> right + kind.width / 2
                else -> right + WIDEST + GAP_BESIDE + kind.width / 2
            }
            return round((x - laneX(lane)) * 100) / 100
        }
    }
}
