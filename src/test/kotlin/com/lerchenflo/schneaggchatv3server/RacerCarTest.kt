package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.CrashImpact
import com.lerchenflo.schneaggchatv3server.games.live.racer.NORMAL_LANES
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.ASIDE_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.Aside
import com.lerchenflo.schneaggchatv3server.games.live.racer.BOOST_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CARS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CAR_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarValues
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.LANE_CHANGE_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.LaneChange
import com.lerchenflo.schneaggchatv3server.games.live.racer.QUICK_LANE_CHANGE_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.MIN_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.START_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.lowestSpeed
import com.lerchenflo.schneaggchatv3server.games.live.racer.railX
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.Vehicle
import com.lerchenflo.schneaggchatv3server.games.live.racer.VehicleKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.carOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.damageOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.isDeadly
import com.lerchenflo.schneaggchatv3server.games.live.racer.isLevel
import com.lerchenflo.schneaggchatv3server.games.live.racer.gapTo
import com.lerchenflo.schneaggchatv3server.games.live.racer.laneX
import com.lerchenflo.schneaggchatv3server.games.live.racer.ram
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The car of the street race (docs/live-racer-frames.md): pedals, steering, hits, close passes and rams. */
class RacerCarTest {

    @Test
    fun `put to the server's place a car keeps its boost, spin and protection, but not its push`() {
        val car = car(speed = 200 * KMH)
        car.advance(2_000, listOf(vehicle(60.0, lane = 1)))
        assertTrue(car.isProtected(car.time))
        car.controls = Controls(steer = 1.0)
        car.pushed(sideways = 6.0, forward = 0.0)
        val (fill, spin, protection) = Triple(car.boostFill, car.spinUntil, car.protectedUntil)
        car.advance(car.time + 50, emptyList())
        car.controls = Controls()
        car.putTo(CarState(laneX(0), 500.0, 100 * KMH, sideways = 4.0), at = 2_500)
        assertEquals(CarState(laneX(0), 500.0, 100 * KMH, sideways = 0.0), car.state)
        assertEquals(2_500, car.time)
        assertEquals(Triple(fill, spin, protection), Triple(car.boostFill, car.spinUntil, car.protectedUntil))
        car.advance(2_600, emptyList())
        assertEquals(laneX(0), car.state.x, 0.001)
    }

    @Test
    fun `without a line the lowest speed rises, the same for everybody`() {
        assertEquals(listOf(20, 90, 160, 160, 160), listOf(0L, 2L, 4L, 6L, 9L).map { (lowestSpeed(it * 60_000, isPaceRising = true) / KMH).roundToInt() })
        assertEquals(MIN_SPEED, lowestSpeed(240_000, isPaceRising = false))
        val car = RacerCar(CarState(laneX(1), 0.0, MIN_SPEED, 0.0), estate, startAt = 0, RaceRules(isPaceRising = true))
        car.controls = Controls(hasBrake = true)
        car.advance(120_000, emptyList())
        assertEquals(90.0, car.state.speed / KMH, 0.1)
    }

    private val estate = carOf(2)

    private fun car(x: Double = laneX(1), speed: Double = START_SPEED, values: CarValues = estate) = RacerCar(CarState(x, 0.0, speed, 0.0), values)

    private fun vehicle(place: Double, lane: Int = 1, isOncoming: Boolean = false, speed: Double = 60 * KMH, kind: VehicleKind = VehicleKind.SMALL_CAR, change: LaneChange? = null) =
        Vehicle(7, kind, isOncoming, lane, at = 0, place, speed, change, look = 0)

    /** Seconds until [isThere]. */
    private fun RacerCar.secondsUntil(isThere: (CarState) -> Boolean): Double {
        val begin = time
        while (!isThere(state)) {
            check(time - begin < 60_000) { "never: $state" }
            advance(time + 10, emptyList())
        }
        return (time - begin) / 1000.0
    }

