package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.CARS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarValues
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.CrashImpact
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.NORMAL_LANES
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.RoadCurves
import com.lerchenflo.schneaggchatv3server.games.live.racer.TightBend
import com.lerchenflo.schneaggchatv3server.games.live.racer.paceFor
import com.lerchenflo.schneaggchatv3server.games.live.racer.railDamageOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.railX
import com.lerchenflo.schneaggchatv3server.games.live.racer.speedIntoRail
import com.lerchenflo.schneaggchatv3server.games.live.racer.wheelFor
import org.junit.jupiter.api.Test
import kotlin.math.sqrt
import kotlin.test.assertTrue

/** Along the outer rail through a hard bend instead of braking (user 2026-12-28): slowed down hard, a little faster all the same, and paid for with health. */
class RacerRailTest {

    private class Through(val seconds: Double, val inBend: Double, val damage: Int, val slowest: Double)

    /** From 250 m before the [bend] to 250 m behind it, at the full speed the car has there. */
    private fun drive(road: RacerRoad, bend: TightBend, values: CarValues, impact: CrashImpact, brakes: Boolean): Through {
        val rules = RaceRules(road = road, impact = impact)
        val lane = -bend.side * (railX(NORMAL_LANES) - if (brakes) 3.0 else 1.0)
        val car = RacerCar(CarState(lane, bend.from - 250, minOf(values.topSpeed, 200 * KMH), 0.0), values, rules = rules)
        var damage = 0
        var inBend = 0.0
        var slowest = Double.MAX_VALUE
        while (car.state.place < bend.to + 250 && car.time < 120_000) {
            val state = car.state
            val isTooFast = brakes && (0..200 step 3).any { metres ->
                val holds = paceFor(road.bendAt(state.place + metres), values, 0.95)
                state.speed > sqrt(holds * holds + 2 * 10.0 * metres)
            }
            val back = if (brakes) (lane - state.x) * 1.5 else 0.0
            car.controls = Controls(wheelFor(state, back, road.bendAt(state.place), values), hasGas = !isTooFast, hasBrake = isTooFast)
            val rails = car.advance(car.time + 50, emptyList()).hits.count { it.kind == HitKind.RAIL }
            repeat(rails) { damage += railDamageOf(speedIntoRail(state, values, rules.shortcuts), impact) }
            slowest = minOf(slowest, car.state.speed)
            if (car.state.place in bend.from..bend.to) inBend += 0.05
        }
        return Through(car.time / 1000.0, inBend, damage, slowest)
    }

    private fun bendsOf(name: String): List<Pair<RacerRoad, TightBend>> = (1L..12L).mapNotNull { seed ->
        val curves = if (name == "hairpin") RoadCurves.EXTREME else if (name == "tight") RoadCurves.NORMAL else RoadCurves.STRONG
        val road = RacerRoad(seed * 7_919, curves, finish = 5_000.0)
        val bends = generateSequence(road.nextTightBend(300.0, 5_000.0)) { road.nextTightBend(it.to, 5_000.0) }.filter { it.from < 4_300 }
        bends.firstOrNull { it.isSharp == (name == "sharp") || name == "hairpin" }?.let { road to it }
    }

    @Test
    fun `along the rail through a hard bend is slowed down hard and costs health`() {
        val wrong = mutableListOf<String>()
        for (name in listOf("tight", "sharp", "hairpin")) for (impact in CrashImpact.entries) for (model in listOf(0, 2, 5)) {
            val values = CARS[model]
            val bends = bendsOf(name)
            fun all(brakes: Boolean) = bends.map { (road, bend) -> drive(road, bend, values, impact, brakes) }
            val (braked, rail) = all(brakes = true) to all(brakes = false)
            val saved = braked.map { it.seconds }.average() - rail.map { it.seconds }.average()
            val damage = rail.map { it.damage }.average()
            println("RACER rail $name $impact car $model, ${bends.size} bends: saves ${"%.2f".format(saved)} of ${"%.2f".format(braked.map { it.seconds }.average())} s (in the bend ${"%.2f".format(rail.map { it.inBend }.average())} instead of ${"%.2f".format(braked.map { it.inBend }.average())}), costs ${damage.toInt()} of ${values.health} (braking ${braked.map { it.damage }.average().toInt()}), slowest ${(rail.map { it.slowest }.average() / KMH).toInt()} instead of ${(braked.map { it.slowest }.average() / KMH).toInt()} km/h")
            if (name == "tight") continue
            val isHairpin = name == "hairpin"
            if ((impact.damageShare == 0.0 || !isHairpin) && saved > braked.map { it.seconds }.average() * if (isHairpin) 0.2 else 0.15) wrong += "$name $impact $model saves $saved s"
            // At full speed into a hairpin the time saved doesn't matter: nobody survives that often
            if (impact.damageShare > 0 && damage < values.health * if (isHairpin) 0.5 else 0.15 * impact.damageShare) wrong += "$name $impact $model costs only $damage"
        }
        assertTrue(wrong.isEmpty(), "$wrong")
    }
}
