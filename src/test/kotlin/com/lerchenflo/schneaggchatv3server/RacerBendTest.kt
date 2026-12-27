package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.CARS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CAR_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarValues
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.LeaningCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerBot
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerBotLevel
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCharacter
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerSkill
import com.lerchenflo.schneaggchatv3server.games.live.racer.RoadCurves
import com.lerchenflo.schneaggchatv3server.games.live.racer.START_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.TightBend
import com.lerchenflo.schneaggchatv3server.games.live.racer.carOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.laneX
import com.lerchenflo.schneaggchatv3server.games.live.racer.leanOnEachOther
import com.lerchenflo.schneaggchatv3server.games.live.racer.outwardsIn
import com.lerchenflo.schneaggchatv3server.games.live.racer.sidewaysFor
import com.lerchenflo.schneaggchatv3server.games.live.racer.speedAfter
import com.lerchenflo.schneaggchatv3server.games.live.racer.steeredAfter
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.sign
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What bends and hills do to a car (docs/street-race-slide-plan.md). The numbers have to fit people, not computer drivers. */
class RacerBendTest {

    private companion object {
        const val FINISH = 5_000.0
        const val ROADS = 60
        const val REACTION_TICKS = 9
    }

    private val curvy = listOf(RoadCurves.NORMAL, RoadCurves.STRONG)

    private class Trip(val seconds: Double, val tight: Int, val bendsWithRail: Int, val railHits: Int, val farthest: Double)

    /** Alone on the road, to the finish. [controls] is asked every 50 ms. */
    private fun drive(road: RacerRoad, values: CarValues, controls: (Long, CarState) -> Controls): Trip {
        val car = RacerCar(CarState(laneX(1), 0.0, START_SPEED, 0.0), values, rules = RaceRules(road = road))
        val tight = generateSequence(road.nextTightBend(0.0, FINISH)) { road.nextTightBend(it.to, FINISH) }.toList()
        val railAt = mutableListOf<Double>()
        var farthest = 0.0
        while (car.state.place < FINISH) {
            car.controls = controls(car.time, car.state)
            if (car.advance(car.time + 50, emptyList()).hits.any { it.kind == HitKind.RAIL }) railAt += car.state.place
            farthest = maxOf(farthest, abs(car.state.x - laneX(1)))
        }
        return Trip(car.time / 1000.0, tight.size, tight.count { bend -> railAt.any { it in bend.from..bend.to + 60 } }, railAt.size, farthest)
    }

    /**
     * Sees the car 0.45 s late. Turns the wheel for the bend it is in as far as seems right, [misjudges] times what is needed, corrects that by where the car
     * goes, and brakes for the sign of a tight bend, [brakesAt] meters before it.
     */
    private fun normalPlayer(road: RacerRoad, values: CarValues, brakesAt: Double, misjudges: Double): (Long, CarState) -> Controls {
        val seen = ArrayDeque<CarState>()
        return { _, now ->
            seen += now
            val state = if (seen.size > REACTION_TICKS) seen.removeFirst() else seen.first()
            val off = state.x + state.sideways * 0.3 - laneX(1)
            val ahead: TightBend? = road.nextTightBend(state.place, brakesAt)
            val isTooFast = ahead != null && state.speed > 185 * KMH || abs(off) > 2.5 && abs(road.bendAt(state.place)) > 0.003
            // The road can be seen ahead, so the bend itself comes only a little late
            val forBend = -outwardsIn(road.bendAt(now.place - now.speed * 0.15), now.speed) / sidewaysFor(1.0, now.speed, values) * misjudges
            Controls((forBend - off * 0.25).coerceIn(-1.0, 1.0), hasGas = !isTooFast, hasBrake = isTooFast)
        }
    }

    @Test
    fun `a normal player gets through nearly every bend`() {
        for (curves in curvy) for ((name, brakesAt) in listOf("brakes in time" to 90.0, "brakes late" to 40.0, "never sees the sign" to 0.0)) for (misjudges in listOf(0.7, 1.0, 1.3)) {
            val trips = CARS.flatMap { values -> (1L..ROADS).map { RacerRoad(it * 7_919, curves, FINISH) }.map { drive(it, values, normalPlayer(it, values, brakesAt, misjudges)) } }
            val tight = trips.sumOf { it.tight }
            val share = trips.sumOf { it.bendsWithRail }.toDouble() / tight
            println("RACER bends $curves, $name, turns $misjudges of what is needed: rail in ${(share * 100).toInt()} % of $tight tight bends, ${"%.2f".format(trips.map { it.railHits }.average())} rail hits a race, ${"%.1f".format(trips.map { it.farthest }.average())} m from the lane at most on average, 5 km in ${trips.map { it.seconds }.average().toInt()} s")
            if (curves == RoadCurves.NORMAL && brakesAt > 0) assertTrue(share < 0.15, "$name $misjudges $share")
        }
        val straight = CARS.map { values -> RacerRoad(1, RoadCurves.NONE, FINISH).let { drive(it, values, normalPlayer(it, values, 90.0, 1.0)).seconds } }.average()
        println("RACER bends NONE: 5 km in ${straight.toInt()} s")
    }

