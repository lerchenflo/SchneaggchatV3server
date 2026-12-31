package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.racer.FIRST_MOTORCYCLE
import com.lerchenflo.schneaggchatv3server.games.live.racer.START_SPEED
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerBotLevel
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerChaser
import com.lerchenflo.schneaggchatv3server.games.live.racer.CrashImpact
import com.lerchenflo.schneaggchatv3server.games.live.racer.RaceRules
import com.lerchenflo.schneaggchatv3server.games.live.racer.CARS
import com.lerchenflo.schneaggchatv3server.games.live.racer.CAR_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarOnRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.CarState
import com.lerchenflo.schneaggchatv3server.games.live.racer.KMH
import com.lerchenflo.schneaggchatv3server.games.live.racer.NORMAL_LANES
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFlow
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerFrame
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerMatch
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerMode
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.RoadCurves
import com.lerchenflo.schneaggchatv3server.games.live.racer.TrafficDensity
import com.lerchenflo.schneaggchatv3server.games.live.racer.Vehicle
import com.lerchenflo.schneaggchatv3server.games.live.racer.VehicleKind
import com.lerchenflo.schneaggchatv3server.games.live.racer.gapTo
import com.lerchenflo.schneaggchatv3server.games.live.racer.laneX
import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import com.lerchenflo.schneaggchatv3server.util.Json
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertTrue

/** Many whole races of computer drivers without a lobby: is every car worth it, do enough arrive, and what does it cost. */
class RacerBalanceTest {

    /** RACER_RACES=200 for real numbers, takes some minutes. */
    private val races = System.getenv("RACER_RACES")?.toInt() ?: 12

    private companion object {
        val OUT_IN_NORMAL_TRAFFIC = 0.1..0.45
        val SHARE_OF_WINS = 0.05..0.28
    }

    private class Ended(val standings: List<RacerFrame.Standing>, val modelOf: Map<String, Int>, val outBy: List<String>, val tickNanos: List<Long>, val trafficBytes: Int, val seconds: Double)

    /** Seven computer drivers with one car each. A person has to be there too: that one only rolls along far behind. */
    private fun race(density: TrafficDensity, mode: RacerMode, seed: Int, countsBytes: Boolean = false, level: RacerBotLevel = RacerBotLevel.MEDIUM, curves: RoadCurves = RoadCurves.NONE): Ended {
        val person = ObjectId()
        var time = 1_000_000L
        var end: RacerFrame.MatchEnd? = null
        val modelOf = HashMap<String, Int>()
        val outBy = mutableListOf<String>()
        var bytes = 0
        val road = RacerRoad(seed * 7_919L, curves, finish = 5_000.0.takeIf { mode == RacerMode.FINISH })
        val context = object : LiveGameContext {
            override fun broadcast(payload: Any) {
                when (payload) {
                    is RacerFrame.Start -> payload.drivers.forEach { modelOf[it.userId] = it.model }
                    is RacerFrame.Hit -> if (payload.isOut) outBy += payload.kind.name
                    is RacerFrame.Ram -> if (payload.isOut) outBy += "RAM"
                    is RacerFrame.Caught -> outBy += if (payload.userId == person.toHexString()) "PERSON CAUGHT" else "CAUGHT"
                    is RacerFrame.Traffic, is RacerFrame.Changed -> if (countsBytes) bytes += Json.mapper.writeValueAsBytes(payload).size
                    else -> Unit
                }
            }
            override fun broadcastTo(payload: Any, isFor: (ObjectId) -> Boolean) = Unit
            override fun send(userId: ObjectId, payload: Any) = Unit
            override fun sendError(userId: ObjectId, code: String, message: String) = Unit
            override fun botSeats(bestFirst: List<ObjectId>): List<BotSeat> = emptyList()
            override fun seatOf(userId: ObjectId) = userId
            override fun isBot(userId: ObjectId) = userId != person
            override fun isHost(userId: ObjectId) = userId == person
            override fun <T> runInBackground(work: () -> T, then: (T) -> Unit) = then(work())
            override fun finish(matchEnd: Any, winnerIds: List<String>, scores: List<ServerScore>, summary: Any) {
                end = matchEnd as RacerFrame.MatchEnd
            }
            override fun abort(code: String, message: String) = error(message)
        }
        val random = Random(seed)
        val match = RacerMatch(
            context, List(FIRST_MOTORCYCLE) { ObjectId() } + person, emptyMap(), mode, finish = 5_000.0.takeIf { mode == RacerMode.FINISH },
            RacerFlow(density, random, isEndless = mode == RacerMode.LAST_DRIVER, rules = RaceRules(road = road, hasTraffic = density.hasTraffic)),
            RaceRules(impact = CrashImpact.NORMAL, road = road, hasTraffic = density.hasTraffic), random, now = { time }, level,
        )
        match.start()
        val startsAt = time + RacerMatch.LEAD_MS
        // The last one on the grid, anywhere else would be refused and the server would drive for this one
        var place = -RacerMatch.ROW_LENGTH * (FIRST_MOTORCYCLE / NORMAL_LANES)
        var number = 0
        val ticks = mutableListOf<Long>()
        while (end == null && time < startsAt + 620_000) {
            time += 50
            val millis = time - startsAt
            if (millis > 0 && millis % 100 == 0L) {
                // In front of the line that ends the race, or that would be over before the computer drivers have decided it
                val ofTheLine = RacerChaser.on(road, density.hasTraffic).let { (it.placeAt(millis) - it.placeAt(millis - 100)) * 10 }.takeIf { mode == RacerMode.LAST_DRIVER } ?: 0.0
                val speed = maxOf(if (curves == RoadCurves.EXTREME) 55 * KMH else START_SPEED, ofTheLine).coerceAtMost(185 * KMH)
                place += speed / 10
                match.onInput(person, Json.mapper.readTree("""{"t":"drive","number":${++number},"epoch":0,"at":$time,"x":${laneX(2)},"place":$place,"speed":$speed,"sideways":0,"steer":0,"gas":false,"brake":false}"""))
            }
            val began = System.nanoTime()
            match.tick(time)
            ticks += System.nanoTime() - began
        }
        val bots = checkNotNull(end) { "never ends" }.standings.filter { it.userId != person.toHexString() }
        return Ended(bots, modelOf, outBy, ticks, bytes, (time - startsAt) / 1000.0)
    }