    @Test
    fun `the gas is strong at first and slow near the top, and nobody gets below the lowest speed`() {
        val car = car()
        car.controls = Controls(hasGas = true)
        val toHalf = car.secondsUntil { it.speed >= 160 * KMH }
        val toTop = car.secondsUntil { it.speed >= estate.topSpeed - 2 * KMH }
        println("RACER 80 to 160 in $toHalf s, on to the top in $toTop s")
        assertTrue(toHalf in 2.5..5.0 && toTop in 6.0..16.0 && toTop > toHalf)
        car.advance(car.time + 10_000, emptyList())
        assertEquals(estate.topSpeed, car.state.speed, 0.01)

        car.controls = Controls(hasGas = true, hasBrake = true)
        val braked = car.secondsUntil { it.speed <= START_SPEED }
        println("RACER from the top to 80 in $braked s")
        assertTrue(braked in 2.5..5.0, "the brake wins over the gas")
        car.advance(car.time + 3_000, emptyList())
        assertEquals(MIN_SPEED, car.state.speed)
    }

    @Test
    fun `without gas it rolls out slowly`() {
        val car = car(speed = estate.topSpeed)
        val seconds = car.secondsUntil { it.speed <= START_SPEED }
        println("RACER rolls from the top to 80 in $seconds s")
        assertTrue(seconds in 10.0..25.0)
    }

    @Test
    fun `a lane change takes about half a second, and the rail holds`() {
        val car = car(x = laneX(0), speed = 160 * KMH)
        car.controls = Controls(steer = 1.0)
        val seconds = car.secondsUntil { it.x >= laneX(1) }
        println("RACER one lane in $seconds s")
        assertTrue(seconds in 0.3..0.9)
        val events = car.advance(car.time + 5_000, emptyList())
        assertEquals(listOf(HitKind.RAIL), events.hits.map { it.kind }, "leaning on the rail is one hit")
        assertEquals(railX(NORMAL_LANES) - CAR_WIDTH / 2, car.state.x, 0.01)
    }

    @Test
    fun `an oncoming car ends the race, one of the own side costs speed once`() {
        val out = car(x = laneX(1, isOncoming = true)).advance(10_000, listOf(vehicle(300.0, isOncoming = true)))
        assertEquals(listOf(HitKind.HEAD_ON), out.hits.map { it.kind })

        val car = car(speed = 150 * KMH)
        val hit = car.advance(20_000, listOf(vehicle(60.0, kind = VehicleKind.VAN)))
        assertEquals(listOf(HitKind.REAR), hit.hits.map { it.kind }, "nobody hits the same van twice while driving through it")
        assertEquals(MIN_SPEED, car.state.speed)
    }

    @Test
    fun `the protection after a hit does not help against oncoming cars`() {
        val car = car(x = 0.0, speed = 150 * KMH)
        val own = vehicle(20.0, lane = 0)
        val oncoming = vehicle(100.0, lane = 0, isOncoming = true).copy(id = 8)
        car.controls = Controls(steer = -0.2)
        val kinds = car.advance(6_000, listOf(own, oncoming)).hits.map { it.kind }
        assertEquals(HitKind.HEAD_ON, kinds.last(), "$kinds")
    }

    @Test
    fun `from the side it is only a scrape`() {
        val car = car(x = laneX(0), speed = 60 * KMH + 5)
        car.controls = Controls(steer = 1.0)
        val beside = vehicle(0.0, lane = 1, speed = car.state.speed)
        val kinds = mutableListOf<HitKind>()
        // It loses speed and falls back: behind the other one it may get into that lane
        while (car.time < 2_000 && isLevel(car.state.place, estate.length, beside, car.time)) {
            kinds += car.advance(car.time + 20, listOf(beside)).hits.map { it.kind }
            if (isLevel(car.state.place, estate.length, beside, car.time)) assertTrue(gapTo(car.state.x, beside, car.time) >= -0.01 || car.time < 200, "nobody gets through its side")
        }
        assertEquals(listOf(HitKind.SCRAPE), kinds)
    }

