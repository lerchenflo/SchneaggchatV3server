package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotIds
import com.lerchenflo.schneaggchatv3server.games.live.runner.BLOCK_HEIGHT
import com.lerchenflo.schneaggchatv3server.games.live.runner.Contact
import com.lerchenflo.schneaggchatv3server.games.live.runner.ContactKind
import com.lerchenflo.schneaggchatv3server.games.live.runner.FLY_MS
import com.lerchenflo.schneaggchatv3server.games.live.runner.HIGH_BAR_TOP
import com.lerchenflo.schneaggchatv3server.games.live.runner.JUMP_HEIGHT
import com.lerchenflo.schneaggchatv3server.games.live.runner.JUMP_MS
import com.lerchenflo.schneaggchatv3server.games.live.runner.LANDING_SAFE_MS
import com.lerchenflo.schneaggchatv3server.games.live.runner.LANES
import com.lerchenflo.schneaggchatv3server.games.live.runner.LANE_COUNTS
import com.lerchenflo.schneaggchatv3server.games.live.runner.LOW_HEIGHT
import com.lerchenflo.schneaggchatv3server.games.live.runner.MoveKind
import com.lerchenflo.schneaggchatv3server.games.live.runner.ObjectKind
import com.lerchenflo.schneaggchatv3server.games.live.runner.PLATFORM_HEIGHT
import com.lerchenflo.schneaggchatv3server.games.live.runner.PatternKind
import com.lerchenflo.schneaggchatv3server.games.live.runner.RUNNER_PATTERNS
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerBody
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerBot
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerItem
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerMode
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerObject
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerPace
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerScene
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerSkill
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerSpeed
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerTrack
import com.lerchenflo.schneaggchatv3server.games.live.runner.hasRoom
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import java.io.File
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The runner game over the game socket (docs/live-runner-frames.md), its track and its physics. */
class LiveRunnerTest {

    private companion object {
        /** A crash in this time after a push comes from it: too little time for the way back. */
        const val PUSH_FELT_MS = 2_500L
    }

    private val definition = RunnerLiveDefinition().apply { now = { world.time } }
    private val world: LiveWorld = LiveWorld(definition)
    private val anna = world.player("anna")
    private val ben = world.player("ben")
    private val cleo = world.player("cleo")
    private val watcher = world.player("watcher")
    private lateinit var lobbyId: String