    private fun racesOf(density: TrafficDensity, mode: RacerMode, level: RacerBotLevel = RacerBotLevel.MEDIUM): List<Ended> =
        (1..races).toList().parallelStream().map { race(density, mode, it, level = level) }.toList()

    @Test
    fun `every car wins now and then, and most computer drivers arrive`() {
        val names = listOf("sports", "hatch", "estate", "offroad", "pickup", "van", "tractor", "supermoto", "enduro")
        val wins = IntArray(CARS.size)
        var count = 0
        val outOf = HashMap<Pair<RacerMode, TrafficDensity>, Double>()
        val earlyOf = HashMap<Pair<RacerMode, TrafficDensity>, Double>()
        for (mode in RacerMode.entries - RacerMode.FREE) for (density in TrafficDensity.entries - TrafficDensity.NONE) {
            val ended = racesOf(density, mode)
            val here = IntArray(CARS.size)
            ended.forEach { race -> here[race.modelOf.getValue(race.standings.minBy { it.place }.userId)]++ }
            here.forEachIndexed { model, won -> wins[model] += won }
            count += ended.size
            // Seven drivers of nine vehicles, so not every race has each
            fun of(model: Int) = ended.mapNotNull { race -> race.standings.singleOrNull { race.modelOf[it.userId] == model } }
            val cars = names.indices.joinToString { model ->
                val all = of(model)
                val times = all.mapNotNull { it.millis }.sorted()
                "${names[model]} won ${here[model] * 100 / ended.size} % out ${all.count { it.isOut } * 100 / maxOf(1, all.size)} % in ${times.getOrNull(times.size / 2)?.div(1000)} s"
            }
            val out = ended.sumOf { race -> race.standings.count { it.isOut } } / (7.0 * ended.size)
            val early = ended.sumOf { race -> race.standings.count { it.isOut && it.metres < 1_000 } } / (7.0 * ended.size)
            println("RACER balance $mode $density: out ${(out * 100).toInt()} %, in the first km ${(early * 100).toInt()} %, by ${ended.flatMap { it.outBy }.groupingBy { it }.eachCount()}, rams ${ended.sumOf { race -> race.standings.sumOf { it.rams } } / ended.size} a race, ${ended.map { it.seconds }.average().toInt()} s: $cars")
            outOf[mode to density] = out
            earlyOf[mode to density] = early
        }
        println("RACER wins of $count: ${names.indices.joinToString { "${names[it]} ${wins[it] * 1000 / count / 10.0} %" }}")
        val normal = outOf.getValue(RacerMode.FINISH to TrafficDensity.NORMAL)
        assertTrue(normal in OUT_IN_NORMAL_TRAFFIC, "$normal are out")
        for (density in TrafficDensity.entries - TrafficDensity.NONE) assertTrue(earlyOf.getValue(RacerMode.FINISH to density) < 0.2, "$density")
        if (races >= 100) assertTrue(wins.all { it.toDouble() / count in SHARE_OF_WINS })
    }

