package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.BOOST_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CAR_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.LANE_CHANGE_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.LaneChange
import com.lerchenflo.schneaggchatv3server.games.live.racer.QUICK_LANE_CHANGE_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.MIN_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.lowestSpeed
import com.lerchenflo.schneaggchatv3server.games.live.racer.RAIL_X
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.TOP_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.Vehicle
import com.lerchenflo.schneaggchatv3server.games.live.racer.VehicleKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.carLength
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

    private val sportsCar = carLength(0)
    private val van = carLength(5)
    private val tractor = carLength(6)

    @Test
    fun `put to the server's place a car keeps its boost, spin and protection, but not its push`() {
        val car = car(speed = 200 * KMH)
        car.advance(3_000, listOf(vehicle(60.0, lane = 1)))
        assertTrue(car.isProtected(car.time))
        val (fill, spin, protection) = Triple(car.boostFill, car.spinUntil, car.protectedUntil)
        car.controls = Controls(steer = 1.0)
        car.pushed(sideways = 6.0, forward = 0.0)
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
        assertEquals(listOf(80, 120, 160, 200, 200), listOf(0L, 2L, 4L, 6L, 9L).map { (lowestSpeed(it * 60_000, isPaceRising = true) / KMH).roundToInt() })
        assertEquals(MIN_SPEED, lowestSpeed(240_000, isPaceRising = false))
        val car = RacerCar(CarState(laneX(1), 0.0, MIN_SPEED, 0.0), sportsCar, startAt = 0, isPaceRising = true)
        car.controls = Controls(hasBrake = true)
        car.advance(120_000, emptyList())
        assertEquals(120.0, car.state.speed / KMH, 0.1)
    }

    private fun car(x: Double = laneX(1), speed: Double = MIN_SPEED, length: Double = sportsCar) = RacerCar(CarState(x, 0.0, speed, 0.0), length)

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
        val toTop = car.secondsUntil { it.speed >= 238 * KMH }
        println("RACER 80 to 160 in $toHalf s, on to 238 in $toTop s")
        assertTrue(toHalf in 2.5..5.0 && toTop in 6.0..16.0 && toTop > toHalf)
        car.advance(car.time + 10_000, emptyList())
        assertEquals(TOP_SPEED, car.state.speed, 0.01)

        car.controls = Controls(hasGas = true, hasBrake = true)
        val braked = car.secondsUntil { it.speed <= MIN_SPEED }
        println("RACER 240 to 80 in $braked s")
        assertTrue(braked in 2.5..5.0, "the brake wins over the gas")
        car.advance(car.time + 3_000, emptyList())
        assertEquals(MIN_SPEED, car.state.speed)
    }

    @Test
    fun `without gas it rolls out slowly`() {
        val car = car(speed = TOP_SPEED)
        val seconds = car.secondsUntil { it.speed <= MIN_SPEED }
        println("RACER rolls from 240 to 80 in $seconds s")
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
        assertEquals(RAIL_X - CAR_WIDTH / 2, car.state.x, 0.01)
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
        val kinds = car.advance(2_000, listOf(beside)).hits.map { it.kind }
        assertEquals(listOf(HitKind.SCRAPE), kinds)
        assertTrue(car.state.x <= beside.xAt(car.time) - (CAR_WIDTH + beside.kind.width) / 2 + 0.01, "nobody gets through its side")
    }

    @Test
    fun `whoever is shoved into an oncoming car from the side is out`() {
        fun kindsAfterPush(sideways: Double): List<HitKind> {
            val coach = vehicle(0.0, lane = 0, isOncoming = true, speed = MIN_SPEED, kind = VehicleKind.COACH)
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
        val car = car(x = near, speed = TOP_SPEED)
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
        assertTrue(car.state.speed > TOP_SPEED + 5)
        car.advance(car.time + 5_000, emptyList())
        assertEquals(TOP_SPEED, car.state.speed, 0.01)
    }

    @Test
    fun `the one who steers harder pushes the other away, from behind the front car gets faster`() {
        val left = CarState(x = 2.0, place = 100.0, speed = 50.0, sideways = 5.0)
        val right = CarState(x = 3.7, place = 101.0, speed = 50.0, sideways = 0.0)
        fun ram(own: CarState, other: CarState) = ram(own, sportsCar, other, sportsCar)
        val push = assertNotNull(ram(left, right))
        assertTrue(push.pushedSideways > 3 && push.ownSideways < 0)
        assertNull(ram(right, left))
        assertNull(ram(left, right.copy(x = 6.0)))
        val both = listOf(ram(left, right.copy(sideways = -5.0)), ram(right.copy(sideways = -5.0), left))
        assertTrue(both.any { it != null }, "head to head somebody is pushed")

        val behind = CarState(x = 5.0, place = 100.0, speed = 60.0, sideways = 0.0)
        val bump = assertNotNull(ram(behind, CarState(5.1, 104.3, 50.0, 0.0)))
        assertTrue(bump.pushedForward > 0 && bump.ownForward < 0)
    }

    @Test
    fun `every car is as long as it looks, and higher numbers start again with the first`() {
        assertEquals(listOf(4.45, 4.01, 4.48, 4.55, 4.95, 6.0, 3.5), (0..6).map(::carLength))
        assertEquals((0..4).map(::carLength), (7..11).map(::carLength))
    }

    @Test
    fun `a van hits what is in front of it earlier than a tractor`() {
        fun hitAt(length: Double) = car(speed = MIN_SPEED, length = length).let { car ->
            val wall = vehicle(60.0, speed = 0.0)
            val hit = car.advance(10_000, listOf(wall)).hits.first()
            hit.at / 1000.0 * MIN_SPEED to 60.0 - (length + wall.kind.length) / 2
        }
        for ((way, expected) in listOf(van, tractor).map(::hitAt)) assertTrue(way in expected - 1.0..expected + 1.0, "$way instead of $expected")
        assertTrue(hitAt(van).first < hitAt(tractor).first - 1)
    }

    @Test
    fun `cars ram each other with the length of both`() {
        val behind = CarState(x = 5.0, place = 100.0, speed = 60.0, sideways = 0.0)
        fun ramsAt(distance: Double, own: Double, other: Double) = ram(behind, own, CarState(5.0, 100.0 + distance, 50.0, 0.0), other) != null
        assertEquals(listOf(true, false), listOf(5.9, 6.1).map { ramsAt(it, van, van) })
        assertEquals(listOf(true, false), listOf(4.7, 4.8).map { ramsAt(it, van, tractor) })
        assertEquals(listOf(true, false), listOf(4.7, 4.8).map { ramsAt(it, tractor, van) })
        assertEquals(listOf(true, false), listOf(3.4, 3.6).map { ramsAt(it, tractor, tractor) })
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
}