    @Test
    fun `a car whose wheel is straight goes straight on in every bend and ends at the outer rail`() {
        for (curves in curvy) for (road in (1L..20).map { RacerRoad(it, curves, null) }) {
            val from = generateSequence(400.0) { it + 1 }.first { road.bendAt(it) != 0.0 }
            val car = RacerCar(CarState(0.0, from, 50.0, 0.0), carOf(0), rules = RaceRules(road = road))
            // Along the road, and how far a straight line is from its middle: seen from above, not with the numbers of the car
            var direction = 0.0
            var aside = 0.0
            var place = from
            while (abs(car.state.x) < 5) {
                car.controls = Controls(hasGas = car.state.speed < 50)
                car.advance(car.time + 10, emptyList())
                while (place < car.state.place) {
                    direction += road.bendAt(place) * 0.1
                    aside -= direction * 0.1
                    place += 0.1
                }
                assertTrue(car.time < 10_000, "$curves: only ${car.state.x} m")
            }
            assertEquals(aside, car.state.x, 0.5, "$curves")
            car.advance(car.time + 2_000, emptyList())
            assertEquals(-sign(road.bendAt(from + 30)), sign(car.state.x))
        }
    }

    /** At 55 m/s, one second long. */
    private fun sidewaysAfterASecond(steer: Double, bend: Double, start: Double = 0.0): Double =
        (1..100).fold(start) { sideways, _ -> steeredAfter(sideways, steer, 55.0, bend, carOf(2), 0.01) }

    @Test
    fun `the wheel turned as far as the bend needs it keeps the lane, more goes to the inside`() {
        for (radius in listOf(200, 380, 900)) for (side in listOf(-1, 1)) {
            val bend = side / radius.toDouble()
            val needed = -outwardsIn(bend, 55.0) / sidewaysFor(1.0, 55.0, carOf(2))
            assertTrue(abs(needed) < 1, "$radius m needs $needed")
            assertEquals(0.0, sidewaysAfterASecond(needed, bend), 0.01)
            assertTrue(sidewaysAfterASecond(side.toDouble(), bend) * side > 0.5, "$radius m")
            assertTrue(sidewaysAfterASecond(needed * 0.5, bend) * side < -0.5, "$radius m")
            assertEquals(-side * 55.0 * 55.0 / radius, sidewaysAfterASecond(0.0, bend), 0.01)
        }
    }

    @Test
    fun `a bend begins evenly, a hardly bent road drives like a straight one, and nobody is thrown out of the race`() {
        for (steer in listOf(-1.0, -0.5, 0.0, 0.5, 1.0)) for (start in listOf(-8.0, 0.0, 8.0)) {
            assertEquals(sidewaysAfterASecond(steer, 0.0, start), sidewaysAfterASecond(steer, 1e-6, start), 0.05)
            var before = sidewaysAfterASecond(steer, 0.0, start)
            for (step in 1..500) {
                val next = sidewaysAfterASecond(steer, step / 100_000.0, start)
                assertTrue(abs(next - before) < 1.5, "$steer from $start at ${step / 100_000.0}: $before to $next")
                before = next
            }
            assertTrue(abs((1..1_000).fold(start) { sideways, _ -> steeredAfter(sideways, steer, 85.0, 1 / 150.0, carOf(0), 0.01) }) <= 24)
        }
    }

    @Test
    fun `uphill is slower, downhill faster, but nobody gets above the top speed or below the lowest`() {
        val estate = carOf(2)
        fun after(speed: Double, slope: Double, gas: Boolean = true, brake: Boolean = false, boost: Boolean = false, lowest: Double = 5.0) =
            speedAfter(speed, 0.5, gas, brake, boost, estate, lowest, 1.0, slope)
        assertTrue(after(40.0, 0.12) < after(40.0, 0.0) && after(40.0, 0.0) < after(40.0, -0.12))
        assertTrue(after(40.0, 0.12) > 40.0, "still faster uphill")
        assertEquals(estate.topSpeed, after(estate.topSpeed, -0.12))
        assertTrue(after(estate.topSpeed, 0.12) < estate.topSpeed)
        assertEquals(after(40.0, 0.0, brake = true), after(40.0, -0.12, brake = true))
        assertEquals(after(40.0, 0.0, boost = true), after(40.0, 0.12, boost = true))
        assertEquals(40.0, after(40.0, 0.12, gas = false, lowest = 40.0))
        assertTrue(after(40.0, -0.12, gas = false) < 40.0, "nobody rolls faster and faster without the gas")
    }

    @Test
    fun `cars that lean on each other go to the outside of a bend like one alone`() {
        val estate = carOf(2)
        // To the right with 250 m, so everybody drifts to the left
        val cars = listOf(0.0, CAR_WIDTH - 0.08).map { LeaningCar(CarState(it, 0.0, 65.0, 0.0), Controls(), estate, bend = 1 / 250.0) }
        val pushes = leanOnEachOther(cars, listOf(cars[0] to cars[1]), 0.05)
        assertTrue(cars.all { it.steersTo < -3 })
        assertTrue(pushes.getValue(cars[1]) >= 0 && pushes.getValue(cars[0]) <= 0, "nobody is pulled")
    }

    @Test
    fun `computer drivers brake for a bend and stay on the road`() {
        for (curves in curvy) {
            val trips = (1..ROADS).flatMap { seed ->
                RacerCharacter.entries.map { character ->
                    val road = RacerRoad(seed * 7_919L, curves, FINISH)
                    val values = CARS[seed % CARS.size]
                    val bot = RacerBot(RacerSkill.random(character, Random(seed), RacerBotLevel.MEDIUM), Random(seed), values, RaceRules(road = road))
                    drive(road, values) { millis, state -> bot.decide(millis, state, emptyList()) }
                }
            }
            val share = trips.sumOf { it.bendsWithRail }.toDouble() / trips.sumOf { it.tight }
            println("RACER bends $curves, computer drivers: rail in ${(share * 100).toInt()} % of the tight bends, 5 km in ${trips.map { it.seconds }.average().toInt()} s")
            assertTrue(share < 0.25, "$curves $share")
        }
    }
}