    /** Nothing to pass there: they only have each other, the bends and the line behind them. */
    @Test
    fun `computer drivers race on an empty road too`() {
        for (mode in RacerMode.entries - RacerMode.FREE) for (curves in listOf(RoadCurves.NORMAL, RoadCurves.EXTREME)) {
            val ended = (1..races).toList().parallelStream().map { race(TrafficDensity.NONE, mode, it, curves = curves) }.toList()
            val all = ended.flatMap { it.standings }
            val out = all.count { it.isOut }.toDouble() / all.size
            val times = all.mapNotNull { it.millis }.sorted()
            println("RACER empty $mode $curves: out ${(out * 100).toInt()} % by ${ended.flatMap { it.outBy }.groupingBy { it }.eachCount()}, in the middle ${times.getOrNull(times.size / 2)?.div(1000)} s, rams ${all.sumOf { it.rams } / ended.size} a race, ${ended.map { it.seconds }.average().toInt()} s, longest ${ended.maxOf { it.seconds }.toInt()} s")
            if (mode == RacerMode.FINISH) assertTrue(out < 0.3, "$curves: $out are out")
            assertTrue(ended.all { it.seconds < 600 }, "$mode $curves")
        }
    }

    @Test
    fun `computer drivers get up a pass`() {
        for (mode in RacerMode.entries - RacerMode.FREE) for (density in TrafficDensity.entries - TrafficDensity.NONE) {
            val ended = (1..races).toList().parallelStream().map { race(density, mode, it, countsBytes = true, curves = RoadCurves.EXTREME) }.toList()
            val all = ended.flatMap { it.standings }
            val out = all.count { it.isOut }.toDouble() / all.size
            val times = all.mapNotNull { it.millis }.sorted()
            println(
                "RACER pass $mode $density: out ${(out * 100).toInt()} % by ${ended.flatMap { it.outBy }.groupingBy { it }.eachCount()}, in the middle ${times.getOrNull(times.size / 2)?.div(1000)} s, best ${times.firstOrNull()?.div(1000)} s, " +
                    "${all.map { it.metres }.average().toInt()} m, rams ${all.sumOf { it.rams } / ended.size} a race, ${ended.map { it.seconds }.average().toInt()} s, traffic %.1f KB/s".format(ended.sumOf { it.trafficBytes } / ended.sumOf { it.seconds } / 1024),
            )
            if (mode == RacerMode.FINISH) assertTrue(out < 0.45, "$density: $out are out")
        }
    }

    @Test
    fun `better computer drivers go out less`() {
        val (easy, hard) = listOf(RacerBotLevel.EASY, RacerBotLevel.HARD).map { level ->
            racesOf(TrafficDensity.NORMAL, RacerMode.FINISH, level).flatMap { it.standings }.let { all -> all.count { it.isOut }.toDouble() / all.size }
        }
        println("RACER out in normal traffic: easy ${(easy * 100).toInt()} %, hard ${(hard * 100).toInt()} %")
        // Over 72 races each it is 21 % and 12 %, so a few races can come closer than that
        assertTrue(easy > hard + 0.05, "easy $easy, hard $hard")
    }

