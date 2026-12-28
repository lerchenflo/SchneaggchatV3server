package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.wheelFor
import com.lerchenflo.schneaggchatv3server.games.live.racer.MOST_TURNING_HARD
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.racer.CAR_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.CrashImpact
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.LeaningCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFlow
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFrame
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerMatch
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerMode
import com.lerchenflo.schneaggchatv3server.games.live.racer.TURNED_PAUSE_MS
import com.lerchenflo.schneaggchatv3server.games.live.racer.TrafficDensity
import com.lerchenflo.schneaggchatv3server.games.live.racer.Vehicle
import com.lerchenflo.schneaggchatv3server.games.live.racer.VehicleKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.carOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.laneX
import com.lerchenflo.schneaggchatv3server.games.live.racer.leanOnEachOther
import com.lerchenflo.schneaggchatv3server.games.live.racer.sideOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.turningBy
import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import com.lerchenflo.schneaggchatv3server.util.Json
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sign
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Hit at a rear corner a car turns across the road, and the driver catches it by steering against it (docs/street-race-slide-plan.md). */
class RacerSlideTest {
    private val estate = carOf(2)
    private val speed = 50.0

    @Test
    fun `only a real hit at the rear corner turns a car, and its rear goes away`() {
        fun turning(place: Double, into: Double, faster: Double = 0.0, side: Int = 1, impact: CrashImpact = CrashImpact.HARD, x: Double = CAR_WIDTH - 0.2) =
            turningBy(CarState(-side * x, place, speed + faster, side * into), CarState(0.0, 0.0, speed, 0.0), estate, estate, impact)
        val corner = -3.0
        // Hit from the left the rear goes to the right, so the car points to the left
        assertTrue(turning(corner, into = 6.0) < 0 && turning(corner, into = 6.0, side = -1) > 0)
        assertTrue(turning(corner, into = 0.5, faster = 10.0) < 0, "clearly faster")
        assertEquals(0.0, turning(corner, into = 2.0), "softly")
        assertEquals(0.0, turning(place = 0.0, into = 6.0), "in the middle")
        assertEquals(0.0, turning(place = 3.0, into = 6.0), "at the front")
        assertEquals(0.0, turning(place = -4.4, into = 0.0, faster = 15.0, x = 0.3), "straight from behind")
        assertEquals(0.0, turning(corner, into = 9.0, impact = CrashImpact.NONE))
        val (soft, normal, hard) = listOf(CrashImpact.SOFT, CrashImpact.NORMAL, CrashImpact.HARD).map { abs(turning(corner, into = 7.0, impact = it)) }
        assertTrue(soft < normal && normal < hard)
        assertTrue(abs(turning(corner, into = 20.0, faster = 60.0)) <= MOST_TURNING_HARD)
    }

    @Test
    fun `across the road a car is wider and hits what a straight one would pass`() {
        val truck = Vehicle(7, VehicleKind.TRUCK, isOncoming = false, lane = 2, at = 0, place = 0.0, speed = speed, change = null, look = 0)
        fun hits(turn: Double) = RacerCar(CarState(laneX(1) + 0.3, 0.0, speed, 0.0, turn, turnSpeed = 0.0), estate).advance(100, listOf(truck)).hits.map { it.kind }
        assertEquals(emptyList(), hits(0.0))
        assertEquals(listOf(HitKind.SCRAPE), hits(1.4))
        assertEquals(estate.length, CarState(0.0, 0.0, speed, 0.0, turn = PI / 2).widthOf(estate), 1e-9)
    }

    @Test
    fun `who slides is not leaned on`() {
        fun push(turn: Double): Double {
            val own = LeaningCar(CarState(0.0, 0.0, speed, 5.0, turn = 0.1), estate)
            val other = LeaningCar(CarState(CAR_WIDTH - 0.1, 0.0, speed, 0.0, turn), estate)
            return leanOnEachOther(listOf(own, other), listOf(own to other), 0.05).getValue(other)
        }
        assertTrue(push(0.0) > 0)
        assertEquals(0.0, push(0.5))
    }

    private class Rammed(val rams: List<RacerFrame.Ram>, val driven: List<RacerFrame.Driven>)

