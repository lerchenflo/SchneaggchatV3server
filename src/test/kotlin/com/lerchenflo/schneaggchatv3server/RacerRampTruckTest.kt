package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.CAR_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.carOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.CARS
import com.lerchenflo.schneaggchatv3server.games.live.racer.START_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCharacter
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerSkill
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerBot
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarOnRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFlow
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.RoadCurves
import com.lerchenflo.schneaggchatv3server.games.live.racer.TrafficDensity
import com.lerchenflo.schneaggchatv3server.games.live.racer.Vehicle
import com.lerchenflo.schneaggchatv3server.games.live.racer.VehicleKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.gapTo
import com.lerchenflo.schneaggchatv3server.games.live.racer.isLevel
import com.lerchenflo.schneaggchatv3server.games.live.racer.isQueued
import com.lerchenflo.schneaggchatv3server.games.live.racer.laneX
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The parked trucks with a ramp: where they stand, and that the traffic goes around them. */
class RacerRampTruckTest {

    private companion object {
        /** In meters: so close the widest ones of a jam with three lanes stand to it. */
        const val MIRRORS = 0.2
    }

    private class Ride(val trucks: List<Vehicle>, val blocked: Int, val inside: Int, val closed: Int, val jams: Int)

    /** Somebody drives along alone as fast as [speed] and looks at every truck: who stands on the last 80 m before it, and is there a way past it when they come? */
    private fun ride(density: TrafficDensity, lanes: Int, curves: RoadCurves, seed: Int, speed: Double, metres: Double = 12_000.0): Ride {
        val rules = RaceRules(lanes = lanes, road = RacerRoad(seed * 7_919L, curves, finish = null, lanes), hasTraffic = density.hasTraffic)
        val flow = RacerFlow(density, Random(seed), isEndless = true, lanes, rules).also { it.fill() }
        val trucks = LinkedHashMap<Int, Vehicle>()
        val blocked = HashSet<Int>()
        val inside = HashSet<Pair<Int, Int>>()
        val closed = HashSet<Int>()
        var jams = 0
        var millis = 0L
        while (speed * millis / 1000 < metres) {
            millis += 50
            val place = speed * millis / 1000
            val news = flow.advance(millis, place, place, listOf(CarOnRoad(CarState(laneX(lanes - 1), place, speed, 0.0), 4.4)))
            jams += news.jams.size
            news.added.filter { it.kind == VehicleKind.RAMP_TRUCK }.forEach { trucks[it.id] = it }
            for (truck in flow.vehicles.filter { it.kind == VehicleKind.RAMP_TRUCK }) {
                assertEquals(trucks.getValue(truck.id), truck, "nothing changes it")
                flow.vehicles.filter { it.id != truck.id && isLevel(it.placeAt(millis), it.lengthAt(millis), truck, millis) && gapTo(it.xAt(millis), truck, millis, it.widthAt(millis)) < -MIRRORS }.forEach { inside += truck.id to it.id }
                val ahead = truck.place - place
                if (ahead !in 0.0..speed * 2) continue
                if (flow.vehicles.any { !it.isOncoming && truck.place - it.placeAt(millis) in 1.0..80.0 && it.speed < 20 * KMH && abs(it.xAt(millis) - truck.xAt(millis)) < 2.0 }) blocked += truck.id
                val beside = flow.vehicles.filter { !it.isOncoming && it.speed < 10 * KMH && abs(it.placeAt(millis) - truck.place) < 12 }
                if (lanes > 1 && (0 until lanes - 1).all { lane -> beside.any { gapTo(laneX(lane), it, millis, CAR_WIDTH) < 0 } }) closed += truck.id
            }
        }
        return Ride(trucks.values.toList(), blocked.size, inside.size, closed.size, jams)
    }

