package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.racer.CAR_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarValues
import com.lerchenflo.schneaggchatv3server.games.live.racer.Controls
import com.lerchenflo.schneaggchatv3server.games.live.racer.HitKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.LeaningCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.NORMAL_LANES
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerCar
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFlow
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFrame
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerMatch
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerMode
import com.lerchenflo.schneaggchatv3server.games.live.racer.TrafficDensity
import com.lerchenflo.schneaggchatv3server.games.live.racer.carOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.leanOnEachOther
import com.lerchenflo.schneaggchatv3server.games.live.racer.railX
import com.lerchenflo.schneaggchatv3server.games.live.racer.sideOf
import com.lerchenflo.schneaggchatv3server.games.live.racer.sidewaysFor
import com.lerchenflo.schneaggchatv3server.games.live.racer.wheelFor
import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import com.lerchenflo.schneaggchatv3server.util.Json
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.asin
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Somebody steers into another car and keeps on: the other one gives way evenly. */
class RacerLeanTest {
    private val estate = carOf(2)
    private val speed = 40.0

    private companion object {
        const val MOST_SHOVED = 2.0
    }

    private val rail = railX(NORMAL_LANES) - CAR_WIDTH / 2

    private fun car(x: Double, steer: Double, sideways: Double = 0.0, place: Double = 0.0) = LeaningCar(CarState(x, place, speed, sideways, turn = asin(wantedBy(steer) / speed)), estate)

    private fun lean(own: LeaningCar, other: LeaningCar) = leanOnEachOther(listOf(own, other), listOf(own to other), seconds = 0.05).getValue(own)

    private class Racer(x: Double, private val steer: Double, val model: Int = 2) {
        val car = RacerCar(CarState(x, 0.0, 40.0, 0.0), carOf(model))

        /** Points where it wants to go, however it is pushed. */
        fun steer() {
            car.controls = Controls(wheelFor(car.state, sidewaysFor(steer, 40.0, carOf(model)), bend = 0.0, carOf(model)), hasGas = car.state.speed < 40)
        }
        val x: Double get() = car.state.x
        val sideways: Double get() = car.state.sideways
    }

    /** All of them driven by the server and touching from the start, next to each other. How often each one hits the rail. */
    private fun drive(vararg racers: Racer, ticks: Int = 40, look: () -> Unit = {}): List<Int> {
        val hits = IntArray(racers.size)
        for (tick in 1..ticks) {
            racers.forEach { it.steer() }
            racers.forEachIndexed { index, it -> hits[index] += it.car.advance(tick * 50L, emptyList()).hits.count { hit -> hit.kind == HitKind.RAIL } }
            val cars = racers.map { LeaningCar(it.car.state, carOf(it.model), isBlockedLeft = it.x <= -rail + 0.05, isBlockedRight = it.x >= rail - 0.05) }
            val pushes = leanOnEachOther(cars, cars.zipWithNext(), seconds = 0.05)
            racers.forEachIndexed { index, it -> it.car.pushed(pushes.getValue(cars[index]), 0.0) }
            look()
        }
        return hits.toList()
    }

    private fun wantedBy(steer: Double, model: Int = 2) = sidewaysFor(steer, speed, carOf(model))

    @Test
    fun `both go the same way, nearer to that of the heavier car, and never turn back`() {
        // An estate against another one, the heavy van and the light tractor
        for (model in listOf(2, 5, 6)) {
            val (pushing, pushed) = Racer(-6.0, 0.5) to Racer(-6.0 + CAR_WIDTH, 0.0, model)
            val places = mutableListOf<Pair<Double, Double>>()
            drive(pushing, pushed) { places += pushing.x to pushed.x }
            val shared = minOf(MOST_SHOVED, wantedBy(0.5) * estate.weight / (estate.weight + carOf(model).weight))
            assertEquals(shared, sidewaysOf(places.map { it.second }), 0.5, "$model")
            assertEquals(sidewaysOf(places.map { it.first }), sidewaysOf(places.map { it.second }), 0.4, "$model")
            assertTrue(places.map { it.second }.zipWithNext().all { (one, next) -> next > one - 0.01 }, "$places")
            assertTrue(CAR_WIDTH - (pushed.x - pushing.x) in 0.0..0.5, "$model")
        }
    }

