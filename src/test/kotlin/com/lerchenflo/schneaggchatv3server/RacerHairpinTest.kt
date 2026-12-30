package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.railDamageOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.speedIntoRail
import com.lerchenflo.schneaggchatv3server.games.live.racer.CARS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CAR_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarOnRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarValues
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.CrashImpact
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.MOST_LANES
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFlow
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.RoadCurves
import com.lerchenflo.schneaggchatv3server.games.live.racer.START_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.TrafficDensity
import com.lerchenflo.schneaggchatv3server.games.live.racer.carOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.laneX
import com.lerchenflo.schneaggchatv3server.games.live.racer.railX
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The mountain pass of [RoadCurves.EXTREME]: one hairpin after the other, steadily uphill. */
class RacerHairpinTest {

    private companion object {
        const val FINISH = 5_000.0
        const val SEEDS = 40
        const val REACTION_TICKS = 9

        /** In meters per second each second: less than any car can. */
        const val BRAKES_WITH = 12.0

        /** In seconds: brakes so much earlier, because it sees everything late. */
        const val LOOKS_AHEAD = 0.6
    }

    private class Point(val place: Double, val x: Double, val y: Double, val height: Double)

    private fun roads(lanes: Int, finish: Double? = FINISH) = (1L..SEEDS).map { RacerRoad(it * 7_919, RoadCurves.EXTREME, finish, lanes) }

    /** Seen from above, every 2 m. */
    private fun middleOf(road: RacerRoad, to: Double): List<Point> {
        var direction = 0.0
        var x = 0.0
        var y = 0.0
        val points = mutableListOf<Point>()
        for (step in 0..(to * 2).toInt()) {
            val place = step * 0.5
            if (step % 4 == 0) points += Point(place, x, y, road.heightAt(place))
            direction += road.bendAt(place + 0.25) * 0.5
            x += sin(direction) * 0.5
            y += cos(direction) * 0.5
        }
        return points
    }

    @Test
    fun `hairpins alternate, are wide enough for the road, and the bends between them cancel each other out`() {
        for (lanes in 1..MOST_LANES) for (road in roads(lanes)) {
            val hairpins = road.hairpins
            assertTrue(hairpins.size >= 10, "${hairpins.size}")
            hairpins.zipWithNext { one, next ->
                assertEquals(-one.side, next.side)
                assertTrue(next.from - one.to in 150.0..390.0, "${next.from - one.to} m")
            }
            assertTrue(hairpins.all { it.isSharp && it.radius >= railX(lanes) + 8 })
            assertTrue(hairpins.first().from >= 300 && hairpins.last().to <= FINISH - 120)
            assertTrue(road.detours.isEmpty())
            var hasSmaller = false
            hairpins.zipWithNext { one, next ->
                val turns = (one.to.toInt() until next.from.toInt()).flatMap { place -> (0..9).map { road.bendAt(place + it * 0.1 + 0.05) * 0.1 } }
                assertEquals(0.0, turns.sum(), 0.01)
                assertTrue(turns.all { abs(it) < 0.1 / 40 }, "wider than any hairpin")
                hasSmaller = hasSmaller || turns.any { it != 0.0 }
            }
            assertTrue(hasSmaller)
            for (bend in hairpins) assertEquals(165 * PI / 180, (0 until ((bend.to - bend.from) * 10).toInt()).sumOf { abs(road.bendAt(bend.from + it * 0.1 + 0.05)) * 0.1 }, 0.06)
        }
    }

    @Test
    fun `it goes up and down steadily, and the slope is that of the height`() {
        val road = roads(3).first()
        for (place in 0..5_400) {
            assertEquals(road.slopeAt(place + 0.5), road.heightAt(place + 1.0) - road.heightAt(place.toDouble()), 1e-3, "$place")
            assertTrue(abs(road.slopeAt(place.toDouble())) <= 0.13 + 1e-9)
        }
        val top = (0..5_000).maxOf { road.heightAt(it.toDouble()) }
        assertTrue(top > 100 && road.heightAt(FINISH) < top - 20, "$top, then ${road.heightAt(FINISH)}")
    }

    @Test
    fun `the legs never cross, and wherever one is near another on the same slope it is clearly above or below it`() {
        for (lanes in 1..MOST_LANES) for (road in roads(lanes).take(12)) {
            val points = middleOf(road, FINISH)
            for ((index, one) in points.withIndex()) for (other in index + 1 until points.size) {
                val upper = points[other]
                if (upper.place - one.place < 80) continue
                val apart = hypot(upper.x - one.x, upper.y - one.y)
                assertTrue(apart > 2 * railX(lanes) + 2, "$lanes lanes: $apart m from ${one.place} to ${upper.place}")
                // Around a top and through a valley both are at about the same height
                val isOnOneSlope = road.slopeAt(one.place) * road.slopeAt(upper.place) > 0.045 * 0.045
                if (apart < 60 && isOnOneSlope) assertTrue(abs(upper.height - one.height) > 3.5, "$lanes lanes: ${upper.height - one.height} m above ${one.place} at ${upper.place}")
            }
        }
    }

    private class Trip(val seconds: Double, val bendsWithRail: Int, val bends: Int, val slowest: Double, val damage: Int)