    private fun startMatch(vararg players: LivePlayer = arrayOf(anna, ben, cleo), settings: String = "{}") {
        lobbyId = world.lobby("RUNNER_LIVE", *players)
        anna.send("""{"type":"setSettings","settings":{"botCount":"0"}}""")
        anna.send("""{"type":"setSettings","settings":$settings}""")
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players)
        world.pass(3_000)
    }

    private fun LivePlayer.move(number: Int, lane: Int, kind: String = "LANE", epoch: Int = 0, at: Long = world.time) =
        game("""{"t":"move","number":$number,"epoch":$epoch,"at":$at,"kind":"$kind","lane":$lane}""")

    private fun LivePlayer.hit(id: Int, epoch: Int = 0) = game("""{"t":"hit","epoch":$epoch,"at":${world.time},"id":$id}""")
    private fun LivePlayer.push(side: String, targetId: String? = null) =
        game("""{"t":"push","side":"$side","at":${world.time}${targetId?.let { ""","targetId":"$it"""" }.orEmpty()}}""")

    private val objects: List<JsonNode> get() = watcher.games("start").single().get("objects").toList() + watcher.games("track").flatMap { it.get("objects").toList() }
    private fun JsonNode.text(name: String) = get(name).stringValue()
    private fun JsonNode.number(name: String) = get(name).intValue()
    private val end: JsonNode get() = watcher.games("matchEnd").single()
    private fun places() = end.get("standings").toList().associate { it.text("userId") to it.number("place") }

    /** Runs on until the pack is at an object like that in a lane next to [lane], and tells its id. */
    private fun reach(lane: Int, kinds: Set<String>): Int {
        val pace = RunnerPace(RunnerSpeed.NORMAL)
        val startsAt = watcher.games("start").single().get("startsAt").longValue()
        repeat(3_000) {
            val distance = pace.distanceAt(world.time - startsAt)
            objects.find { it.text("kind") in kinds && abs(it.number("lane") - lane) <= 1 && it.get("at").doubleValue() in distance..distance + 5 }?.let { return it.number("id") }
            world.pass(100)
        }
        error("No such object")
    }

    // ── Physics ──

    private fun thing(kind: ObjectKind, lane: Int, at: Double, length: Double? = null) = RunnerObject(at.toInt(), kind, lane, at, length)

    /** Runs over [things] with the [moves] at their time. */
    private fun contacts(vararg things: RunnerObject, until: Long = 10_000, moves: Map<Long, (RunnerBody) -> Unit> = emptyMap(), body: RunnerBody = RunnerBody(2, RunnerPace(RunnerSpeed.EASY))): List<Contact> {
        val found = mutableListOf<Contact>()
        moves.toSortedMap().forEach { (at, move) ->
            found += body.advance(at, things.toList())
            move(body)
        }
        return found + body.advance(until, things.toList())
    }

    @Test
    fun `the pack gets faster up to the top speed`() {
        for (speed in RunnerSpeed.entries) {
            val pace = RunnerPace(speed)
            assertEquals(0.0, pace.distanceAt(-500))
            for (millis in 0L..400_000L step 1_700) assertEquals(millis / 1000.0, pace.secondsAt(pace.distanceAt(millis)), 1e-6)
            assertEquals(speed.start, pace.speedAt(0.0), 1e-9)
            assertEquals(speed.top, pace.speedAt(20_000.0), 1e-9)
        }
    }

    @Test
    fun `a jump, a duck and a change of the lane`() {
        val body = RunnerBody(2, RunnerPace(RunnerSpeed.EASY))
        body.jump(1_000)
        assertEquals(JUMP_HEIGHT, body.heightAt(1_000 + JUMP_MS / 2), 1e-6)
        body.advance(1_800, emptyList())
        assertEquals(0.0, body.heightAt(1_800))
        body.changeLane(2_000, 3)
        assertEquals(listOf(2, 3), listOf(body.laneAt(2_050), body.laneAt(2_120)))
        body.jump(2_200)
        body.advance(2_500, emptyList())
        body.duck(2_500)
        body.advance(2_650, emptyList())
        assertTrue(!body.isInAir() && body.isDucking(2_700), "down fast, then ducked")
    }

    @Test
    fun `what gets past which obstacle`() {
        // 30 m are reached after 3.24 s
        assertEquals(listOf(ContactKind.CRASH), contacts(thing(ObjectKind.LOW, 2, 30.0, 1.0)).map { it.kind })
        assertTrue(contacts(thing(ObjectKind.LOW, 2, 30.0, 1.0), moves = mapOf(3_000L to { it.jump(3_000) })).isEmpty())
        assertTrue(contacts(thing(ObjectKind.HIGH, 2, 30.0, 1.0), moves = mapOf(3_000L to { it.duck(3_000) })).isEmpty())
        assertEquals(1, contacts(thing(ObjectKind.HIGH, 2, 30.0, 1.0), moves = mapOf(3_000L to { it.jump(3_000) })).size)
        assertEquals(1, contacts(thing(ObjectKind.BLOCK, 2, 30.0, 1.0), moves = mapOf(3_000L to { it.jump(3_000) })).size)
        assertTrue(contacts(thing(ObjectKind.BLOCK, 2, 30.0, 1.0), moves = mapOf(2_850L to { it.jump(2_850, isHigh = true) })).isEmpty())
        assertTrue(contacts(thing(ObjectKind.BLOCK, 2, 30.0, 1.0), moves = mapOf(3_000L to { it.changeLane(3_000, 1) })).isEmpty())
        assertEquals(listOf(ContactKind.SLIP), contacts(thing(ObjectKind.SLIME, 2, 30.0, 1.5)).map { it.kind })
        assertTrue(contacts(thing(ObjectKind.SLIME, 2, 30.0, 1.5), moves = mapOf(3_000L to { it.jump(3_000) })).isEmpty())
    }

    @Test
    fun `whoever comes down on an obstacle from above stands on it, its front stays a crash`() {
        // Six meters from 30 m on: reached after 3.24 s, over after 3.9 s
        for ((kind, top) in listOf(ObjectKind.BLOCK to BLOCK_HEIGHT, ObjectKind.LOW to LOW_HEIGHT, ObjectKind.HIGH to HIGH_BAR_TOP)) {
            val obstacle = thing(kind, 2, 30.0, 6.0)
            val body = RunnerBody(2, RunnerPace(RunnerSpeed.EASY))
            assertTrue(contacts(obstacle, until = 3_750, moves = mapOf(2_700L to { it.jump(2_700, isHigh = true) }), body = body).isEmpty(), "$kind")
            assertEquals(top, body.heightAt(3_750), "$kind")
            assertTrue(contacts(obstacle, until = 5_000, body = body).isEmpty(), "$kind")
            assertEquals(0.0, body.heightAt(5_000), "$kind: down again behind it")
            val front = RunnerBody(2, RunnerPace(RunnerSpeed.EASY))
            assertEquals(listOf(ContactKind.CRASH), contacts(obstacle, until = 3_600, body = front).map { it.kind }, "$kind")
            assertEquals(0.0, front.heightAt(3_600), "$kind: through it, not on top")
        }
    }

    @Test
    fun `up a ramp, over the platform and down again`() {
        val body = RunnerBody(2, RunnerPace(RunnerSpeed.EASY))
        val things = arrayOf(thing(ObjectKind.RAMP, 2, 20.0, 8.0), thing(ObjectKind.PLATFORM, 2, 28.0, 20.0))
        assertTrue(contacts(*things, until = 4_000, body = body).isEmpty())
        assertEquals(PLATFORM_HEIGHT, body.heightAt(4_000))
        assertTrue(contacts(*things, until = 7_000, body = body).isEmpty())
        assertEquals(0.0, body.heightAt(7_000))
    }

    @Test
    fun `from roof to roof nobody falls through, no matter when they jump or duck`() {
        val things = listOf(RunnerObject(1, ObjectKind.RAMP, 2, 20.0, 8.0), RunnerObject(2, ObjectKind.PLATFORM, 2, 28.0, 20.0), RunnerObject(3, ObjectKind.PLATFORM, 2, 51.0, 30.0))
        // The roof ends at 48 m, after 5.15 s, and the next one is at 51 m, after 5.55 s
        for (jumpedAt in 4_900L..5_140L) for (duckedAt in listOf(null, 5_560L, 5_575L, 5_590L)) {
            val body = RunnerBody(2, RunnerPace(RunnerSpeed.EASY))
            body.advance(jumpedAt, things)
            body.jump(jumpedAt)
            duckedAt?.let {
                body.advance(it, things)
                body.duck(it)
            }
            assertTrue(body.advance(6_500, things).isEmpty(), "jumped at $jumpedAt, ducked at $duckedAt")
            assertEquals(PLATFORM_HEIGHT, body.heightAt(6_500))
        }
    }

    @Test
    fun `the front of a platform is a crash, its side only a bump`() {
        val platform = thing(ObjectKind.PLATFORM, 2, 28.0, 40.0)
        val front = RunnerBody(2, RunnerPace(RunnerSpeed.EASY))
        assertEquals(listOf(ContactKind.CRASH), contacts(platform, until = 5_000, body = front).map { it.kind })
        assertEquals(PLATFORM_HEIGHT, front.heightAt(5_000), "ends on top")
        val side = RunnerBody(3, RunnerPace(RunnerSpeed.EASY))
        assertEquals(listOf(ContactKind.BUMP), contacts(platform, until = 5_000, moves = mapOf(4_000L to { it.changeLane(4_000, 2) }), body = side).map { it.kind })
        assertEquals(listOf(3, 3), listOf(side.lane, side.laneAt(5_000)))
        assertEquals(0.0, side.heightAt(5_000))
        assertEquals(listOf(ContactKind.BUMP), side.apply { changeLane(5_000, 2) }.advance(5_500, listOf(platform)).map { it.kind }, "every time")
    }

    @Test
    fun `against a platform on the way through its lane it goes back to where the runner came from`() {
        val platform = thing(ObjectKind.PLATFORM, 2, 28.0, 40.0)
        val body = RunnerBody(3, RunnerPace(RunnerSpeed.EASY))
        body.advance(4_000, listOf(platform))
        body.changeLane(4_000, 2)
        body.advance(4_050, listOf(platform))
        body.changeLane(4_050, 1)
        assertEquals(listOf(ContactKind.BUMP), body.advance(5_000, listOf(platform)).map { it.kind })
        assertEquals(listOf(3, 3), listOf(body.lane, body.laneAt(5_000)))
    }

    /** The pack is at 40 m after 4.32 s; the train passes in 32 / (9.3 + 6) = 2.1 s. */
    private val train = RunnerObject(1, ObjectKind.PLATFORM, 2, 40.0, length = 32.0, speed = 6.0)

    @Test
    fun `an oncoming train is a crash in front and a bump at its side`() {
        val front = RunnerBody(2, RunnerPace(RunnerSpeed.EASY))
        assertEquals(listOf(ContactKind.CRASH), contacts(train, until = 5_000, body = front).map { it.kind })
        assertEquals(PLATFORM_HEIGHT, front.heightAt(5_000), "put on top")
        assertTrue(front.advance(7_500, listOf(train)).isEmpty())
        assertEquals(0.0, front.heightAt(7_500), "it drove away under the runner")
        val side = RunnerBody(3, RunnerPace(RunnerSpeed.EASY))
        assertEquals(listOf(ContactKind.BUMP), contacts(train, until = 6_000, moves = mapOf(5_000L to { it.changeLane(5_000, 2) }), body = side).map { it.kind })
        assertEquals(3, side.lane)
        val before = RunnerBody(3, RunnerPace(RunnerSpeed.EASY))
        assertEquals(listOf(ContactKind.CRASH), contacts(train, until = 6_000, moves = mapOf(3_800L to { it.changeLane(3_800, 2) }), body = before).map { it.kind })
        val behind = RunnerBody(3, RunnerPace(RunnerSpeed.EASY))
        assertTrue(contacts(train, until = 9_000, moves = mapOf(6_600L to { it.changeLane(6_600, 2) }), body = behind).isEmpty(), "gone")
    }

    @Test
    fun `from a roof over to an oncoming train`() {
        val body = RunnerBody(3, RunnerPace(RunnerSpeed.EASY))
        val things = arrayOf(RunnerObject(2, ObjectKind.RAMP, 3, 22.0, 8.0), RunnerObject(3, ObjectKind.PLATFORM, 3, 30.0, 30.0), train)
        assertTrue(contacts(*things, until = 5_500, moves = mapOf(5_000L to { it.changeLane(5_000, 2) }), body = body).isEmpty())
        assertEquals(listOf(2.0, PLATFORM_HEIGHT), listOf(body.laneAt(5_500).toDouble(), body.heightAt(5_500)))
    }

    @Test
    fun `a stumble costs five meters for a while, more of them nine at most`() {
        val body = RunnerBody(2, RunnerPace(RunnerSpeed.EASY))
        body.stumble(1_000)
        assertEquals(listOf(0.0, 5.0, 0.0), listOf(1_000L, 1_500L, 5_000L).map { body.lagAt(it) })
        body.stumble(1_500)
        assertEquals(9.0, body.lagAt(2_000), 1e-9)
        assertEquals(listOf(1_000L, 1_500L), body.stumbles)
        body.stumble(6_000)
        assertEquals(listOf(6_000L), body.stumbles)
    }

    // ── Track ──

    private fun wholeTrack(speed: RunnerSpeed, seed: Int, seconds: Int, items: List<RunnerItem> = RunnerItem.entries, lanes: Int = LANES): RunnerTrack =
        RunnerTrack(speed, items, Random(seed), lanes).apply { while (until < RunnerPace(speed).distanceAt(seconds * 1000L)) build() }

    /** Runs without a mistake, and with [isPushed] gets pushed now and then. Tells what went wrong. */
    private fun crashesOnTrack(seed: Int, speed: RunnerSpeed, seconds: Int, lanes: Int, isPushed: Boolean): List<String> {
        val random = Random(seed)
        val pace = RunnerPace(speed)
        val track = RunnerTrack(speed, RunnerItem.entries, random, lanes)
        val body = RunnerBody(seed % lanes, pace, lanes)
        val bot = RunnerBot(pace, random, RunnerSkill.PERFECT, lanes)
        var nextPushAt = 8_000L
        var pushedAt = -10_000L
        var protectedUntil = 0L
        for (now in 0L..seconds * 1000L step 50) {
            while (track.until < pace.distanceAt(now + 12_000)) track.build()
            track.forgetBefore(pace.distanceAt(now) - 40)
            val distance = body.distanceAt(now)
            val near = track.objects.filter { it.at + (it.length ?: 0.0) > distance - 40 && it.at < distance + 90 }
            val contact = body.advance(now, near).find { it.kind != ContactKind.PICKUP }
            if (contact != null && now >= protectedUntil) {
                if (now - pushedAt > PUSH_FELT_MS) return listOf("$lanes lanes, seed $seed $speed at $now: ${contact.kind} ${contact.what}")
                if (contact.kind == ContactKind.CRASH) {
                    protectedUntil = now + 2_000
                    pushedAt = -10_000L
                }
            }
            if (isPushed && now >= nextPushAt && now >= protectedUntil) {
                val lane = body.lane + if (random.nextBoolean()) 1 else -1
                if (lane in 0 until lanes) {
                    if (lanes > 2 || body.hasRoom(lane, now, near, pace)) body.changeLane(now, lane)
                    body.stumble(now)
                    pushedAt = now
                }
                nextPushAt = now + random.nextLong(4_000, 9_000)
            }
            bot.decide(now, body, near, protectedUntil)?.let {
                when (it.kind) {
                    MoveKind.LANE -> body.changeLane(now, it.lane)
                    MoveKind.JUMP -> body.jump(now)
                    MoveKind.DUCK -> body.duck(now)
                }
            }
        }
        return emptyList()
    }

    /** Most of them with the usual number of lanes. */
    private fun crashesOnTracks(isPushed: Boolean): List<String> = LANE_COUNTS.flatMap { lanes -> (1..if (lanes == LANES) 2_100 else 700).map { lanes to it } }
        .parallelStream().flatMap { (lanes, seed) ->
            // To the top speed and beyond with some of them
            crashesOnTrack(seed, RunnerSpeed.entries[seed % 3], seconds = if (seed % 7 < 3) 200 else 60, lanes, isPushed).stream()
        }.toList()

    @Test
    fun `there is always a way through`() {
        val crashes = crashesOnTracks(isPushed = false)
        assertTrue(crashes.isEmpty(), "${crashes.size} tracks: ${crashes.take(5)}")
    }

    @Test
    fun `a push costs one crash at most, then there is a way out`() {
        val crashes = crashesOnTracks(isPushed = true)
        assertTrue(crashes.isEmpty(), "${crashes.size} tracks: ${crashes.take(5)}")
    }

    @Test
    fun `the pictures of the patterns keep their rules`() {
        for (pattern in RUNNER_PATTERNS) for (lanes in LANE_COUNTS) for (shape in pattern.shapes(lanes)) {
            val lines = shape.lines
            fun check(isTrue: Boolean, line: Int, lane: Int, rule: String) = assertTrue(isTrue, "${pattern.name}, line $line, lane $lane: $rule\n${lines.joinToString("\n")}")
            assertTrue(lines.all { it.length == lanes }, pattern.name)
            for (lane in 0 until lanes) for (line in lines.indices) {
                val cell = shape.at(line, lane)
                check(cell in ".o*LlHB/#@+jdT", line, lane, "unknown sign")
                val isOpenForLong = (0..2).all { shape.at(line + it, lane) in ".o*d" }
                check(!isOpenForLong || shape.hasWayFrom(line, lane), line, lane, "a dead end")
                if (cell in "#@+" && shape.at(line + 1, lane) !in "#@+j") {
                    check((1..4).all { shape.at(line + it, lane) in ".o*d" }, line, lane, "no room to land")
                    check(line + 4 < lines.size, line, lane, "no room to land before the next pattern")
                }
                if (cell == 'j') check(shape.at(line - 1, lane) in "#@+" && shape.at(line + 1, lane) in "#@+", line, lane, "a jump without a roof")
                if (cell == 'd') check(shape.at(line - 1, lane) in "#@+", line, lane, "falling coins without a roof")
                if (cell == '/') check(shape.at(line + 1, lane) in "/#@+" && listOf(line - 1, line + 1).any { shape.at(it, lane) == '/' }, line, lane, "a ramp is two lines")
                if (cell == 'T' && shape.at(line - 1, lane) != 'T') check(line >= 8 && (1..8).all { shape.at(line - it, lane) in ".oLl*" }, line, lane, "seen too late")
            }
        }
    }

    @Test
    fun `there is enough variety with every number of lanes`() {
        println("RUNNER patterns by lanes: " + LANE_COUNTS.map { lanes -> "$lanes: " + PatternKind.entries.joinToString { kind -> "$kind ${RUNNER_PATTERNS.count { it.kind == kind && it.shapes(lanes).isNotEmpty() }}" } })
        println("RUNNER not with so many lanes: " + LANE_COUNTS.associateWith { lanes -> RUNNER_PATTERNS.filter { it.shapes(lanes).isEmpty() }.map { it.name } })
        assertTrue(RUNNER_PATTERNS.all { it.shapes(LANES).isNotEmpty() })
        for (lanes in LANE_COUNTS) for (scene in RunnerScene.entries) for (kind in PatternKind.entries) {
            fun count(lanes: Int) = RUNNER_PATTERNS.count { it.kind == kind && scene in it.scenes && it.shapes(lanes).isNotEmpty() }
            // Never the same twice in a row. Behind a hard one or a moment there is always a rest
            val least = if (kind == PatternKind.HARD || kind == PatternKind.MOMENT) minOf(1, count(LANES)) else 2
            assertTrue(count(lanes) >= least, "$kind in $scene with $lanes lanes")
        }
    }

    @Test
    fun `nothing stands in the way of something else`() {
        val solidKinds = setOf(ObjectKind.BLOCK, ObjectKind.LOW, ObjectKind.HIGH, ObjectKind.RAMP, ObjectKind.PLATFORM)
        for (lanes in LANE_COUNTS) for (seed in 1..if (lanes == LANES) 300 else 60) {
            val speed = RunnerSpeed.entries[seed % 3]
            val pace = RunnerPace(speed)
            val all = wholeTrack(speed, seed, seconds = 240, lanes = lanes).objects
            assertEquals((0 until lanes).toSet(), all.map { it.lane }.toSet())
            val solid = all.filter { it.kind in solidKinds }
            assertTrue(solid.minOf { it.at } >= RunnerTrack.START_FREE - 0.01, "seed $seed")
            for ((lane, own) in solid.groupBy { it.lane }) {
                val inOrder = own.sortedBy { it.at }
                inOrder.zipWithNext().forEach { (one, next) ->
                    val end = one.at + if (one.speed == null) one.length!! else 0.0
                    assertTrue(next.at >= end - 0.02, "seed $seed lane $lane: $one $next")
                }
                for (train in inOrder.filter { it.speed != null }) for (before in 500L..3_500L step 500) {
                    val millis = (pace.secondsAt(train.at) * 1000).toLong() - before
                    val begin = train.placeAt(millis, pace)
                    val inside = own.find { it !== train && it.speed == null && it.at > train.at && it.at < begin + train.length!! && it.at + it.length!! > begin }
                    assertTrue(inside == null, "seed $seed lane $lane: $train drives through $inside")
                }
            }
        }
    }

    @Test
    fun `items come early and of every kind`() {
        for (seed in 1..300) {
            val pace = RunnerPace(RunnerSpeed.NORMAL)
            val items = wholeTrack(RunnerSpeed.NORMAL, seed, seconds = 90).objects.filter { it.kind == ObjectKind.ITEM }
            assertTrue(pace.secondsAt(items.first().at) <= 12, "seed $seed: the first after ${pace.secondsAt(items.first().at)} s")
            assertEquals(RunnerItem.entries.toSet(), items.take(7).map { it.item }.toSet(), "seed $seed")
        }
        assertTrue(wholeTrack(RunnerSpeed.NORMAL, 1, seconds = 60, items = emptyList()).objects.none { it.kind == ObjectKind.ITEM })
    }

    /** The coins in the air for one propeller. */
    private fun skyCoins(objects: List<RunnerObject>, propeller: RunnerObject, pace: RunnerPace) = objects.filter {
        it.kind == ObjectKind.COIN && it.height!! >= RunnerTrack.SKY_COIN_HEIGHT && pace.secondsAt(it.at) - pace.secondsAt(propeller.at) in 0.0..6.0
    }.sortedBy { it.at }

    @Test
    fun `the coins in the air can be followed with the propeller, and only with it`() {
        val counts = mutableListOf<Int>()
        for (seed in 1..150) {
            val speed = RunnerSpeed.entries[seed % 3]
            val pace = RunnerPace(speed)
            val objects = wholeTrack(speed, seed, seconds = 120).objects
            for (propeller in objects.filter { it.item == RunnerItem.PROPELLER && pace.secondsAt(it.at) < 100 }) {
                val coins = skyCoins(objects, propeller, pace)
                counts += coins.size
                assertTrue(coins.zipWithNext().all { (one, next) -> abs(one.lane - next.lane) <= 1 }, "seed $seed")
                fun got(isFlying: Boolean): Int {
                    val body = RunnerBody(propeller.lane, pace)
                    val takenAt = (pace.secondsAt(propeller.at) * 1000).toLong()
                    body.advance(takenAt, emptyList())
                    if (isFlying) body.fly(takenAt, takenAt + FLY_MS) else body.jump(takenAt)
                    val found = HashSet<Int>()
                    for (now in takenAt..takenAt + FLY_MS step 50) {
                        found += body.advance(now, coins).map { it.what.id }
                        val next = coins.firstOrNull { it.at > body.distanceAt(now) } ?: break
                        if (next.lane != body.lane) body.changeLane(now, next.lane)
                    }
                    return found.size
                }
                assertEquals(listOf(coins.size, 0), listOf(got(isFlying = true), got(isFlying = false)), "seed $seed")
            }
        }
        println("RUNNER coins in the air for a propeller: ${counts.min()} to ${counts.max()}, ${counts.average()} on average, ${counts.size} propellers")
        assertTrue(counts.size > 100 && counts.min() >= 20 && counts.max() <= 30)
        assertTrue(RunnerItem.DOUBLE_POINTS !in RunnerMode.LAST_RUNNER.items(isPushing = true) && RunnerItem.DOUBLE_POINTS in RunnerMode.POINTS.items(isPushing = true))
    }

    @Test
    fun `roofs in nearly every match and oncoming trains in most`() {
        val pictures = (1..2).map { seed -> trackPicture(wholeTrack(RunnerSpeed.NORMAL, seed, seconds = 60), RunnerPace(RunnerSpeed.NORMAL), seconds = 60) }
        pictures.forEachIndexed { index, picture -> File("build/runner-track-${index + 1}.txt").writeText(picture) }
        println(pictures.first())
        val tracks = (1..50).map { wholeTrack(RunnerSpeed.NORMAL, it, seconds = 90).objects }
        assertTrue(tracks.count { objects -> objects.any { it.kind == ObjectKind.RAMP } } >= 45)
        assertTrue(tracks.count { objects -> objects.any { it.kind == ObjectKind.PLATFORM && it.speed != null } } >= 25)
    }

    /** One line per 5 m: what is in the lanes when the pack is there. */
    private fun trackPicture(track: RunnerTrack, pace: RunnerPace, seconds: Int): String = buildString {
        appendLine(". free  o coins  * item  B block  b oncoming block  L low  H high  / ramp  # platform  @ coins on it  T oncoming train")
        val step = 5
        for (from in 0 until pace.distanceAt(seconds * 1000L).toInt() step step) {
            val here = track.objects.filter { it.at < from + step && it.at + (coveredLength(it, pace)) >= from }
            val cells = (0 until LANES).joinToString("") { lane -> signOf(here.filter { it.lane == lane }) }
            val scene = track.sections.find { it.from.toInt() in from until from + step }?.scene?.name.orEmpty()
            appendLine("%5d m %5.1f s  %s  %s".format(from, pace.secondsAt(from.toDouble()), cells, scene).trimEnd())
        }
    }

    /** As far as the pack runs while something oncoming passes it. */
    private fun coveredLength(thing: RunnerObject, pace: RunnerPace): Double =
        (thing.length ?: 0.0) * pace.speedAt(thing.at).let { it / (it + (thing.speed ?: 0.0)) }

    private fun signOf(things: List<RunnerObject>): String {
        val kinds = things.map { it.kind }.toSet()
        val hasCoins = ObjectKind.COIN in kinds
        return when {
            things.any { it.kind == ObjectKind.PLATFORM && it.speed != null } -> "T"
            ObjectKind.PLATFORM in kinds -> if (hasCoins) "@" else "#"
            ObjectKind.RAMP in kinds -> "/"
            ObjectKind.BLOCK in kinds -> if (things.any { it.speed != null }) "b" else "B"
            ObjectKind.LOW in kinds -> "L"
            ObjectKind.HIGH in kinds -> "H"
            ObjectKind.ITEM in kinds -> "*"
            else -> if (hasCoins) "o" else "."
        }
    }

    // ── Match ──

    @Test
    fun `everybody gets the same track in time`() {
        startMatch()
        val start = anna.games("start").single()
        assertEquals(start, watcher.games("start").single())
        assertTrue(start.get("endsAt").isNull)
        assertEquals(3, start.get("runners").toList().map { it.number("lane") }.toSet().size)
        world.pass(5_000)
        val pieces = watcher.games("track")
        assertTrue(pieces.isNotEmpty())
        pieces.zipWithNext().forEach { (one, next) -> assertEquals(one.get("to"), next.get("from")) }
        assertEquals(objects.size, objects.map { it.number("id") }.toSet().size)
    }

    @Test
    fun `moves go to the others, impossible ones back`() {
        startMatch()
        world.pass(1_000)
        assertNull(anna.move(1, lane = 1))
        assertEquals(listOf(anna.hex, "LANE"), ben.games("moved").single().let { listOf(it.text("userId"), it.text("kind")) })
        assertTrue(anna.games("moved").isEmpty())
        assertEquals("BAD_MOVE", anna.move(2, lane = 3))
        assertEquals("BAD_MOVE", anna.move(1, lane = 2), "a number counts once")
        assertEquals("BAD_MOVE", anna.move(2, lane = 2, at = world.time - 501))
        assertEquals("BAD_MESSAGE", anna.move(2, lane = 2, kind = "FLY"))
        assertEquals("NOT_PLAYER", watcher.move(1, lane = 1))
        assertEquals(1, anna.games("moveRefused").last().number("lane"))
        assertNull(anna.move(2, lane = 1, kind = "JUMP"))
    }

    @Test
    fun `three crashes are out, two seconds of protection after each`() {
        startMatch(settings = """{"items":false}""")
        val kinds = setOf("BLOCK", "LOW", "HIGH")
        repeat(3) { round ->
            val id = reach(lane = 2, kinds)
            anna.hit(id)
            anna.hit(id)
            assertEquals(2 - round, watcher.games("hit").last().number("lives"))
            world.pass(2_100)
        }
        assertEquals(3, watcher.games("hit").count { it.text("userId") == anna.hex })
        assertTrue(watcher.games("hit").last().get("isOut").booleanValue())
        assertEquals("OUT", anna.move(1, lane = 2))
        ben.send("""{"type":"leaveLobby"}""")
        world.pass(31_000)
        assertEquals(mapOf(cleo.hex to 1, ben.hex to 2, anna.hex to 3), places())
    }

    @Test
    fun `a crash with something that is not there counts nothing`() {
        startMatch()
        anna.hit(999_999)
        anna.hit(objects.first { it.text("kind") == "COIN" }.number("id"))
        anna.hit(objects.last { it.text("kind") != "COIN" }.number("id"))
        assertTrue(watcher.games("hit").isEmpty())
    }

    @Test
    fun `a push moves the neighbor, over the edge it costs a life`() {
        startMatch()
        // anna 2, ben 1, cleo 3
        assertNull(anna.push("LEFT"))
        val push = watcher.games("push").single()
        assertEquals(listOf(ben.hex, "0", "1"), listOf(push.text("toId"), push.get("toLane").toString(), push.get("epoch").toString()))
        assertEquals("BAD_PUSH", anna.push("LEFT"))
        assertNull(ben.move(1, lane = 1))
        assertEquals(listOf(0, 1), ben.games("moveRefused").single().let { listOf(it.number("lane"), it.number("epoch")) })
        // Until ben has caught up
        world.pass(3_500)
        anna.move(1, lane = 1)
        anna.push("LEFT")
        val second = watcher.games("push").last()
        assertTrue(second.get("isHit").booleanValue())
        assertEquals(1, second.number("epoch"), "not moved")
        assertEquals(2, watcher.games("hit").single().number("lives"))
        world.pass(1_500)
        anna.push("LEFT")
        assertTrue(watcher.games("push").last().get("toId").isNull, "ben is protected")
    }

    @Test
    fun `nobody can push somebody again for three seconds after a push`() {
        startMatch()
        assertNull(anna.push("LEFT"))
        val until = world.time + 3_000
        assertEquals(until, watcher.games("push").single().get("pushSafeUntil").longValue())
        runnerInSnapshot(ben).let {
            assertEquals(until, it.get("pushSafeUntil").longValue())
            assertTrue(it.get("protectedUntil").isNull, "a crash still counts")
        }
        cleo.move(1, lane = 2)
        cleo.move(2, lane = 1)
        assertNull(cleo.push("LEFT", ben.hex))
        assertNull(pushedLast)
        assertTrue(watcher.games("push").last().get("pushSafeUntil").isNull)
        world.pass(3_000)
        assertNull(cleo.push("LEFT", ben.hex))
        assertEquals(ben.hex, pushedLast)
    }

    @Test
    fun `with pushing turned off nobody pushes, computer players neither`() {
        startMatch(anna, ben, settings = """{"pushing":false,"botCount":"4","mode":"POINTS"}""")
        assertTrue(!watcher.games("start").single().get("pushing").booleanValue())
        repeat(30) {
            assertNull(anna.push("LEFT"), "ignored")
            world.pass(2_000)
        }
        assertTrue(watcher.games("push").isEmpty())
        ben.disconnect(); ben.connect()
        assertTrue(!ben.games("snapshot").last().get("pushing").booleanValue())
        for (mode in RunnerMode.entries) assertEquals(mode.items(isPushing = true) - RunnerItem.STRONG_PUSH, mode.items(isPushing = false))
    }

    @Test
    fun `everybody starts in a lane of their own as long as there are enough, from the middle on`() {
        val startLanes = mapOf(2 to listOf(0, 1, 0), 3 to listOf(1, 0, 2), 4 to listOf(1, 2, 0), 5 to listOf(2, 1, 3), 6 to listOf(2, 3, 1), 7 to listOf(3, 2, 4))
        for ((lanes, expected) in startLanes) {
            val world = LiveWorld(RunnerLiveDefinition().apply { now = { world.time } })
            val players = List(3) { world.player("player$it") }
            world.lobby("RUNNER_LIVE", *players.toTypedArray())
            players.first().send("""{"type":"setSettings","settings":{"botCount":"0","trackLanes":"$lanes"}}""")
            world.start(*players.toTypedArray())
            val start = players.first().games("start").single()
            assertEquals(lanes, start.number("lanes"))
            assertEquals(expected, start.get("runners").toList().map { it.number("lane") })
            world.pass(3_100)
            players.last().disconnect(); players.last().connect()
            assertEquals(lanes, players.last().games("snapshot").last().number("lanes"))
        }
        startMatch()
        assertEquals(LANES, anna.games("start").single().number("lanes"))
    }

    @Test
    fun `the edge is where the track ends`() {
        startMatch(settings = """{"trackLanes":"7"}""")
        // Cleo starts in 4
        assertNull(cleo.move(1, lane = 5))
        assertNull(cleo.move(2, lane = 6))
        assertEquals("BAD_MOVE", cleo.move(3, lane = 7))
    }

    @Test
    fun `with two lanes a push moves whoever has room, over the edge it is only a stumble`() {
        startMatch(anna, ben, settings = """{"trackLanes":"2"}""")
        // anna 0, ben 1
        assertNull(anna.push("RIGHT", ben.hex))
        val push = watcher.games("push").single()
        assertEquals(listOf(ben.hex, "1", "0", "false", "false"), listOf(push.text("toId")) + listOf("toLane", "epoch", "isHit", "isBlocked").map { push.get(it).toString() })
        assertEquals(1, runnerInSnapshot(ben).get("stumbles").size())
        world.pass(100)
        assertNull(ben.push("LEFT", anna.hex))
        assertEquals("0", watcher.games("push").last().get("toLane").toString())
        world.pass(3_500)
        assertNull(ben.move(1, lane = 0))
        assertNull(ben.push("RIGHT", anna.hex))
        assertEquals(listOf("1", "1"), watcher.games("push").last().let { listOf(it.get("toLane").toString(), it.get("epoch").toString()) }, "there is room")
        assertTrue(watcher.games("hit").isEmpty())
    }

    private val pushedLast: String? get() = watcher.games("push").last().get("toId").takeUnless { it.isNull }?.stringValue()

    @Test
    fun `the marked runner is pushed, not another one who is just as near`() {
        startMatch()
        cleo.move(1, lane = 2)
        cleo.move(2, lane = 1)
        assertNull(anna.push("LEFT", cleo.hex))
        assertEquals(cleo.hex, pushedLast)
    }

    @Test
    fun `without a possible target it is the nearest one as before`() {
        startMatch(settings = """{"mode":"POINTS"}""")
        // Cleo is on the other side
        for (marked in listOf(cleo.hex, anna.hex, "f".repeat(24), "nobody")) {
            assertNull(anna.push("LEFT", marked), marked)
            assertEquals(ben.hex, pushedLast, marked)
            // Until ben has caught up
            world.pass(4_000)
            ben.games("push").last().let { ben.move(it.number("epoch") + 1, lane = 1, epoch = it.number("epoch")) }
        }
        assertEquals("BAD_MESSAGE", anna.game("""{"t":"push","side":"LEFT","at":${world.time},"targetId":7}"""))
    }

    /** Cleo five meters behind in lane 4 and ben beside them. */
    private fun startWithCleoBehind() {
        startMatch()
        anna.push("RIGHT", cleo.hex)
        world.pass(500)
        ben.move(1, lane = 2)
        ben.move(2, lane = 3)
    }

    @Test
    fun `the marked one may be a bit farther away than the others`() {
        startWithCleoBehind()
        assertNull(cleo.push("LEFT", ben.hex))
        assertEquals(ben.hex, pushedLast)
    }

    @Test
    fun `without the mark five meters are too far`() {
        startWithCleoBehind()
        assertNull(cleo.push("LEFT"))
        assertNull(pushedLast)
    }

    @Test
    fun `whoever took over a computer player can be marked too`() {
        lobbyId = world.lobby("RUNNER_LIVE", anna, ben)
        anna.send("""{"type":"setSettings","settings":{"mode":"POINTS","botCount":"1","joinRunning":"EVERYONE"}}""")
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(anna, ben)
        assertNull(watcher.send("""{"type":"joinMatch","join":true}"""))
        world.pass(5_500)
        ben.move(1, lane = 2, epoch = ben.games("snapshot").lastOrNull()?.number("epoch") ?: 0)
        assertNull(anna.push("RIGHT", watcher.hex))
        assertEquals(watcher.hex, pushedLast)
    }

    @Test
    fun `computer players push each other as often as people`() {
        // Three of eight are people, and nobody has met an obstacle yet
        val pushed = (1..60).flatMap {
            val world = LiveWorld(RunnerLiveDefinition().apply { now = { world.time } })
            val people = List(3) { world.player("player$it") }
            world.lobby("RUNNER_LIVE", *people.toTypedArray())
            people.first().send("""{"type":"setSettings","settings":{"botCount":"5"}}""")
            world.start(*people.toTypedArray())
            world.pass(8_000)
            val ids = people.map { it.hex }
            people.first().games("push").filter { !it.get("toId").isNull }.map { it.text("toId") in ids }
        }
        val share = pushed.count { it }.toDouble() / pushed.size
        assertTrue(share in 0.2..0.65, "$share of ${pushed.size} pushes hit people")
    }

    @Test
    fun `a slip against a platform on the way through its lane ends where the runner came from`() {
        startMatch()
        val pace = RunnerPace(RunnerSpeed.NORMAL)
        val startsAt = watcher.games("start").single().get("startsAt").longValue()
        fun beside() = objects.find {
            it.text("kind") == "PLATFORM" && it.number("lane") in 1..3 && pace.distanceAt(world.time - startsAt) - it.get("at").doubleValue() in 1.0..8.0
        }
        repeat(1_500) { if (beside() == null) world.pass(100) }
        val platform = checkNotNull(beside())
        val lane = platform.number("lane")
        var number = 0
        // The server does not judge the way there, a phone would have to run around the obstacles
        while (anna.games("snapshot").isEmpty()) { anna.disconnect(); anna.connect() }
        var own = anna.games("snapshot").last().get("runners").toList().single { it.text("userId") == anna.hex }.number("lane")
        while (own != lane + 1) {
            own += if (own < lane + 1) 1 else -1
            assertNull(anna.move(++number, own))
        }
        world.time += 200
        assertNull(anna.move(++number, lane))
        world.time += 50
        assertNull(anna.move(++number, lane - 1))
        world.time += 50
        assertNull(anna.game("""{"t":"slip","epoch":0,"at":${world.time},"id":${platform.number("id")}}"""))
        assertEquals(lane + 1, watcher.games("slipped").single().number("lane"))
        assertNull(anna.move(++number, lane), "the server counts on from there")
    }

    @Test
    fun `coins and points`() {
        startMatch(settings = """{"mode":"POINTS","seconds":"90"}""")
        val start = watcher.games("start").single()
        assertEquals(90_000, start.get("endsAt").longValue() - start.get("startsAt").longValue())
        val coins = objects.filter { it.text("kind") == "COIN" }.take(3)
        val pace = RunnerPace(RunnerSpeed.NORMAL)
        while (pace.distanceAt(world.time - start.get("startsAt").longValue()) < coins.last().get("at").doubleValue()) world.pass(100)
        val near = coins.joinToString { it.get("id").toString() }
        anna.game("""{"t":"coins","ids":[$near,$near,999999]}""")
        world.pass(500)
        val collected = watcher.games("collected").single()
        assertEquals(listOf(3, 30), listOf(collected.number("coins"), collected.number("points")))
        ben.push("RIGHT")
        assertEquals(3, watcher.games("push").single().number("toLane"))
        val id = reach(lane = 3, setOf("BLOCK", "LOW", "HIGH"))
        anna.hit(id, epoch = 1)
        assertEquals(0, watcher.games("hit").last { it.text("userId") == anna.hex }.number("points"), "never below 0")
        repeat(100) { if (watcher.games("matchEnd").isEmpty()) world.pass(1_000) }
        assertEquals(1, places()[ben.hex])
        assertTrue(watcher.games("hit").none { it.get("isOut").booleanValue() })
    }

    /** Runs on to the first item, takes it and tells until when it lasts. */
    private fun LivePlayer.takeFirst(item: RunnerItem): Long {
        val id = objects.first { it.get("item").toString() == "\"$item\"" }
        val pace = RunnerPace(RunnerSpeed.NORMAL)
        val startsAt = watcher.games("start").single().get("startsAt").longValue()
        while (pace.distanceAt(world.time - startsAt) < id.get("at").doubleValue()) world.pass(100)
        assertNull(game("""{"t":"take","id":${id.number("id")}}"""))
        return watcher.games("took").last { it.text("userId") == hex }.also { assertEquals(item.name, it.text("item")) }.get("until").longValue()
    }

    private fun runnerInSnapshot(player: LivePlayer): JsonNode {
        watcher.disconnect(); watcher.connect()
        return watcher.games("snapshot").last().get("runners").toList().single { it.text("userId") == player.hex }
    }

    @Test
    fun `with the propeller nobody can push, be pushed, crash or slip until shortly after the landing`() {
        definition.track = { speed, _, random, lanes -> RunnerTrack(speed, listOf(RunnerItem.PROPELLER), random, lanes) }
        startMatch(anna, ben, settings = """{"mode":"POINTS"}""")
        val until = anna.takeFirst(RunnerItem.PROPELLER)
        assertEquals(world.time + FLY_MS, until)
        runnerInSnapshot(anna).let { assertEquals(listOf(until, until + LANDING_SAFE_MS), listOf(it.get("flyUntil").longValue(), it.get("protectedUntil").longValue())) }
        world.pass(1_000)
        assertEquals("BAD_PUSH", anna.push("LEFT"))
        ben.push("RIGHT")
        assertTrue(watcher.games("push").last().get("toId").isNull, "nobody in reach")
        assertNull(anna.move(1, lane = 1))
        assertNull(anna.move(2, lane = 1, kind = "DUCK"), "allowed, but does nothing")
        val id = reach(lane = 1, setOf("BLOCK", "LOW", "HIGH"))
        assertTrue(world.time < until + LANDING_SAFE_MS)
        anna.hit(id)
        assertTrue(watcher.games("hit").none { it.text("userId") == anna.hex })
        while (world.time < until + LANDING_SAFE_MS) world.pass(100)
        assertTrue(runnerInSnapshot(anna).get("flyUntil").isNull)
        assertNull(anna.push("LEFT"))
    }

    @Test
    fun `everything earned counts twice for a while, a crash costs the same`() {
        definition.track = { speed, _, random, lanes -> RunnerTrack(speed, listOf(RunnerItem.DOUBLE_POINTS), random, lanes) }
        startMatch(anna, ben, settings = """{"mode":"POINTS"}""")
        ben.push("RIGHT")
        val until = anna.takeFirst(RunnerItem.DOUBLE_POINTS)
        assertEquals(world.time + 10_000, until)
        assertEquals(until, runnerInSnapshot(anna).get("doubleUntil").longValue())
        val epoch = runnerInSnapshot(anna).let { watcher.games("push").last().number("epoch") }
        val before = runnerInSnapshot(anna).number("points")
        assertNull(anna.move(1, lane = 2, epoch = epoch))
        // Until ben is in reach again
        world.pass(3_000)
        assertNull(anna.push("LEFT"))
        assertEquals(ben.hex, pushedLast)
        val pushed = 100
        assertEquals(before + pushed, runnerInSnapshot(anna).number("points"))
        val coin = objects.first { it.text("kind") == "COIN" && it.get("at").doubleValue() > RunnerPace(RunnerSpeed.NORMAL).distanceAt(world.time - watcher.games("start").single().get("startsAt").longValue()) }
        anna.game("""{"t":"coins","ids":[${coin.number("id")}]}""")
        assertEquals(before + pushed + 20, runnerInSnapshot(anna).number("points"))
        while (world.time < until) world.pass(100)
        val crash = reach(lane = runnerInSnapshot(anna).number("lane"), setOf("BLOCK", "LOW", "HIGH"))
        val had = runnerInSnapshot(anna).number("points")
        anna.hit(crash, epoch)
        assertEquals(maxOf(0, had - 100), runnerInSnapshot(anna).number("points"))
    }

    @Test
    fun `the meters only count at the end, and then for the places too`() {
        startMatch(anna, ben, settings = """{"mode":"POINTS","seconds":"90"}""")
        ben.push("RIGHT")
        repeat(100) { if (watcher.games("matchEnd").isEmpty()) world.pass(1_000) }
        val standings = end.get("standings").toList().associateBy { it.text("userId") }
        val earned = listOf(anna, ben).associate { it.hex to runnerPoints(it) }
        for ((user, standing) in standings) assertEquals(earned.getValue(user) + standing.number("metres"), standing.number("points"))
        assertTrue(standings.getValue(anna.hex).number("metres") > 1_000)
        assertEquals(standings.values.sortedByDescending { it.number("points") }.map { it.text("userId") }, end.get("standings").toList().map { it.text("userId") })
    }

    /** As the frames told them. */
    private fun runnerPoints(player: LivePlayer): Int =
        watcher.received.filter { it.text("type") == "game" }.map { it.get("payload") }.fold(0) { points, frame ->
            when (frame.text("t")) {
                "collected", "hit" -> if (frame.text("userId") == player.hex) frame.number("points") else points
                "push" -> if (frame.text("fromId") == player.hex && !frame.get("toId").isNull) points + 50 else points
                else -> points
            }
        }

    @Test
    fun `a computer player flies after the coins and lands well`() {
        definition.track = { speed, _, random, lanes -> RunnerTrack(speed, listOf(RunnerItem.PROPELLER), random, lanes) }
        startMatch(anna, settings = """{"botCount":"7","mode":"POINTS","seconds":"180"}""")
        repeat(182) { if (watcher.games("matchEnd").isEmpty()) world.pass(1_000) }
        val took = watcher.games("took").filter { it.text("userId") != anna.hex }
        val coins = took.map { flight ->
            val times = watcher.received.filter { it.text("type") == "game" }.map { it.get("payload") }
            val from = times.indexOf(flight)
            val own = times.drop(from).filter { it.text("t") == "collected" && it.text("userId") == flight.text("userId") }
            val before = times.take(from).lastOrNull { it.text("t") == "collected" && it.text("userId") == flight.text("userId") }?.number("coins") ?: 0
            (own.getOrNull(12) ?: own.lastOrNull())?.let { it.number("coins") - before } ?: 0
        }
        val crashed = took.count { flight -> watcher.games("hit").any { it.text("userId") == flight.text("userId") && it.get("at").longValue() - flight.get("until").longValue() in -FLY_MS..LANDING_SAFE_MS - 1 } }
        println("RUNNER ${took.size} flights of computer players, coins in the time after: ${coins.sorted()}, crashes on them: $crashed")
        assertEquals(0, crashed)
        assertTrue(took.size > 5 && coins.average() > 10, "$coins")
    }

    @Test
    fun `who comes back gets everything, who does not is out after half a minute`() {
        startMatch()
        anna.move(1, lane = 1)
        world.pass(200)
        anna.disconnect()
        world.pass(5_000)
        anna.connect()
        val snapshot = anna.games("snapshot").last()
        val own = snapshot.get("runners").toList().first { it.text("userId") == anna.hex }
        assertEquals(listOf(1, 1), listOf(own.number("lane"), own.get("lastMove").number("number")))
        assertTrue(snapshot.get("objects").toList().isNotEmpty())
        anna.disconnect()
        repeat(35) { if (watcher.games("matchEnd").isEmpty()) world.pass(1_000) }
        assertTrue(watcher.games("hit").last { it.text("userId") == anna.hex }.get("isOut").booleanValue())
    }

    @Test
    fun `computer players run, push and lose some time`() {
        startMatch(anna, settings = """{"botCount":"4","mode":"POINTS","seconds":"180"}""")
        val bots = (1..4).map { BotIds.of(it).toHexString() }.toSet()
        repeat(182) { if (watcher.games("matchEnd").isEmpty()) world.pass(1_000) }
        val standings = end.get("standings").toList()
        assertTrue(standings.filter { it.text("userId") in bots }.all { it.number("coins") > 0 && it.number("metres") > 200 }, "$standings")
        assertEquals(setOf("LANE", "JUMP", "DUCK"), watcher.games("moved").map { it.text("kind") }.toSet())
        assertTrue(watcher.games("push").any { !it.get("toId").isNull })
        assertTrue(watcher.games("took").isNotEmpty())
        assertTrue(watcher.games("hit").any { it.text("userId") in bots })
    }

    @Test
    fun `joining a running match only with points`() {
        startMatch(anna, ben)
        assertTrue(watcher.lobby.get("canJoin").isEmpty)
    }

    @Test
    fun `with points a viewer gets a free seat`() {
        startMatch(anna, ben, settings = """{"mode":"POINTS"}""")
        world.pass(1_000)
        assertTrue(watcher.hex in watcher.lobby.get("canJoin").toList().map { it.stringValue() })
        assertNull(watcher.send("""{"type":"joinMatch","join":true}"""))
        world.pass(200)
        val runners = watcher.games("snapshot").last().get("runners").toList()
        assertEquals(3, runners.size)
        assertEquals(listOf(watcher.hex, "0", "2"), runners.last().let { listOf(it.text("userId"), it.get("points").toString(), it.get("lane").toString()) })
        assertNull(watcher.move(1, lane = 3, epoch = 1))
    }

    /** As the last snapshot has them. */
    private fun runner(player: LivePlayer): JsonNode = watcher.games("snapshot").last().get("runners").toList().single { it.text("userId") == player.hex }

    @Test
    fun `whoever joins late gets points only for the meters after that, also in the seat of a computer player`() {
        for (bots in listOf(0, 1)) {
            // Nobody collects, crashes or pushes, so apart from what the computer player had the points are the meters
            startMatch(anna, ben, settings = """{"mode":"POINTS","pushing":false,"botCount":"$bots"}""")
            world.pass(30_000)
            val startsAt = watcher.games("start").last().get("startsAt").longValue()
            val pack = RunnerPace(RunnerSpeed.NORMAL).distanceAt(world.time - startsAt).toInt()
            assertNull(watcher.send("""{"type":"joinMatch","join":true}"""))
            world.pass(200)
            val joined = runner(watcher)
            assertTrue(pack > 200 && joined.number("metresFrom") in (if (bots == 0) pack else pack / 2)..pack, "$bots: $joined, the pack at $pack")
            assertEquals(listOf(0, 0), listOf(anna, ben).map { runner(it).number("metresFrom") })
            val ended = watcher.games("matchEnd").size
            repeat(400) { if (watcher.games("matchEnd").size == ended) world.pass(1_000) }
            val standings = watcher.games("matchEnd").last().get("standings").toList().associateBy { it.text("userId") }
            val late = standings.getValue(watcher.hex)
            assertEquals(joined.number("points") + late.number("metres") - joined.number("metresFrom"), late.number("points"), "$bots: $late")
            for (player in listOf(anna, ben)) standings.getValue(player.hex).let { assertEquals(it.number("metres"), it.number("points"), "$bots: $it") }
            if (bots == 0) assertEquals(3, late.number("place"))
            listOf(watcher, ben, anna).forEach { it.send("""{"type":"leaveLobby"}""") }
        }
    }

    @Test
    fun `whoever joined late, was away too long and comes back still has the meters of the first time`() {
        startMatch(anna, ben, settings = """{"mode":"POINTS","joinRunning":"EVERYONE"}""")
        world.pass(20_000)
        assertNull(watcher.send("""{"type":"joinMatch","join":true}"""))
        world.pass(200)
        val first = runner(watcher).number("metresFrom")
        watcher.disconnect()
        world.pass(35_000)
        watcher.connect()
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        assertNull(watcher.send("""{"type":"joinMatch","join":true}"""))
        world.pass(200)
        assertTrue(runner(watcher).get("outAt").isNull && first > 0)
        assertEquals(first, runner(watcher).number("metresFrom"))
    }

    @Test
    fun `a magnet pulls coins from the other lanes, but not down from the sky`() {
        fun picksUp(height: Double, lane: Int, isUpThere: Boolean = false): Boolean {
            val body = RunnerBody(1, RunnerPace(RunnerSpeed.NORMAL))
            if (isUpThere) body.fly(0, 6_000)
            val coin = RunnerObject(1, ObjectKind.COIN, lane, at = body.distanceAt(2_000), height = height)
            return body.advance(4_000, listOf(coin), hasMagnet = true).any { it.kind == ContactKind.PICKUP }
        }
        assertEquals(listOf(true, true, false, false), listOf(picksUp(0.5, lane = 0), picksUp(3.0, lane = 2), picksUp(RunnerTrack.SKY_COIN_HEIGHT, lane = 0), picksUp(RunnerTrack.SKY_COIN_HEIGHT, lane = 1)))
        assertTrue(picksUp(RunnerTrack.SKY_COIN_HEIGHT, lane = 0, isUpThere = true))
    }
}
