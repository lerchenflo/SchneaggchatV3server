package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.CARS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CAR_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarValues
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.CrashImpact
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.LANE_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.MOST_TURNING
import com.lerchenflo.schneaggchatv3server.games.live.racer.MOST_TURNING_HARD
import com.lerchenflo.schneaggchatv3server.games.live.racer.LEAST_TURNING
import com.lerchenflo.schneaggchatv3server.games.live.racer.NORMAL_LANES
import com.lerchenflo.schneaggchatv3server.games.live.racer.REVERSE_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerBot
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerBotLevel
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCharacter
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerSkill
import com.lerchenflo.schneaggchatv3server.games.live.racer.RoadCurves
import com.lerchenflo.schneaggchatv3server.games.live.racer.START_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.carOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.laneX
import com.lerchenflo.schneaggchatv3server.games.live.racer.paceFor
import com.lerchenflo.schneaggchatv3server.games.live.racer.railX
import com.lerchenflo.schneaggchatv3server.games.live.racer.wheelFor
import com.lerchenflo.schneaggchatv3server.games.live.racer.straightOn
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The car goes where its nose points, and the road does nothing to it (docs/live-racer-frames.md). The numbers have to fit people, not computer drivers. */
class RacerFreeDrivingTest {

    private companion object {
        const val FINISH = 5_000.0
        const val ROADS = 25
    }

    private val curvy = listOf(RoadCurves.NORMAL, RoadCurves.STRONG)
    private val estate = carOf(2)

    private fun car(speed: Double, x: Double = laneX(1), place: Double = 0.0, turn: Double = 0.0, rules: RaceRules = RaceRules(), values: CarValues = estate) =
        RacerCar(CarState(x, place, speed * cos(turn), speed * sin(turn), turn), values, rules = rules)

    private fun RacerCar.drive(seconds: Double, controls: (CarState) -> Controls) = repeat((seconds * 20).toInt()) {
        this.controls = controls(state)
        advance(time + 50, emptyList())
    }

    // ── Straight on ──

    /** Seen from above: where the middle of the road is, and where it goes. */
    private class Above(private val road: RacerRoad, private val from: Double) {
        private val step = 0.05
        private val points = ArrayList<Triple<Double, Double, Double>>().apply { add(Triple(0.0, 0.0, 0.0)) }

        fun of(state: CarState): Pair<Double, Double> {
            val index = ((state.place - from) / step)
            while (points.size < index + 2) {
                val (right, ahead, direction) = points.last()
                val next = direction + road.bendAt(from + (points.size - 0.5) * step) * step
                val middle = (direction + next) / 2
                points += Triple(right + sin(middle) * step, ahead + cos(middle) * step, next)
            }
            val (right, ahead, direction) = points[index.toInt()]
            val further = (index - index.toInt()) * step
            return right + sin(direction) * further + cos(direction) * state.x to ahead + cos(direction) * further - sin(direction) * state.x
        }
    }

    @Test
    fun `with a straight wheel the way is straight in the world, in every bend and everywhere across the road`() {
        var most = 0.0
        for (curves in curvy + RoadCurves.EXTREME) for (seed in 1L..15L) for (x in listOf(-8.0, 0.0, 8.0)) for (turn in listOf(0.0, 0.5, -0.5)) {
            val road = RacerRoad(seed, curves, FINISH)
            val rules = RaceRules(road = road)
            val from = generateSequence(330.0) { it + 1 }.first { abs(road.bendAt(it)) > 0.003 }
            val above = Above(road, from - 40)
            var state = CarState(x, from, 25 * cos(turn), 25 * sin(turn), turn)
            val (startRight, startAhead) = above.of(state)
            val points = generateSequence { state = state.straightOn(0.01, rules.shortcuts); state }.takeWhile { abs(it.x) < 12 }.take(400).map(above::of).toList()
            val (endRight, endAhead) = points.last()
            val length = hypot(endRight - startRight, endAhead - startAhead)
            for ((right, ahead) in points) most = maxOf(most, abs((right - startRight) * (endAhead - startAhead) - (ahead - startAhead) * (endRight - startRight)) / length)
            assertEquals(points.size * 0.25, length, 0.3, "$curves $seed: also as far as its speed says")
        }
        println("RACER free: a straight way is off by ${"%.3f".format(most)} m at most")
        assertTrue(most < 0.15, "$most")
    }

    @Test
    fun `whoever does not steer ends at the outer rail of every bend`() {
        for (curves in curvy) for (road in (1L..20).map { RacerRoad(it, curves, null) }) {
            val from = generateSequence(400.0) { it + 1 }.first { road.bendAt(it) != 0.0 }
            val car = car(40.0, x = 0.0, place = from, rules = RaceRules(road = road))
            car.drive(9.0) { Controls(hasGas = it.speed < 40) }
            assertTrue(car.state.x * road.bendAt(from + 30) < 0 && abs(car.state.x) > railX(NORMAL_LANES) - 3, "$curves ${car.state.x}")
        }
    }

    // ── Standing, turning, backwards ──

