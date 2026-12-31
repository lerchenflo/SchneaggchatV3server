package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.MOST_LANES
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.carOf
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The rules of a drift in the shared files: how it starts, who holds it, and how it ends (docs/live-racer-frames.md). */
class RacerDriftTest {
    private val estate = carOf(2)
    private val pull = Controls(steer = 1.0, hasGas = true, hasHandbrake = true)
    /** Less than that is a wider circle, which ends at the rail (user 2026-12-30: less sideways). */
    private val hold = Controls(steer = 1.0, hasGas = true)

    private fun car(kmh: Double = 60.0, hasDrift: Boolean = true, x: Double = 0.0) =
        RacerCar(CarState(x, 100.0, kmh * KMH, 0.0), estate, rules = RaceRules(lanes = MOST_LANES, hasDrift = hasDrift))

    /** Drives on for so many [millis], and what the car was like after every step of 50. */
    private fun RacerCar.drive(controls: Controls, millis: Int): List<CarState> {
        this.controls = controls
        return (1..millis / 50).map {
            advance(time + 50, emptyList())
            state
        }
    }

    @Test
    fun `the e-brake with the wheel turned starts a drift to that side, a straight wheel only brakes`() {
        assertEquals(1, car().drive(pull, 200).last().drift)
        assertEquals(-1, car().drive(pull.copy(steer = -1.0), 200).last().drift)
        val straight = car().drive(pull.copy(steer = 0.0), 500)
        assertTrue(straight.none { it.isDrifting } && straight.last().speed < 60 * KMH)
        assertTrue(car(kmh = 10.0).drive(pull, 200).none { it.isDrifting }, "too slow")
    }

    @Test
    fun `without the setting the e-brake does nothing`() {
        assertEquals(car(hasDrift = false).drive(pull.copy(hasHandbrake = false), 1_000), car(hasDrift = false).drive(pull, 1_000))
    }

    @Test
    fun `gas holds a drift, without it the drift ends and the car does not spin`() {
        // The circle is about 13 m wide, from the middle of the road it would touch the rail, and that turns the car faster
        val car = car(kmh = 40.0, x = -6.0)
        car.drive(pull, 300)
        val held = car.drive(hold, 5_000)
        assertTrue(held.all { it.isDrifting && !it.isSliding }, "in circles for as long as somebody likes")
        assertTrue(held.all { abs(it.turnSpeed) < 4 && hypot(it.speed, it.sideways) <= estate.topSpeed })
        val rolling = car.drive(Controls(), 3_000)
        assertFalse(rolling.last().isDrifting)
        assertTrue(rolling.takeLast(10).none { it.isSliding })
    }

    @Test
    fun `a hit that turns the car ends the drift, a push to the side does not`() {
        fun drifting() = car(kmh = 40.0).also { it.drive(pull, 300) }
        assertTrue(drifting().also { it.pushed(1.0, 0.0) }.state.isDrifting)
        assertFalse(drifting().also { it.pushed(1.0, 0.0, turning = 3.0) }.state.isDrifting)
    }

    @Test
    fun `an own drift is no protection against a head-on crash`() {
        val drifting = CarState(0.0, 0.0, 20.0, 0.0, turn = 0.8, drift = 1)
        assertFalse(drifting.isThrownAround)
        assertTrue(drifting.copy(drift = 0).isThrownAround)
    }
}