    @Test
    fun `ramp trucks stand on straight road in the outer lane of every race, and the traffic goes around them`() {
        val problems = mutableListOf<String>()
        // With enough of them for a share: those with a queue in front of them, by the kind of road and whether they are reached fast
        val blocked = HashMap<Pair<Boolean, Boolean>, MutableList<Pair<Int, Int>>>()
        for (curves in RoadCurves.entries) for (lanes in 1..4) for (density in TrafficDensity.entries) for (speed in listOf(150.0, 230.0).map { it * KMH * if (curves == RoadCurves.EXTREME) 0.5 else 1.0 }) {
            val rides = (1..6).toList().parallelStream().map { ride(density, lanes, curves, it, speed) }.toList()
            val trucks = rides.flatMap { it.trucks }
            val name = "$curves, $lanes lanes, $density, ${(speed / KMH).toInt()} km/h"
            val every = 12_000.0 * rides.size / trucks.size
            println("RACER ramps $name: every ${every.toInt()} m, blocked ${rides.sumOf { it.blocked }}, inside ${rides.sumOf { it.inside }}, closed ${rides.sumOf { it.closed }} of ${trucks.size}, jams ${rides.sumOf { it.jams }}")
            if (lanes == 1 && density.hasTraffic) {
                if (trucks.isNotEmpty()) problems += "$name: nobody gets past"
                continue
            }
            if (every > if (curves == RoadCurves.EXTREME) 6_000 else 4_000) problems += "$name: only every ${every.toInt()} m"
            if (rides.any { ride -> ride.trucks.map { it.place }.sorted().zipWithNext().any { (one, next) -> next - one < 1_500 } }) problems += "$name: too close"
            if (trucks.any { it.lane != lanes - 1 || it.isOncoming || it.speed != 0.0 || !it.hasHazards || it.isQueued || it.place < 1_000 }) problems += "$name: not as agreed"
            if (rides.sumOf { it.inside } > 0) problems += "$name: ${rides.sumOf { it.inside }} drove through one"
            blocked.getOrPut((curves == RoadCurves.EXTREME) to (speed > 200 * KMH || curves == RoadCurves.EXTREME && speed > 100 * KMH)) { mutableListOf() } += rides.sumOf { it.blocked } to trucks.size
            if (rides.sumOf { it.closed } > 0) problems += "$name: ${rides.sumOf { it.closed }} closed"
        }
        for ((kind, counts) in blocked) {
            val share = counts.sumOf { it.first }.toDouble() / counts.sumOf { it.second }
            // Slowly up a pass the traffic is there first, and in the rush hour it finds no room beside it
            if (share > if (kind == true to false) 0.25 else 0.08) problems += "pass ${kind.first}, fast ${kind.second}: ${(share * 100).toInt()} % are blocked"
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    /** Computer drivers alone on the road with nothing but the trucks, for five kilometers. */
    @Test
    fun `computer drivers get past the ramp trucks, also with a single lane`() {
        val problems = mutableListOf<String>()
        for (curves in RoadCurves.entries) for (lanes in listOf(1, 3)) for (hasRails in listOf(true, false)) {
            var met = 0
            var hits = 0
            for (seed in 1..12) {
                val rules = RaceRules(lanes = lanes, road = RacerRoad(seed * 7_919L, curves, finish = 5_000.0, lanes), hasTraffic = false, hasRails = hasRails)
                val random = Random(seed)
                val flow = RacerFlow(TrafficDensity.NONE, random, lanes = lanes, rules = rules).also { it.fill() }
                val values = carOf(seed % CARS.size)
                val car = RacerCar(CarState(laneX(lanes - 1), 0.0, START_SPEED, 0.0), values, rules = rules)
                val driver = RacerBot(RacerSkill.random(RacerCharacter.entries[seed % RacerCharacter.entries.size], random), random, values, rules)
                var millis = 0L
                val trucks = HashSet<Int>()
                while (car.state.place < 5_000 && millis < 600_000) {
                    millis += 50
                    trucks += flow.advance(millis, car.state.place, car.state.place, listOf(CarOnRoad(car.state, values.length))).added.map { it.id }
                    car.controls = driver.decide(millis, car.state, flow.vehicles)
                    hits += car.advance(millis, flow.vehicles).hits.count { it.vehicle != null }
                }
                met += trucks.size
                if (car.state.place < 5_000) problems += "$curves, $lanes lanes, rails $hasRails, seed $seed: stuck at ${car.state.place.toInt()} m, trucks at ${flow.vehicles.map { it.place }}"
            }
            println("RACER ramps for computer drivers, $curves, $lanes lanes, rails $hasRails: $hits hits at $met trucks")
            if (hits > met / 5 + 1) problems += "$curves, $lanes lanes, rails $hasRails: $hits hits at $met trucks"
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }
}