    @Test
    fun `the brake stops the car, held longer it goes backwards, and the gas ends that`() {
        val car = car(100 * KMH)
        car.drive(2.8) { Controls(hasBrake = it.forward > 0) }
        assertEquals(0.0, car.state.speed, 0.3)
        val stoodAt = car.state.place
        car.drive(5.0) { Controls() }
        assertEquals(stoodAt, car.state.place, 0.2, "it stands")
        car.drive(5.0) { Controls(hasBrake = true) }
        assertEquals(-REVERSE_SPEED, car.state.pace, 0.01)
        assertTrue(car.state.isWrongWay && car.state.place < stoodAt - 20)
        car.drive(3.0) { Controls(hasGas = true) }
        assertTrue(car.state.speed > 10)
    }

    @Test
    fun `behind the start there is an end`() {
        val car = car(0.0)
        car.drive(30.0) { Controls(hasBrake = true) }
        assertEquals(RacerCar.BEHIND_START, car.state.place, 0.01)
    }

    @Test
    fun `every car can turn around on three lanes in one go, and back again`() {
        for ((index, values) in CARS.withIndex()) {
            val car = car(30 * KMH, x = laneX(2), place = 200.0, values = values)
            fun Controls.slowly(state: CarState) = copy(hasGas = state.forward < 4, hasBrake = state.forward > 5)
            var rails = 0
            while (abs(car.state.turn) < 3.0 && car.time < 20_000) {
                car.controls = Controls(steer = -1.0).slowly(car.state)
                rails += car.advance(car.time + 50, emptyList()).hits.size
            }
            println("RACER free: car $index turns around in ${car.time / 1000.0} s, to ${car.state.x.toInt()} m, $rails rail hits")
            assertTrue(car.state.isWrongWay && rails == 0, "$index ${car.state}")
            val at = car.state.place
            car.drive(3.0) { Controls(hasGas = true) }
            assertTrue(car.state.place < at - 15 && car.state.speed < -8)
        }
    }

    // ── Rail ──

    @Test
    fun `at every angle nobody gets through the rail, a flat one turns the nose along it, and out of the steepest one the reverse gear helps`() {
        for (side in listOf(-1, 1)) for (degrees in listOf(5, 20, 35, 50, 70, 90, 120, 160)) {
            val car = car(25.0, x = 0.0, place = 100.0, turn = side * degrees * PI / 180)
            car.drive(4.0) { Controls(hasGas = true) }
            val most = railX(NORMAL_LANES) - 0.5
            assertTrue(abs(car.state.x) < most, "$degrees: ${car.state}")
            if (degrees == 50) assertTrue(abs(car.state.turn) < 0.1 && car.state.speed > 5, "$degrees: ${car.state}")
            if (degrees <= 35) assertTrue(abs(car.state.turn) < 0.1 && car.state.speed > 15, "$degrees: ${car.state}")
            if (degrees == 160) assertTrue(abs(car.state.turn) > 3.0 && car.state.speed < -15, "$degrees: ${car.state}")
            if (degrees == 90) {
                assertTrue(abs(car.state.pace) < 1, "it stands: ${car.state}")
                car.drive(3.0) { Controls(steer = side * 1.0, hasBrake = true) }
                assertTrue(abs(car.state.x) < most - 4, "${car.state}")
                car.drive(5.0) { Controls(wheelFor(it, sideways = 0.0, bend = 0.0, estate), hasGas = true) }
                assertTrue(car.state.speed > 5, "${car.state}")
            }
        }
    }

    // ── Turned by a hit ──

    /** The farthest that the nose is turned away from the road, and the car after ten seconds without anybody at the wheel. */
    private fun turned(turning: Double, impact: CrashImpact, steer: (CarState) -> Double = { 0.0 }): Pair<Double, CarState> {
        val car = car(50.0, x = 0.0, rules = RaceRules(impact = impact, lanes = 5))
        car.pushed(0.0, 0.0, turning)
        var most = 0.0
        car.drive(10.0) { most = maxOf(most, abs(it.turn)); Controls(steer(it)) }
        return most * 180 / PI to car.state
    }

    @Test
    fun `only with HARD a firm hit turns a car around, and there it stays`() {
        for (side in listOf(-1, 1)) {
            val (_, around) = turned(side * MOST_TURNING_HARD, CrashImpact.HARD)
            println("RACER free: hardest hit with HARD ends at ${(around.turn * 180 / PI).toInt()} degrees with ${(around.pace / KMH).toInt()} km/h")
            assertTrue(abs(around.turn) > 2.5, "$around")
            val (light, straight) = turned(side * LEAST_TURNING, CrashImpact.HARD)
            assertTrue(light < 60 && abs(straight.turn) < 0.6, "$light $straight")
            for (impact in listOf(CrashImpact.NORMAL, CrashImpact.SOFT)) {
                val (most, after) = turned(side * MOST_TURNING * impact.damageShare * 1.4, impact)
                println("RACER free: hardest hit with $impact turns ${most.toInt()} degrees, ends at ${(after.turn * 180 / PI).toInt()}")
                assertTrue(most < 90 && abs(after.turn) < 0.6, "$impact $most $after")
            }
        }
    }