    @Test
    fun `a tick is quick and the traffic is not much data`() {
        race(TrafficDensity.RUSH_HOUR, RacerMode.FINISH, seed = 1)
        for (density in listOf(TrafficDensity.NORMAL, TrafficDensity.RUSH_HOUR)) {
            val ended = (2..6).map { race(density, RacerMode.FINISH, it, countsBytes = true) }
            val ticks = ended.flatMap { it.tickNanos }.sorted()
            val average = ticks.average() / 1e6
            val bytes = ended.sumOf { it.trafficBytes } / ended.sumOf { it.seconds }
            println("RACER $density tick: average %.2f ms, 99 %% below %.2f ms, worst %.2f ms, traffic %.1f KB/s".format(average, ticks[ticks.size * 99 / 100] / 1e6, ticks.last() / 1e6, bytes / 1024))
            // The goal is below 2 ms, but this also runs while the computer is busy with other things
            assertTrue(average < 20, "$density: $average ms")
            assertTrue(bytes < 15 * 1024, "$density: $bytes bytes a second")
        }
    }

    /** Nobody flashes here: there is a way anyway, past jams and wrecks too. */
    @Test
    fun `there is a way through everywhere, and no long empty road`() {
        for (density in TrafficDensity.entries - TrafficDensity.NONE) {
            var closed = 0
            var longest = 0
            var emptiest = 0.0
            val lost = mutableListOf<String>()
            for (seed in 1..races * 3) {
                val random = Random(seed)
                val flow = RacerFlow(density, random).also { it.fill() }
                val since = HashMap<Int, Int>()
                val speed = 60.0
                for (step in 0..1_600) {
                    val millis = step * 50L
                    val place = speed * millis / 1000
                    if (step % 160 == 80) flow.leaveWreck("someone", CarState(random.nextDouble(-8.0, 10.0), place + 500, 50.0, 0.0), millis)
                    flow.advance(millis, place, place, listOf(CarOnRoad(CarState(laneX(0), place, speed, 0.0), length = 4.5)))
                    val own = flow.vehicles.filter { !it.isOncoming && it.placeAt(millis) - place in 0.0..600.0 }.sortedBy { it.placeAt(millis) }
                    // The traffic in front of a jam drives away from it, that stretch does not count
                    flow.vehicles.filter { !it.isOncoming && it.placeAt(millis) - place in -100.0..600.0 }.sortedBy { it.placeAt(millis) }
                        .zipWithNext { one, next -> if (one.aside != null) 0.0 else next.placeAt(millis) - one.placeAt(millis) }.maxOrNull()?.let { emptiest = maxOf(emptiest, it) }
                    val walls = own.filter { isClosedAt(it, own, millis) }.map { it.id }
                    since.keys.retainAll(walls.toSet())
                    walls.forEach { id ->
                        val steps = since.merge(id, 1, Int::plus)!!
                        longest = maxOf(longest, steps * 50)
                        if (steps == 21) {
                            closed++
                            lost += "seed $seed at $millis: ${own.filter { abs(it.placeAt(millis) - flow.find(id)!!.placeAt(millis)) < 30 }}"
                        }
                    }
                }
            }
            println("RACER way through $density: closed for more than 1 s $closed times in ${races * 3} races, longest $longest ms, longest empty stretch ${emptiest.toInt()} m")
            // Now and then somebody has to brake or use the other side, that is wanted (user 2026-12-26). Here a wreck is left every 8 s
            assertTrue(closed <= races * 3 && longest <= 6_000, "$density $longest ms, ${lost.firstOrNull()}")
            // Fast traffic drives apart farther until somebody gets there, the gaps are as before (user 2026-12-29)
            assertTrue(emptiest < 400, "$density $emptiest")
        }
    }

    /** No x at which a car fits through beside [first] within the length of a lane change. */
    private fun isClosedAt(first: Vehicle, own: List<Vehicle>, millis: Long): Boolean {
        // Over a ramp truck there is a way too
        val beside = own.filter { it.kind != VehicleKind.RAMP_TRUCK && abs(it.placeAt(millis) - first.placeAt(millis)) < 6 + (it.kind.length + first.kind.length) / 2 }
        if (beside.size < 3 || first.kind == VehicleKind.WRECK || first.kind == VehicleKind.RAMP_TRUCK) return false
        return generateSequence(CAR_WIDTH / 2 + 0.1) { it + 0.1 }.takeWhile { it < 11.9 - CAR_WIDTH / 2 }.none { x -> beside.all { gapTo(x, it, millis) > 0.15 } }
    }
}