    @Test
    fun `whoever is shoved into an oncoming car from the side is out`() {
        fun kindsAfterPush(sideways: Double): List<HitKind> {
            val coach = vehicle(0.0, lane = 0, isOncoming = true, speed = START_SPEED, kind = VehicleKind.COACH)
            val car = car(x = coach.xAt(0) + (CAR_WIDTH + coach.kind.width) / 2 + 0.02)
            car.pushed(-sideways, 0.0)
            return car.advance(1_000, listOf(coach)).hits.map { it.kind }
        }
        assertEquals(HitKind.HEAD_ON, kindsAfterPush(9.0).last())
        assertEquals(listOf(HitKind.SCRAPE), kindsAfterPush(2.0))
    }

    @Test
    fun `a second vehicle does not hit when the protection ends inside it`() {
        val car = car(speed = 150 * KMH)
        val first = vehicle(30.0)
        val second = vehicle(40.0, speed = 50 * KMH).copy(id = 8)
        val hits = car.advance(8_000, listOf(first, second)).hits
        assertEquals(listOf(HitKind.REAR), hits.map { it.kind })
    }

    @Test
    fun `close passes fill the boost, and only a full one can be used`() {
        val near = laneX(1) - (CAR_WIDTH + VehicleKind.SMALL_CAR.width) / 2 - 0.4
        val car = car(x = near, speed = estate.topSpeed)
        assertFalse(car.boost())
        val vehicles = (1..8).map { vehicle(it * 60.0).copy(id = it) }
        car.controls = Controls(hasGas = true)
        val passes = car.advance(14_000, vehicles).closePasses
        assertEquals(8, passes.size)
        assertTrue(passes.all { abs(it.gap - 0.4) < 0.01 })
        assertEquals(1.0, car.boostFill)
        assertTrue(car.boost())
        car.advance(car.time + BOOST_MS, emptyList())
        println("RACER boost ends at ${car.state.speed / KMH} km/h")
        assertTrue(car.state.speed > estate.topSpeed + 5)
        car.advance(car.time + 5_000, emptyList())
        assertEquals(estate.topSpeed, car.state.speed, 0.01)
    }

    @Test
    fun `the one who steers harder pushes the other away, from behind the front car gets faster`() {
        val left = CarState(x = 2.0, place = 100.0, speed = 50.0, sideways = 5.0)
        val right = CarState(x = 3.7, place = 101.0, speed = 50.0, sideways = 0.0)
        val push = assertNotNull(ram(left, right, estate, estate))
        assertTrue(push.pushedSideways > 3 && push.ownSideways < 0)
        assertNull(ram(right, left, estate, estate))
        assertNull(ram(left, right.copy(x = 6.0), estate, estate))
        val both = listOf(ram(left, right.copy(sideways = -5.0), estate, estate), ram(right.copy(sideways = -5.0), left, estate, estate))
        assertTrue(both.any { it != null }, "head to head somebody is pushed")

        val behind = CarState(x = 5.0, place = 100.0, speed = 60.0, sideways = 0.0)
        val bump = assertNotNull(ram(behind, CarState(5.1, 104.3, 50.0, 0.0), estate, estate))
        assertTrue(bump.pushedForward > 0 && bump.ownForward < 0)
    }

    @Test
    fun `a vehicle changes its lane smoothly with the indicator on before`() {
        val changing = vehicle(100.0, lane = 1, change = LaneChange(at = 3_000, to = 0))
        assertFalse(changing.isIndicating(1_400))
        assertTrue(changing.isIndicating(1_600) && changing.isIndicating(4_000))
        assertEquals(laneX(1), changing.xAt(3_000))
        assertEquals(laneX(0), changing.xAt(3_000 + LANE_CHANGE_MS))
        assertEquals(setOf(0, 1), changing.lanesFrom(2_000))
        assertEquals(setOf(0), changing.lanesFrom(3_000 + LANE_CHANGE_MS))
        val quick = changing.copy(change = LaneChange(at = 3_000, to = 0, lasts = QUICK_LANE_CHANGE_MS))
        assertEquals(laneX(0), quick.xAt(3_000 + QUICK_LANE_CHANGE_MS))
        assertTrue(quick.xAt(4_000) < changing.xAt(4_000))
    }