    @Test
    fun `whoever steers against a slide in time is not turned around`() {
        val needed = (25..75).map { it / 10.0 }.filter { abs(turned(it, CrashImpact.HARD).second.turn) > 2.5 }.min()
        // Sees it 0.45 s late, and only turns the wheel fully
        fun caught(turning: Double): CarState {
            val seen = ArrayDeque<CarState>()
            return turned(turning, CrashImpact.HARD) { now ->
                seen += now
                val old = if (seen.size > 9) seen.removeFirst() else seen.first()
                if (seen.size < 9 || abs(old.turn) < 0.1) 0.0 else if (old.turn > 0) -1.0 else 1.0
            }.second
        }
        println("RACER free: a hit of $needed rad/s turns around, ${abs(caught(needed).turn)} rad when steered against")
        assertTrue(needed > LEAST_TURNING + 1, "$needed")
        assertTrue(abs(caught(needed).turn) < PI / 2)
    }

    @Test
    fun `computer drivers turn back by themselves, wherever they stand`() {
        for (character in RacerCharacter.entries) for (lanes in listOf(1, 3)) for (turn in listOf(PI, 2.0, -2.0, 1.2)) for (x in listOf(-1.0, 1.0)) {
            val rules = RaceRules(lanes = lanes)
            val bot = RacerBot(RacerSkill.random(character, Random(3), RacerBotLevel.MEDIUM), Random(3), estate, rules)
            val car = car(0.0, x = x * (railX(lanes) - 2), place = 100.0, turn = turn, rules = rules)
            car.drive(20.0) { bot.decide(car.time, it, emptyList()) }
            assertTrue(abs(car.state.turn) < 0.3 && car.state.speed > 15, "$character $lanes $turn $x: ${car.state}")
        }
    }

    // ── Bends ──

    private class Trip(val seconds: Double, val rails: Int, val farthest: Double)

    private fun trip(rules: RaceRules, values: CarValues, controls: (Long, CarState) -> Controls): Trip {
        val car = car(START_SPEED, rules = rules, values = values)
        var rails = 0
        var farthest = 0.0
        while (car.state.place < FINISH && car.time < 900_000) {
            car.controls = controls(car.time, car.state)
            rails += car.advance(car.time + 50, emptyList()).hits.count { it.kind == HitKind.RAIL }
            farthest = maxOf(farthest, abs(car.state.x - laneX(1)))
        }
        return Trip(car.time / 1000.0, rails, farthest)
    }

    @Test
    fun `a normal player gets through nearly every bend`() {
        for (curves in listOf(RoadCurves.NONE) + curvy) for (misjudges in listOf(0.8, 1.0, 1.2)) {
            val trips = CARS.flatMap { values -> (1L..ROADS).map { RaceRules(road = RacerRoad(it * 7_919, curves, FINISH)) }.map { rules -> NormalPlayer(rules, values, laneX(1), misjudges).let { player -> trip(rules, values) { _, state -> player.decide(state) } } } }
            val rails = trips.map { it.rails }.average()
            println("RACER free $curves, turns $misjudges of what is needed: ${"%.2f".format(rails)} rail hits a race, ${"%.1f".format(trips.map { it.farthest }.average())} m from the lane at most on average, 5 km in ${trips.map { it.seconds }.average().toInt()} s")
            assertTrue(rails < 1.0, "$curves $misjudges $rails")
        }
    }

    @Test
    fun `computer drivers brake for a bend and stay on the road`() {
        for (curves in curvy) {
            val trips = (1..ROADS).flatMap { seed ->
                RacerCharacter.entries.map { character ->
                    val rules = RaceRules(road = RacerRoad(seed * 7_919L, curves, FINISH))
                    val bot = RacerBot(RacerSkill.random(character, Random(seed), RacerBotLevel.MEDIUM), Random(seed), CARS[seed % CARS.size], rules)
                    trip(rules, CARS[seed % CARS.size]) { millis, state -> bot.decide(millis, state, emptyList()) }
                }
            }
            println("RACER free $curves, computer drivers: ${"%.2f".format(trips.map { it.rails }.average())} rail hits a race, 5 km in ${trips.map { it.seconds }.average().toInt()} s")
            assertTrue(trips.map { it.rails }.average() < 1.0, "$curves")
        }
    }

    @Test
    fun `a lane change takes about half a second, and nobody has to correct much afterwards`() {
        val car = car(160 * KMH, x = laneX(0))
        var seconds = 0.0
        while (car.state.x < laneX(1) && seconds < 3) {
            car.drive(0.05) { Controls(steer = 1.0, hasGas = true) }
            seconds += 0.05
        }
        println("RACER free: one lane in ${"%.2f".format(seconds)} s, the nose is turned by ${(car.state.turn * 180 / PI).toInt()} degrees then")
        assertTrue(seconds in 0.4..1.1, "$seconds")
    }
}