    /** Alone up the pass. [slowsTo] in km/h for every hairpin, looks [seesLate] ticks late and turns the wheel [misjudges] times as far as needed. */
    private fun drive(road: RacerRoad, lanes: Int, values: CarValues, slowsTo: Double?, misjudges: Double): Trip {
        val rules = RaceRules(lanes = lanes, road = road)
        val lane = laneX(0)
        val car = RacerCar(CarState(lane, 0.0, START_SPEED, 0.0), values, rules = rules)
        val player = NormalPlayer(rules, values, lane, misjudges, looksAhead = 0)
        val railAt = mutableListOf<Double>()
        var slowest = Double.MAX_VALUE
        var damage = 0
        while (car.state.place < FINISH && car.time < 1_200_000) {
            val state = car.state
            val wanted = (slowsTo ?: 999.0) * KMH
            // Brakes so that it is slow enough where the hairpin begins, and stays so until its end
            val room = road.nextTightBend(state.place, 400.0)?.let { it.from - state.place - 8 - state.speed * LOOKS_AHEAD }
            val isInside = road.hairpins.any { state.place in it.from..it.to }
            val isTooFast = state.speed > wanted && (isInside || room != null && state.speed * state.speed - wanted * wanted > 2 * BRAKES_WITH * room)
            car.controls = Controls(player.decide(state).steer, hasGas = !isTooFast && !(isInside && state.speed > wanted - 1), hasBrake = isTooFast)
            val before = car.state
            if (car.advance(car.time + 50, emptyList()).hits.any { it.kind == HitKind.RAIL }) {
                railAt += car.state.place
                if (isInside) damage += railDamageOf(speedIntoRail(before, values, rules.shortcuts), CrashImpact.SOFT)
            }
            if (isInside) slowest = minOf(slowest, car.state.speed)
        }
        return Trip(car.time / 1000.0, road.hairpins.count { bend -> railAt.any { it in bend.from..bend.to + 40 } }, road.hairpins.size, slowest / KMH, damage)
    }

    @Test
    fun `whoever brakes gets round every hairpin, and whoever doesn't pays for it`() {
        val wrong = mutableListOf<String>()
        for (lanes in 1..MOST_LANES) for ((index, values) in CARS.withIndex()) {
            val roads = roads(lanes).take(6)
            fun trips(slowsTo: Double?, misjudges: Double) = roads.map { drive(it, lanes, values, slowsTo, misjudges) }
            fun railShare(trips: List<Trip>) = trips.sumOf { it.bendsWithRail }.toDouble() / trips.sumOf { it.bends }
            val careful = listOf(0.8, 1.0, 1.2).map { trips(28.0, it) }
            val brave = trips(38.0, 1.0)
            val blind = trips(null, 1.0)
            println("RACER pass $lanes lanes, car $index: rail at 28 km/h ${careful.map { "%.2f".format(railShare(it)) }}, at 38 ${"%.2f".format(railShare(brave))}, without braking ${"%.2f".format(railShare(blind))}; 5 km in ${careful[1].map { it.seconds }.average().toInt()}, ${brave.map { it.seconds }.average().toInt()}, ${blind.map { it.seconds }.average().toInt()} s; damage with SOFT ${brave.map { it.damage }.average().toInt()}, ${blind.map { it.damage }.average().toInt()} of ${values.health}")
            if (railShare(careful[1]) >= 0.05 || careful.any { railShare(it) >= 0.2 }) wrong += "$lanes lanes, car $index: whoever brakes doesn't get round"
            if (railShare(blind) < 0.9) wrong += "$lanes lanes, car $index: gets round without braking"
            if (blind.any { it.damage < values.health }) wrong += "$lanes lanes, car $index: gets to the finish without braking"
            if (brave.any { it.damage > values.health / 2 }) wrong += "$lanes lanes, car $index: 38 km/h costs too much"
        }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun `the traffic of the pass is slow, has no jams and changes no lane in a hairpin`() {
        for (lanes in 1..MOST_LANES) for (density in TrafficDensity.entries - TrafficDensity.NONE) for (seed in 1..5) {
            val road = RacerRoad(seed * 7_919L, RoadCurves.EXTREME, FINISH, lanes)
            val flow = RacerFlow(density, Random(seed), lanes = lanes, rules = RaceRules(lanes = lanes, road = road)).also { it.fill() }
            var place = 0.0
            for (millis in 50L..150_000L step 50) {
                place += 12 * 0.05
                val news = flow.advance(millis, place, place, listOf(CarOnRoad(CarState(laneX(0), place, 12.0, 0.0), carOf(2).length)))
                assertTrue(news.jams.isEmpty())
                assertEquals(emptyList(), flow.vehicles.filter { it.slide == null && it.speed > 46 * KMH + 0.01 }, "$lanes $density $seed at $millis")
                for (vehicle in flow.vehicles) {
                    val change = vehicle.change?.takeIf { millis in it.at..it.endsAt } ?: continue
                    if (vehicle.isOncoming || vehicle.slide != null) continue
                    assertTrue(road.hairpins.none { vehicle.placeAt(millis) in it.from..it.to }, "$lanes $density $seed: $vehicle")
                    assertTrue(change.to in 0 until lanes)
                }
            }
            assertTrue(CAR_WIDTH < railX(lanes))
        }
    }
}