    @Test
    fun `a light hit from behind costs little, a hard one much, on a smooth line`() {
        val after = (90..230 step 20).map { kmh ->
            val car = car(speed = kmh * KMH)
            val hits = car.advance(300, listOf(vehicle(4.3, speed = 85 * KMH))).hits
            Triple(hits.single().strength, car.state.speed / KMH, car.spinUntil - car.time)
        }
        println("RACER hit into 85 km/h: ${after.map { (strength, kmh, spin) -> "%.2f -> %.0f km/h, spin %d".format(strength, kmh, spin) }}")
        assertEquals(after.map { it.first }.sorted(), after.map { it.first })
        assertTrue(after.first().third <= 0 && after.last().third > 500)
    }

    @Test
    fun `an oncoming car is only the end when enough of the own car is in its way`() {
        fun hitWith(covered: Double): Pair<Boolean, Double> {
            val oncoming = vehicle(100.0, lane = 0, isOncoming = true)
            val car = car(x = oncoming.xAt(0) + (CAR_WIDTH + oncoming.kind.width) / 2 - covered, speed = 200 * KMH)
            val hits = car.advance(4_000, listOf(oncoming)).hits.filter { it.kind == HitKind.HEAD_ON }
            assertEquals(1, hits.size, "$covered: grazing it once is one hit")
            return isDeadly(HitKind.HEAD_ON, hits.single().strength, CrashImpact.HARD) to car.state.speed
        }
        assertTrue(hitWith(1.2).first)
        val (isDeadly, speed) = hitWith(0.6)
        assertFalse(isDeadly)
        assertTrue(speed < 150 * KMH)
    }

    /** User 2026-12-28: only a crash that is too fast is the end, a slow one costs speed and health and the car gets out of the way. */
    @Test
    fun `a slow head-on crash is survived, a fast one is the end`() {
        for (kind in listOf(VehicleKind.SMALL_CAR, VehicleKind.VAN, VehicleKind.TRUCK)) for ((own, other, isTheEnd) in listOf(Triple(28, 80, false), Triple(60, 40, false), Triple(60, 80, true), Triple(200, 90, true))) {
            val oncoming = vehicle(60.0, lane = 0, isOncoming = true, speed = other * KMH, kind = kind)
            val car = car(x = oncoming.xAt(0), speed = own * KMH)
            val hit = car.advance(6_000, listOf(oncoming)).hits.single { it.kind == HitKind.HEAD_ON }
            assertEquals(isTheEnd, isDeadly(HitKind.HEAD_ON, hit.strength, CrashImpact.NORMAL), "$own against $other: ${hit.strength}")
            val damage = damageOf(HitKind.HEAD_ON, hit.strength, CrashImpact.NORMAL)
            println("RACER head-on $own against $other km/h, $kind: strength ${"%.2f".format(hit.strength)}, damage $damage")
            if (!isTheEnd) assertTrue(damage in 5..60, "$damage")
        }
    }

    @Test
    fun `every car has its own top speed, and a heavy one is pushed less`() {
        val tops = CARS.map { values -> car(values = values).also { it.controls = Controls(hasGas = true); it.advance(90_000, emptyList()) }.state.speed / KMH }
        assertEquals(listOf(260, 220, 252, 222, 225, 218, 192), tops.map { it.roundToInt() })
        val left = CarState(x = 2.0, place = 100.0, speed = 50.0, sideways = 5.0)
        val right = CarState(x = 3.7, place = 101.0, speed = 50.0, sideways = 0.0)
        val (van, tractor) = carOf(5) to carOf(6)
        assertTrue(ram(left, right, van, tractor)!!.pushedSideways > ram(left, right, tractor, van)!!.pushedSideways * 1.5)
        assertEquals(carOf(2), carOf(57))
    }

    @Test
    fun `a vehicle moves aside softly, away from the middle on both sides`() {
        val own = vehicle(100.0, lane = 1).copy(aside = Aside(at = 1_000, from = 0.0, to = 0.8))
        assertEquals(laneX(1), own.xAt(1_000))
        assertEquals(laneX(1) + 0.8, own.xAt(1_000 + ASIDE_MS), 0.001)
        assertEquals(-laneX(1) - 0.8, own.copy(isOncoming = true).xAt(1_000 + ASIDE_MS), 0.001)
    }
}
