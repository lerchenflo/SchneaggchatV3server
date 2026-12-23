package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.ZoneMode
import kotlin.math.roundToLong

/** One shrink of the zone. [number] counts from 1. */
data class ZonePhase(val number: Int, val startAt: Long, val endAt: Long, val fromRadius: Double, val toRadius: Double)

/** When the zone shrinks and how far; known from the start of the round. */
class ZonePlan(val phases: List<ZonePhase>) {

    /** Infinite until the first shrink begins. */
    fun radiusAt(now: Long): Double {
        val phase = phases.lastOrNull { now >= it.startAt } ?: return Double.POSITIVE_INFINITY
        val share = ((now - phase.startAt).toDouble() / (phase.endAt - phase.startAt)).coerceAtMost(1.0)
        return phase.fromRadius + (phase.toRadius - phase.fromRadius) * share
    }

    /** Where the zone stops next: the end of the running or the coming shrink. */
    fun nextRadius(now: Long): Double =
        phases.firstOrNull { now < it.endAt }?.toRadius ?: phases.lastOrNull()?.toRadius ?: Double.POSITIVE_INFINITY

    companion object {
        /** Start and end in shares of the round, target radius in shares of the map radius. */
        private class Shrink(val from: Double, val to: Double, val radius: Double)

        private val SHRINK_AND_STOP = listOf(Shrink(0.08, 0.25, 0.7), Shrink(0.33, 0.5, 0.5), Shrink(0.58, 0.75, 0.3))
        private val CLOSE_COMPLETELY = SHRINK_AND_STOP + Shrink(0.83, 1.0, 0.0)

        fun create(mode: ZoneMode, mapRadius: Double, startsAt: Long, roundMillis: Long): ZonePlan {
            val shrinks = when (mode) {
                ZoneMode.SHRINK_AND_STOP -> SHRINK_AND_STOP
                ZoneMode.CLOSE_COMPLETELY -> CLOSE_COMPLETELY
                ZoneMode.OFF -> emptyList()
            }
            return ZonePlan(shrinks.mapIndexed { index, shrink ->
                ZonePhase(
                    number = index + 1,
                    startAt = startsAt + (shrink.from * roundMillis).roundToLong(),
                    endAt = startsAt + (shrink.to * roundMillis).roundToLong(),
                    fromRadius = mapRadius * (shrinks.getOrNull(index - 1)?.radius ?: 1.0),
                    toRadius = mapRadius * shrink.radius,
                )
            })
        }
    }
}