    /** A phone stays beside the rear of a computer driver and steers into it, for eight seconds, and goes on alone for some more. */
    private fun ram(seed: Int, impact: CrashImpact): Rammed {
        val (person, other) = ObjectId() to ObjectId()
        var time = 1_000_000L
        var start: RacerFrame.Start? = null
        var isOver = false
        val rams = mutableListOf<RacerFrame.Ram>()
        val driven = mutableListOf<RacerFrame.Driven>()
        val context = object : LiveGameContext {
            override fun broadcast(payload: Any) {
                if (payload is RacerFrame.Start) start = payload
                if (payload is RacerFrame.Ram && payload.fromId == person.toHexString()) rams += payload
                if (payload is RacerFrame.Hit && payload.isOut || payload is RacerFrame.Ram && payload.isOut) isOver = true
            }
            override fun broadcastTo(payload: Any, isFor: (ObjectId) -> Boolean) {
                if (payload is RacerFrame.Driven && payload.userId == other.toHexString()) driven += payload
            }
            override fun send(userId: ObjectId, payload: Any) = Unit
            override fun sendError(userId: ObjectId, code: String, message: String) = Unit
            override fun botSeats(bestFirst: List<ObjectId>): List<BotSeat> = emptyList()
            override fun seatOf(userId: ObjectId) = userId
            override fun isBot(userId: ObjectId) = userId == other
            override fun isHost(userId: ObjectId) = userId == person
            override fun <T> runInBackground(work: () -> T, then: (T) -> Unit) = then(work())
            override fun finish(matchEnd: Any, winnerIds: List<String>, scores: List<ServerScore>, summary: Any) = Unit
            override fun abort(code: String, message: String) = error(message)
        }
        val random = Random(seed)
        val rules = RaceRules(impact = impact)
        val match = RacerMatch(context, listOf(person, other), emptyMap(), RacerMode.FINISH, finish = 5_000.0, RacerFlow(TrafficDensity.LIGHT, random), rules, random, now = { time })
        match.start()
        val startsAt = time + RacerMatch.LEAD_MS
        val mine = start!!.drivers.single { it.userId == person.toHexString() }
        val car = RacerCar(CarState(mine.x, mine.place, mine.speed, 0.0), carOf(mine.model), 0, rules)
        time = startsAt
        var number = 0
        while (time < startsAt + 28_000 && !isOver) {
            time += 50
            val told = driven.lastOrNull()
            if (told != null && time < startsAt + 8_000) {
                val seconds = (time - told.at) / 1000.0
                val (x, place) = told.x + told.sideways * seconds to told.place + told.speed * seconds - 3.0
                val side = sideOf(x, car.state.x)
                val gap = abs(x - car.state.x) - CAR_WIDTH
                val towards = if (gap > 2.5 || rams.isEmpty() || time - rams.last().at > 1_500) side else -side
                car.controls = Controls(wheelFor(car.state, sideways = towards * 9, bend = 0.0, carOf(mine.model)))
                // It wants to stay at the rear corner
                car.pushed(0.0, told.speed - car.state.speed + (place - car.state.place) * 2)
            }
            if (time >= startsAt + 8_000) car.controls = Controls(wheelFor(car.state, sideways = 0.0, bend = 0.0, carOf(mine.model)))
            car.advance(time - startsAt, emptyList())
            if ((time - startsAt) % 100 == 0L) {
                val state = car.state
                match.onInput(person, Json.mapper.readTree("""{"t":"drive","number":${++number},"epoch":0,"at":$time,"x":${state.x},"place":${state.place},"speed":${state.speed},"sideways":${state.sideways},"steer":${car.controls.steer},"gas":false,"brake":false,"turn":${state.turn},"turnSpeed":${state.turnSpeed}}"""))
            }
            match.tick(time)
        }
        return Rammed(rams, driven)
    }

    @Test
    fun `in a race a hit at the rear corner turns the computer driver, it catches the car, and has a pause`() {
        val hard = (1..40).map { ram(it, CrashImpact.HARD) }
        val turned = hard.filter { race -> race.rams.any { it.turning != 0.0 } }
        val most = turned.map { race -> race.driven.maxOf { abs(it.turn) } * 180 / PI }
        println("RACER rear corner: ${turned.size} of ${hard.size} races with a turned car, ${hard.sumOf { it.rams.size }} rams, ${hard.sumOf { race -> race.rams.count { it.turning != 0.0 } }} of them turn, up to ${most.maxOrNull()?.toInt()} degrees, ${most.average().toInt()} on average")
        assertTrue(turned.size >= 10, "${turned.size}")
        assertTrue(most.max() > 40)
        for (race in turned) {
            val at = race.rams.filter { it.turning != 0.0 }.map { it.at }
            assertTrue(at.zipWithNext().all { (one, next) -> next - one >= TURNED_PAUSE_MS }, "$at")
            val later = race.driven.filter { it.at > at.last() + 15_000 }
            assertTrue(later.all { abs(it.turn) < PI / 2 }, "it is back in the direction of the race: ${later.filter { abs(it.turn) >= PI / 2 }.map { listOf(it.at - at.last(), it.x, it.speed, it.turn, it.steer, it.brake) }}")
        }
        val none = (1..15).map { ram(it, CrashImpact.NONE) }
        assertTrue(none.all { race -> race.rams.all { it.turning == 0.0 } && race.driven.all { abs(it.turn) < 0.5 } })
    }
}