    /** In the last second, from tick to tick a push fades and comes again. */
    private fun sidewaysOf(places: List<Double>): Double = places.last() - places[places.size - 21]

    @Test
    fun `pushed into a third car all three go the same way`() {
        val racers = listOf(Racer(-6.0, 1.0), Racer(-6.0 + CAR_WIDTH, 0.0), Racer(-6.0 + 2 * CAR_WIDTH, 0.0))
        val places = racers.map { mutableListOf<Double>() }
        drive(*racers.toTypedArray()) { racers.zip(places) { racer, its -> its += racer.x } }
        val speeds = places.map(::sidewaysOf)
        assertTrue(speeds.all { it > 0.8 } && speeds.max() - speeds.min() < 0.6, "$speeds")
        assertTrue(racers.zipWithNext().all { (one, next) -> next.x - one.x > CAR_WIDTH - 0.6 }, "${racers.map { it.x }}")
    }

    @Test
    fun `against the rail nobody goes sideways any more, and it is not hit again and again`() {
        for (count in 2..3) {
            val racers = (0 until count).map { Racer(rail - 3.0 - (count - 1 - it) * CAR_WIDTH, if (it == 0) 1.0 else 0.0) }
            val hits = drive(*racers.toTypedArray(), ticks = 120)
            assertTrue(hits.all { it <= 2 }, "$hits")
            assertTrue(racers.all { abs(it.sideways) < 0.6 }, "${racers.map { it.sideways }}")
            assertTrue(racers.last().x > rail - 0.3 && racers.zipWithNext().all { (one, next) -> next.x - one.x > CAR_WIDTH - 1.2 }, "${racers.map { it.x }}")
        }
    }

    @Test
    fun `who steers away is free, and nobody is pulled along`() {
        val (left, right) = Racer(0.0, -0.5) to Racer(CAR_WIDTH, 0.5)
        drive(left, right, ticks = 20)
        assertEquals(wantedBy(0.5), right.sideways, 0.4)
        assertEquals(-wantedBy(0.5), left.sideways, 0.4)
        val (still, leaving) = Racer(0.0, 0.0) to Racer(CAR_WIDTH, 0.5)
        drive(still, leaving, ticks = 20)
        assertTrue(still.x in -0.1..0.01, "${still.x}")
    }

    @Test
    fun `only away from the other car, and only side by side`() {
        for (steer in listOf(-1.0, 0.0, 1.0)) for (sideways in listOf(-20.0, 0.0, 20.0)) for (gap in listOf(-0.5, 0.0, 0.5)) {
            assertTrue(lean(car(3.0, steer, sideways), car(3.0 + CAR_WIDTH + gap, -steer)) in -4.06..0.0)
            assertTrue(lean(car(3.0 + CAR_WIDTH + gap, steer, sideways), car(3.0, -steer)) in 0.0..4.06)
        }
        assertEquals(0.0, lean(car(3.0, 1.0, 8.0), car(3.0 + CAR_WIDTH + 0.7, 0.0)), 1e-9, "too far away")
        assertEquals(0.0, lean(car(3.0, 1.0, 8.0), car(3.2, 0.0, place = estate.length - 0.1)), 1e-9, "one behind the other")
        assertEquals(0.0, lean(car(3.0, 1.0, 8.0), car(4.5, 0.0, place = estate.length + 0.1)), 1e-9, "not level")
    }

    /** As the app does it for the own car, see limited in its PlayerContacts: nobody steers right through a car beside them, that one is to the [side]. */
    private fun limited(car: CarState, other: CarState, side: Double, controls: Controls, values: CarValues): Controls {
        if (car.isDrifting || car.isSliding || car.forward <= 0) return controls
        val most = wheelFor(car, other.sideways + side * 2.0, bend = 0.0, values)
        return controls.copy(steer = if (side > 0) minOf(controls.steer, most) else maxOf(controls.steer, most))
    }

