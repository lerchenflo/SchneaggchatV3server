package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.CARS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.MIN_SPEED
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
import com.lerchenflo.schneaggchatv3server.games.live.racer.lowestSpeed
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
    fun `a pass has only hairpins, to the right and to the left in turn, and climbs all the way`() {
        for (lanes in 1..MOST_LANES) for (finish in listOf(3_000.0, 5_000.0, 8_000.0, null)) for (seed in 1..40) {
            val road = pass(seed, lanes, finish)
            val end = finish ?: 40_000.0
            assertTrue(road.hairpins.size >= end / 350, "$lanes lanes to $finish: ${road.hairpins.size}")
            assertTrue(road.hairpins.all { it.isSharp && it.radius > railX(lanes) && it.to <= end - 120 })
            road.hairpins.zipWithNext { one, next ->
                assertEquals(-one.side, next.side)
                assertTrue(next.from - one.to in 150.0..250.0, "${next.from - one.to}")
            }
            assertEquals(0, road.detours.size)
            for (place in 200..(end.toInt() - 1) step 50) assertEquals(0.13, road.slopeAt(place.toDouble()), 1e-9)
        }
    }

    /** Along the road and back, whatever else it does. */
    @Test
    fun `the lowest speed lets everybody brake for a hairpin`() {
        for (seed in 1..20) {
            val road = pass(seed, finish = null)
            val rules = RaceRules(isPaceRising = true, road = road)
            for (millis in listOf(0L, 60_000L, 240_000L)) {
                val speeds = (0..5_000).map { rules.lowestAt(millis, it.toDouble()) }
                assertTrue(speeds.all { it in MIN_SPEED..lowestSpeed(millis, isPaceRising = true) })
                // From meter to meter, less than what the brake can do
                speeds.zipWithNext { one, next -> assertTrue((one * one - next * next) / 2 <= 6.1, "$one $next") }
                for (bend in road.hairpins.takeWhile { it.to < 5_000 }) assertTrue(speeds[((bend.from + bend.to) / 2).toInt()] <= 28 * KMH + 1e-9)
            }
        }
    }

    /** The wheel as far as it goes when the car is on the outer side of its lane. Null: it hit the rail. */
    private fun farthestIn(speed: Double, model: Int, lanes: Int): Double? {
        val road = pass(1, lanes)
        val bend = road.hairpins.first()
        val start = laneX(0)
        val car = RacerCar(CarState(start, bend.from - 1, speed, 0.0), CARS[model], rules = RaceRules(lanes = lanes, road = road))
        var farthest = 0.0
        while (car.state.place < bend.to) {
            val outside = (car.state.x + car.state.sideways * 0.15 - start) * -bend.side
            car.controls = Controls(steer = bend.side * (outside / 0.5).coerceIn(-1.0, 1.0), hasGas = car.state.speed < speed)
            if (car.advance(car.time + 10, emptyList()).hits.any { it.kind == HitKind.RAIL }) return null
            farthest = maxOf(farthest, abs(car.state.x - start))
        }
        return farthest
    }

    @Test
    fun `every car gets around a hairpin at the lowest speed there, and none at 60`() {
        for (lanes in 1..MOST_LANES) for (model in CARS.indices) {
            val most = (28..80).takeWhile { speed -> farthestIn(speed * KMH, model, lanes).let { it != null && it < 1.5 } }.lastOrNull()
            println("RACER pass, $lanes lanes, car $model: stays in its lane up to $most km/h")
            assertTrue(most != null && most in 28..59, "$lanes lanes, car $model: $most")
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
        while (car.state.place < bend.to - 5) car.advance(car.time + 10, emptyList())
        assertEquals(-bend.side.toDouble(), sign(car.state.x))
        assertTrue(abs(car.state.x) > railX(3) - 2, "${car.state.x}")
    }
}
