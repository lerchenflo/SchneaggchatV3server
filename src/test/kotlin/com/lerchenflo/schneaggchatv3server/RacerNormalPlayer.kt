package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarValues
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.paceFor
import com.lerchenflo.schneaggchatv3server.games.live.racer.turnRateFor
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Somebody who plays now and then, for the numbers of the race: sees the car [reactionTicks] of 50 ms late, guesses where it is by now, and turns the wheel for
 * the bend it is in [misjudges] times as far as needed. Brakes for what can be seen [looksAhead] meters ahead, and dares [dares] of what the tires hold.
 */
internal class NormalPlayer(
    private val rules: RaceRules, private val values: CarValues, private val lane: Double, private val misjudges: Double = 1.0, private val looksAhead: Int = 140,
    private val dares: Double = 0.75, private val reactionTicks: Int = 9, private val fastest: Double = Double.MAX_VALUE,
) {
    private val seen = ArrayDeque<CarState>()

    fun decide(now: CarState): Controls {
        seen += now
        val old = if (seen.size > reactionTicks) seen.removeFirst() else seen.first()
        val seconds = reactionTicks * 0.05
        fun bendAt(place: Double) = rules.shortcuts.bendAt(place, old.x)
        val place = old.place + old.speed * seconds
        val turn = old.turn + (old.turnSpeed - bendAt(old.place) * old.speed) * seconds * 0.7
        val off = old.x + old.sideways * seconds * 0.7 - lane
        val pointsTo = (-off / 1.2 / maxOf(old.speed, 8.0)).coerceIn(-0.4, 0.4)
        val wanted = bendAt(place) * old.speed * misjudges + (pointsTo - turn) / 0.6
        val steer = (wanted / turnRateFor(1.0, abs(old.forward).coerceAtLeast(3.0), values)).coerceIn(-1.0, 1.0)
        val isTooFast = old.speed > fastest || (0..looksAhead step 3).any { metres ->
            val holds = paceFor(bendAt(place + metres), values, dares)
            old.speed > sqrt(holds * holds + 2 * BRAKES_WITH * metres)
        }
        return Controls(steer, hasGas = !isTooFast, hasBrake = isTooFast)
    }

    private companion object {
        const val BRAKES_WITH = 7.0
    }
}