    private class Lean(val seconds: Double, val turns: Int, val moved: Double, val deepest: Double, val deepestLater: Double, val hits: Int, val rams: Int)

    /**
     * Somebody whose phone does its own part drives beside a computer driver, steers into it with [steer] for some seconds, and tells it like a phone.
     * [isSilent]: the other one is a person whose phone says nothing any more.
     */
    private fun leanOnSomebody(seed: Int, steer: Double, isSilent: Boolean): Lean {
        val (person, other) = ObjectId() to ObjectId()
        var time = 1_000_000L
        var start: RacerFrame.Start? = null
        var told: RacerFrame.Driven? = null
        val sideways = mutableListOf<Double>()
        var hits = 0
        var rams = 0
        val context = object : LiveGameContext {
            override fun broadcast(payload: Any) {
                if (payload is RacerFrame.Start) start = payload
                // Any crash is the end of the look
                if (payload is RacerFrame.Hit || payload is RacerFrame.Ram && payload.isOut) hits++
                if (payload is RacerFrame.Ram && payload.counts) rams++
            }
            override fun broadcastTo(payload: Any, isFor: (ObjectId) -> Boolean) {
                if (payload is RacerFrame.Driven && payload.userId == other.toHexString()) told = payload
            }
            override fun send(userId: ObjectId, payload: Any) = Unit
            override fun sendError(userId: ObjectId, code: String, message: String) = error("$code $message")
            override fun botSeats(bestFirst: List<ObjectId>): List<BotSeat> = emptyList()
            override fun seatOf(userId: ObjectId) = userId
            override fun isBot(userId: ObjectId) = userId == other && !isSilent
            override fun isHost(userId: ObjectId) = userId == person
            override fun <T> runInBackground(work: () -> T, then: (T) -> Unit) = then(work())
            override fun finish(matchEnd: Any, winnerIds: List<String>, scores: List<ServerScore>, summary: Any) = Unit
            override fun abort(code: String, message: String) = error(message)
        }
        val random = Random(seed)
        val match = RacerMatch(context, listOf(person, other), emptyMap(), RacerMode.FINISH, finish = 5_000.0, RacerFlow(TrafficDensity.LIGHT, random), RaceRules(), random, now = { time })
        match.start()
        val startsAt = time + RacerMatch.LEAD_MS
        fun placeOf(id: ObjectId) = start!!.drivers.single { it.userId == id.toHexString() }
        val (mine, theirs) = placeOf(person) to placeOf(other)
        val side = sideOf(theirs.x, mine.x)
        val (values, otherValues) = carOf(mine.model) to carOf(theirs.model)
        val car = RacerCar(CarState(mine.x, mine.place, mine.speed, 0.0), values)
        time = startsAt
        var number = 0
        var firstAt = 0L
        var isTouching = false
        var firstX = 0.0
        var deepest = 0.0
        var deepestLater = 0.0
        while (time < startsAt + 9_000 && hits == 0) {
            time += 50
            val millis = time - startsAt
            val now = told?.let { CarState(it.x + it.sideways * (time - it.at) / 1000, it.place + it.speed * (time - it.at) / 1000, it.speed, it.sideways, it.turn) } ?: CarState(theirs.x, theirs.place + theirs.speed * millis / 1000, theirs.speed, 0.0)
            // Somebody silent rolls on alone, and falls back a bit until the server drives
            val isLevel = abs(now.place - car.state.place - car.state.speed * 0.05) < 1.5 && (told != null || !isSilent)
            car.controls = Controls(wheelFor(car.state, sidewaysFor(if (isLevel) side * steer else 0.0, car.state.speed, values), bend = 0.0, values))
            if (isTouching) car.controls = limited(car.state, now, side, car.controls, values)
            car.advance(millis, emptyList())
            // It wants to be level with the other one
            car.pushed(0.0, now.speed - car.state.speed + (now.place - car.state.place) * 2)
            val gap = abs(now.x - car.state.x) - CAR_WIDTH
            isTouching = isLevel && (gap < 0 || isTouching && gap < CAR_WIDTH / 2)
            if (isTouching) {
                val (own, other) = LeaningCar(car.state, values) to LeaningCar(now, otherValues)
                car.pushed(leanOnEachOther(listOf(own, other), listOf(own to other), 0.05).getValue(own), 0.0)
                val closing = side * (car.state.sideways - now.sideways) + 1.0
                if (gap < -0.6 && closing > 0) car.pushed(-side * closing, 0.0)
            }
            if (millis % 100 == 0L) {
                val state = car.state
                match.onInput(person, Json.mapper.readTree("""{"t":"drive","number":${++number},"epoch":0,"at":$time,"x":${state.x},"place":${state.place},"speed":${state.speed},"sideways":${state.sideways},"steer":${car.controls.steer},"gas":false,"brake":false,"turn":${state.turn},"turnSpeed":${state.turnSpeed}}"""))
            }
            match.tick(time)
            val inside = CAR_WIDTH - abs(now.x - car.state.x)
            if (firstAt == 0L && inside > 0 && isLevel && told != null) {
                firstAt = time
                firstX = now.x
            }
            // The first moment is the ram
            if (firstAt == 0L || time < firstAt + 400) continue
            deepest = maxOf(deepest, inside)
            // Until then the other one still gives way to the first ram, and stops doing so all at once
            if (time >= firstAt + 1_000) deepestLater = maxOf(deepestLater, inside)
            told?.takeIf { it.at == time }?.let { sideways += it.sideways }
            if (time >= firstAt + 3_000) break
        }
        return Lean((time - firstAt) / 1000.0, turnsIn(sideways), abs((told?.x ?: 0.0) - firstX), deepest, deepestLater, hits, rams)
    }

