package com.lerchenflo.schneaggchatv3server.games.live.racer

import kotlin.math.abs
import kotlin.random.Random

/**
 * Only on the server: where the parked trucks with a ramp on their back are (user 2026-12-31). One stands in the outer lane of the own side every 1.5 to 2.5 km, on straight
 * road, also in a race without traffic. [RacerFlow] puts them onto the road.
 */
class RacerRampTrucks(lanes: Int, hasTraffic: Boolean, private val rules: RaceRules) {

    /** With a single lane the traffic could not get around one. */
    private val isPossible = lanes > 1 || !hasTraffic
    private val isPass = rules.road.curves == RoadCurves.EXTREME
    /** Of the road, not of the traffic: that one stays the same with and without them. */
    private val random = Random(rules.road.seed)
    private var nextAt = random.nextDouble(FIRST_FROM, FIRST_TO)

    /**
     * The place of the next one up to [horizon], where the road is good for a jump and nothing is in the way ([isFree]). Null: none comes now.
     * Keywords: ramp, truck, next, place, horizon, jump, spawn
     */
    fun comeUp(horizon: Double, isFree: (place: Double) -> Boolean): Double? {
        if (!isPossible) return null
        while (nextAt <= horizon) {
            val place = nextAt
            if (isGoodRoad(place) && isFree(place)) {
                nextAt = place + random.nextDouble(NEXT_FROM, NEXT_TO)
                return place
            }
            nextAt = place + STEP
        }
        return null
    }

    /**
     * Straight enough to drive up and to land, with no hairpin, no sharp turn, no shortcut and no finish right behind it.
     * Keywords: straight, road, bend, hairpin, shortcut, finish, landing
     */
    private fun isGoodRoad(place: Double): Boolean {
        val road = rules.road
        val around = place - (if (isPass) BEFORE_ON_PASS else BEFORE)..place + if (isPass) AFTER_ON_PASS else AFTER
        if (road.finish != null && place + BEFORE_FINISH > road.finish) return false
        if (road.hairpins.any { it.from < around.endInclusive && it.to > around.start }) return false
        if (!isPass && road.nextTightBend(place, NO_TIGHT_BEND) != null) return false
        if (rules.shortcuts.all.any { it.from in around || it.to in around }) return false
        val most = if (isPass) 0.0 else GENTLEST_BEND
        return generateSequence(around.start) { it + BEND_STEP }.takeWhile { it <= around.endInclusive }.all { abs(road.bendAt(it)) <= most }
    }

    private companion object {
        /** In meters. A race of 3 km has one or two. */
        const val FIRST_FROM = 1_000.0
        const val FIRST_TO = 1_600.0
        const val NEXT_FROM = 1_500.0
        const val NEXT_TO = 2_500.0
        const val STEP = 10.0

        /** More, and most roads would have no place for one: a straight part of 350 m comes only every 4 km, on a pass never. */
        const val BEFORE = 60.0
        const val AFTER = 120.0

        /** There everybody is slower, and a jump is shorter. */
        const val BEFORE_ON_PASS = 40.0
        const val AFTER_ON_PASS = 100.0
        const val NO_TIGHT_BEND = 200.0
        const val BEFORE_FINISH = 250.0

        /** One by the radius: nobody feels it. */
        const val GENTLEST_BEND = 1 / 900.0
        const val BEND_STEP = 5.0
    }
}
