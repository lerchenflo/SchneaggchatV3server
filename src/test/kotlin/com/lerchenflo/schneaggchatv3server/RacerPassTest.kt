package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.FIRST_MOTORCYCLE
import com.lerchenflo.schneaggchatv3server.games.live.racer.paceFor
import com.lerchenflo.schneaggchatv3server.games.live.racer.CARS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.MOST_LANES
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerBot
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerBotLevel
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCharacter
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerSkill
import com.lerchenflo.schneaggchatv3server.games.live.racer.RoadCurves
import com.lerchenflo.schneaggchatv3server.games.live.racer.START_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.laneX
import com.lerchenflo.schneaggchatv3server.games.live.racer.railX
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.sign
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The curves EXTREME: up a mountain, with one hairpin after the other. */
class RacerPassTest {

    private companion object {
        const val FINISH = 5_000.0
    }

    private fun pass(seed: Int, lanes: Int = 3, finish: Double? = FINISH) = RacerRoad(seed * 7_919L, RoadCurves.EXTREME, finish, lanes)

    @Test
    fun `a pass has hairpins, to the right and to the left in turn, and goes up and down`() {
        for (lanes in 1..MOST_LANES) for (finish in listOf(3_000.0, 5_000.0, 8_000.0, null)) for (seed in 1..40) {
            val road = pass(seed, lanes, finish)
            val end = finish ?: 120_000.0
            assertTrue(road.hairpins.size >= end / 520, "$lanes lanes to $finish: ${road.hairpins.size}")
            assertTrue(road.hairpins.all { it.isSharp && it.radius > railX(lanes) && it.to <= end - 120 })
            road.hairpins.zipWithNext { one, next ->
                assertEquals(-one.side, next.side)
                assertTrue(next.from - one.to in 150.0..390.0, "${next.from - one.to}")
            }
            assertEquals(0, road.detours.size)
            for (place in 200..(end.toInt() - 1) step 50) {
                val isBesideWay = road.passWays.any { place > it.from - 40 && place < it.to + 40 }
                // On a top and in a valley it goes over from the one to the other, always in a hairpin
                val isInHairpin = road.hairpins.any { place.toDouble() in it.from..it.to }
                val steep = abs(road.slopeAt(place.toDouble()))
                assertTrue(steep <= 0.13 + 1e-9 && (isInHairpin || steep >= (if (isBesideWay) 0.045 else 0.13) - 1e-9), "$place: $steep")
            }
            val slopes = (200..(end.toInt() - 1) step 50).map { road.slopeAt(it.toDouble()) }
            if (end >= 5_000) assertTrue(slopes.any { it > 0.04 } && slopes.any { it < -0.04 }, "$lanes lanes to $finish, seed $seed")
        }
    }

    @Test
    fun `every car gets around the narrowest hairpin slowly, and none at 100`() {
        for (lanes in 1..MOST_LANES) for ((model, values) in CARS.withIndex()) {
            val most = paceFor(1.0 / pass(1, lanes).hairpins.minOf { it.radius }, values) / KMH
            println("RACER pass, $lanes lanes, car $model: holds up to ${most.toInt()} km/h")
            // A motorcycle turns quicker than any car, so it may get around at 100
            assertTrue(most >= 30 && (most < 100 || model >= FIRST_MOTORCYCLE), "$lanes lanes, car $model: $most")
        }
    }

    @Test
    fun `computer drivers brake for the hairpins and stay on the road`() {
        var worst = 0.0
        for (level in RacerBotLevel.entries) for (lanes in 1..MOST_LANES) {
            var bends = 0
            var rails = 0
            val seconds = mutableListOf<Double>()
            for (seed in 1..14) for (character in RacerCharacter.entries) {
                val road = pass(seed, lanes)
                val rules = RaceRules(lanes = lanes, road = road)
                val values = CARS[seed % CARS.size]
                val bot = RacerBot(RacerSkill.random(character, Random(seed), level), Random(seed), values, rules)
                val car = RacerCar(CarState(laneX(0), 0.0, START_SPEED, 0.0), values, rules = rules)
                val railAt = mutableListOf<Double>()
                while (car.state.place < FINISH) {
                    car.controls = bot.decide(car.time, car.state, emptyList())
                    if (car.advance(car.time + 50, emptyList()).hits.any { it.kind == HitKind.RAIL }) railAt += car.state.place
                    assertTrue(car.time < 900_000, "$level $character $seed: only ${car.state.place} m")
                }
                bends += road.hairpins.size
                rails += road.hairpins.count { bend -> railAt.any { it in bend.from..bend.to + 60 } }
                seconds += car.time / 1000.0
            }
            println("RACER pass, computer drivers $level, $lanes lanes: rail in ${rails * 100 / bends} % of the hairpins, 5 km in ${seconds.average().toInt()} s")
            worst = maxOf(worst, rails.toDouble() / bends)
        }
        assertTrue(worst < 0.25, "$worst")
    }

    @Test
    fun `whoever does not steer is at the outer rail`() {
        val road = pass(3)
        val bend = road.hairpins.first()
        val car = RacerCar(CarState(0.0, bend.from, 60 * KMH, 0.0), CARS[0], rules = RaceRules(road = road))
        car.controls = Controls(hasGas = true)
        car.advance(4_000, emptyList())
        assertEquals(-bend.side.toDouble(), sign(car.state.x))
        assertTrue(abs(car.state.x) > railX(3) - 2, "${car.state.x}")
    }
}