    /** How often the sideways speed turns around, by more than 0.7 m/s. */
    private fun turnsIn(sideways: List<Double>): Int {
        var turns = 0
        var extreme = sideways.firstOrNull() ?: return 0
        var direction = 0
        for (one in sideways) {
            if (direction >= 0 && one < extreme - 0.7) { if (direction > 0) turns++; direction = -1; extreme = one }
            else if (direction <= 0 && one > extreme + 0.7) { if (direction < 0) turns++; direction = 1; extreme = one }
            else if (direction > 0) extreme = maxOf(extreme, one) else if (direction < 0) extreme = minOf(extreme, one)
        }
        return turns
    }

    @Test
    fun `a computer driver and a silent one give way evenly to whoever leans on them`() {
        val wrong = mutableListOf<String>()
        for (isSilent in listOf(false, true)) for (steer in listOf(0.4, 1.0)) {
            val all = (1..60).map { leanOnSomebody(it, steer, isSilent) }.filter { it.seconds in 1.5..4.0 }
            val turns = all.sumOf { it.turns } / all.sumOf { it.seconds - 0.4 }
            println("RACER leaning ${if (isSilent) "on a silent one" else "on a computer driver"} steer $steer: ${all.size} times, %.2f turns a second, moved %.1f m, deepest %.2f m on average and %.2f m at most, %.2f m after the first second, ${all.sumOf { it.hits }} hits, ${all.sumOf { it.rams }} rams count".format(turns, all.map { it.moved }.average(), all.map { it.deepest }.average(), all.maxOf { it.deepest }, all.map { it.deepestLater }.average()))
            assertTrue(all.size > 15, "${all.size}")
            // More than 3 when it only got a push now and then. What is left is the computer driver itself, that changes the lane or pushes back
            if (turns >= 1.2) wrong += "silent $isSilent, $steer: $turns turns a second"
            // The app stops the own car before it is far inside of the other one, and nobody gets through
            if (all.map { it.deepestLater }.average() >= 0.8 || all.any { it.deepest >= 1.5 }) wrong += "silent $isSilent, $steer: ${all.map { it.deepestLater }.average()} m inside, ${all.maxOf { it.deepest }} m at most"
        }
        assertTrue(wrong.isEmpty(), "$wrong")
    }
}
