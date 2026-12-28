package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.CARS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CAR_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarOnRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarValues
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.CrashImpact
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.hairpinDamageOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.MIN_SPEED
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
import com.lerchenflo.schneaggchatv3server.games.live.racer.outwardsIn
import com.lerchenflo.schneaggchatv3server.games.live.racer.railX
import com.lerchenflo.schneaggchatv3server.games.live.racer.sidewaysFor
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
    fun `hairpins alternate, are wide enough for the road, and nothing else bends it`() {
        for (lanes in 1..MOST_LANES) for (road in roads(lanes)) {
            val hairpins = road.hairpins
            assertTrue(hairpins.size >= 10, "${hairpins.size}")
            hairpins.zipWithNext { one, next ->
                assertEquals(-one.side, next.side)
                assertTrue(next.from - one.to in 150.0..250.0, "${next.from - one.to} m")
            }
            assertTrue(hairpins.all { it.isSharp && it.radius >= railX(lanes) + 8 })
            assertTrue(hairpins.first().from >= 300 && hairpins.last().to <= FINISH - 120)
            assertTrue(road.detours.isEmpty())
            for (place in 0..FINISH.toInt()) if (hairpins.none { place.toDouble() in it.from..it.to }) assertEquals(0.0, road.bendAt(place.toDouble()))
            for (bend in hairpins) assertEquals(165 * PI / 180, (0 until ((bend.to - bend.from) * 10).toInt()).sumOf { abs(road.bendAt(bend.from + it * 0.1 + 0.05)) * 0.1 }, 0.06)
        }
    }

    @Test
    fun `it climbs steadily, and the slope is that of the height`() {
        val road = roads(3).first()
        for (place in 0..5_400) {
            assertEquals(road.slopeAt(place + 0.5), road.heightAt(place + 1.0) - road.heightAt(place.toDouble()), 1e-3, "$place")
            if (place >= 160) assertEquals(0.13, road.slopeAt(place.toDouble()), 1e-9)
        }
        assertTrue(road.heightAt(FINISH) > 600)
    }

    @Test
    fun `the legs never cross, and wherever one is near another it is clearly above it`() {
        for (lanes in 1..MOST_LANES) for (road in roads(lanes).take(12)) {
            val points = middleOf(road, FINISH)
            for ((index, one) in points.withIndex()) for (other in index + 1 until points.size) {
                val upper = points[other]
                if (upper.place - one.place < 80) continue
                val apart = hypot(upper.x - one.x, upper.y - one.y)
                assertTrue(apart > 2 * railX(lanes) + 2, "$lanes lanes: $apart m from ${one.place} to ${upper.place}")
                if (apart < 60) assertTrue(upper.height - one.height > 6, "$lanes lanes: ${upper.height - one.height} m above ${one.place} at ${upper.place}")
            }
        }
    }

    private class Trip(val seconds: Double, val bendsWithRail: Int, val bends: Int, val slowest: Double, val damage: Int)

    /** Alone up the pass. [slowsTo] in km/h for every hairpin, looks [seesLate] ticks late and turns the wheel [misjudges] times as far as needed. */
    private fun drive(road: RacerRoad, lanes: Int, values: CarValues, slowsTo: Double?, misjudges: Double, isPaceRising: Boolean = false): Trip {
        val rules = RaceRules(isPaceRising, lanes = lanes, road = road)
        val lane = laneX(0)
        val car = RacerCar(CarState(lane, 0.0, START_SPEED, 0.0), values, rules = rules)
        val seen = ArrayDeque<CarState>()
        val railAt = mutableListOf<Double>()
        var slowest = Double.MAX_VALUE
        var damage = 0
        while (car.state.place < FINISH && car.time < 1_200_000) {
            seen += car.state
            val state = if (seen.size > REACTION_TICKS) seen.removeFirst() else seen.first()
            val off = state.x + state.sideways * 0.3 - lane
            val wanted = (slowsTo ?: 999.0) * KMH
            // Brakes so that it is slow enough where the hairpin begins, and stays so until its end
            val room = road.nextTightBend(state.place, 400.0)?.let { it.from - state.place - 8 - state.speed * LOOKS_AHEAD }
            val isInside = road.hairpins.any { state.place in it.from..it.to }
            val isTooFast = state.speed > wanted && (isInside || room != null && state.speed * state.speed - wanted * wanted > 2 * BRAKES_WITH * room)
            val forBend = -outwardsIn(road.bendAt(car.state.place - car.state.speed * 0.15), car.state.speed) / sidewaysFor(1.0, car.state.speed, values) * misjudges
            car.controls = Controls((forBend - off * 0.25).coerceIn(-1.0, 1.0), hasGas = !isTooFast && !(isInside && state.speed > wanted - 1), hasBrake = isTooFast)
            val before = car.state
            if (car.advance(car.time + 50, emptyList()).hits.any { it.kind == HitKind.RAIL }) {
                railAt += car.state.place
                if (isInside) damage += hairpinDamageOf(before.speed, CrashImpact.SOFT)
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
    fun `the lowest speed is slow enough for every hairpin, also when the pace rises`() {
        for (values in CARS) for (lanes in 1..MOST_LANES) {
            val radius = roads(lanes).first().hairpins.first().radius
            assertTrue(abs(outwardsIn(1.0 / radius, MIN_SPEED)) < sidewaysFor(0.9, MIN_SPEED, values), "$lanes")
        }
        for (road in roads(3, finish = null).take(5)) {
            val rules = RaceRules(isPaceRising = true, lanes = 3, road = road)
            for (bend in road.hairpins.take(100)) assertTrue(rules.lowestAt(3_600_000, (bend.from + bend.to) / 2) <= 28 * KMH + 1e-9)
            val trip = drive(road, 3, carOf(2), slowsTo = 28.0, misjudges = 1.0, isPaceRising = true)
            assertTrue(trip.bendsWithRail <= 2, "${trip.bendsWithRail}")
        }
    }

    @Test
    fun `the traffic of the pass is slow, has no jams and changes no lane in a hairpin`() {
        for (lanes in 1..MOST_LANES) for (density in TrafficDensity.entries) for (seed in 1..5) {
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
