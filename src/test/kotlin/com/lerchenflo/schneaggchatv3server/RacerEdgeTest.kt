package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.wheelFor
import com.lerchenflo.schneaggchatv3server.games.live.racer.CAR_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarOnRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.CrashImpact
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.MOST_LANES
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFlow
import com.lerchenflo.schneaggchatv3server.games.live.racer.TrafficDensity
import com.lerchenflo.schneaggchatv3server.games.live.racer.Vehicle
import com.lerchenflo.schneaggchatv3server.games.live.racer.carOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.gapTo
import com.lerchenflo.schneaggchatv3server.games.live.racer.railX
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertTrue

/** The far left edge of the road, on the side of the oncoming traffic: no place to drive a race on (user 2026-12-28). */
class RacerEdgeTest {

    private companion object {
        const val SEEDS = 25
        const val SHORTEST_RACE = 3_000.0
        const val ENOUGH_ACCIDENTS = 10
    }

    private class Trip(val hits: List<HitKind>, val isOut: Boolean, val metres: Double)

    /** Keeps the car at the rail all the way, whatever comes. */
    private fun driveAtTheEdge(seed: Int, density: TrafficDensity, lanes: Int, kmh: Int, look: (Long, RacerFlow) -> Unit): Trip {
        val flow = RacerFlow(density, Random(seed), lanes = lanes).also { it.fill() }
        val car = RacerCar(CarState(-railX(lanes) + CAR_WIDTH / 2, 0.0, kmh * KMH, 0.0), carOf(0), rules = RaceRules(lanes = lanes, impact = CrashImpact.NORMAL))
        val hits = mutableListOf<HitKind>()
        var isOut = false
        while (car.state.place < SHORTEST_RACE && !isOut && car.time < 300_000) {
            car.controls = Controls(wheelFor(car.state, sideways = -1.0, bend = 0.0, carOf(0)), hasGas = car.state.speed < kmh * KMH)
            val now = car.advance(car.time + 50, flow.vehicles).hits.filter { it.kind != HitKind.RAIL }
            hits += now.map { it.kind }
            isOut = now.any { it.kind == HitKind.HEAD_ON && it.strength >= 0.75 }
            flow.advance(car.time, car.state.place, car.state.place, listOf(CarOnRoad(car.state, carOf(0).length)))
            look(car.time, flow)
        }
        return Trip(hits, isOut, car.state.place)
    }

    /** Where a car gets through between [from] and [to], from the middle of the road, past everything that stands [beside]. */
    private fun hasWay(from: Double, to: Double, beside: List<Vehicle>, millis: Long): Boolean =
        generateSequence(from + CAR_WIDTH / 2) { it + 0.05 }.takeWhile { it <= to - CAR_WIDTH / 2 }.any { x -> beside.all { gapTo(x, it, millis) > 0 } }

    @Test
    fun `nobody drives a whole race at the far left edge, with every number of lanes and in every traffic`() {
        for (lanes in 1..MOST_LANES) for (density in TrafficDensity.entries - TrafficDensity.NONE) {
            var accidents = 0
            var closed = 0
            val trips = (1..SEEDS).flatMap { seed ->
                listOf(80, 160, 240).map { kmh ->
                    val seen = HashSet<Int>()
                    driveAtTheEdge(seed, density, lanes, kmh) { millis, flow ->
                        for (standing in flow.vehicles.filter { it.isOncoming && it.hasHazards && it.slide?.lasts == 1L && seen.add(it.id) }) {
                            val beside = flow.vehicles.filter { it.slide?.lasts == 1L && abs(it.place - standing.place) < 3 }
                            seen += beside.map { it.id }
                            accidents++
                            if (!hasWay(-railX(lanes), 0.0, beside, millis)) closed++
                            assertTrue(!hasWay(-railX(lanes), -railX(lanes) + CAR_WIDTH + 0.05, beside, millis), "the edge is never free there")
                            assertTrue(beside.all { gapTo(CAR_WIDTH / 2, it, millis) > 0 }, "the own side is free")
                        }
                    }
                }
            }
            val unhurt = trips.count { it.hits.isEmpty() }
            println("RACER edge $lanes lanes $density: ${trips.count { it.isOut }} of ${trips.size} out, ${trips.sumOf { it.hits.size } / trips.size.toDouble()} hits in 3 km, $accidents accidents, $closed close the side")
            assertTrue(unhurt == 0, "$lanes $density: $unhurt got through")
            // In rush hour hardly anybody gets as far as an accident, a few say nothing
            if (accidents >= ENOUGH_ACCIDENTS) assertTrue(closed > accidents / 5 && closed < accidents, "$closed of $accidents")
        }
    }
}
