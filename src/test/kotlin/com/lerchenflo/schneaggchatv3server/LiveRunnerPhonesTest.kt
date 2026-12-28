package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.runner.ContactKind
import com.lerchenflo.schneaggchatv3server.games.live.runner.LANDING_SAFE_MS
import com.lerchenflo.schneaggchatv3server.games.live.runner.MoveKind
import com.lerchenflo.schneaggchatv3server.games.live.runner.ObjectKind
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerBody
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerBot
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerItem
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerObject
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerPace
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerSpeed
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Whole matches of the runner with phones that run by themselves, as the app does (docs/live-runner-frames.md). */
class LiveRunnerPhonesTest {

    private val world: LiveWorld = LiveWorld(RunnerLiveDefinition().apply { now = { world.time } })
    private val watcher = world.player("watcher")
    private val pace = RunnerPace(RunnerSpeed.NORMAL)
    private var startsAt = 0L

    private fun JsonNode.text(name: String): String = get(name).stringValue()
    private fun JsonNode.number(name: String): Int = get(name).intValue()

    private fun JsonNode.toObject() = RunnerObject(
        number("id"), ObjectKind.valueOf(text("kind")), number("lane"), get("at").doubleValue(),
        get("length").takeUnless { it.isNull }?.doubleValue(), get("height").takeUnless { it.isNull }?.doubleValue(),
        get("speed").takeUnless { it.isNull }?.doubleValue(), get("item").takeUnless { it.isNull }?.let { RunnerItem.valueOf(it.stringValue()) },
    )

    /** What the app does: runs by itself, tells the server, and takes over what the server says. */
    private inner class Phone(val player: LivePlayer, seed: Int) {
        private val random = Random(seed)
        private lateinit var bot: RunnerBot
        private var read = 0
        private val objects = LinkedHashMap<Int, RunnerObject>()
        lateinit var body: RunnerBody
        private var number = 0
        private var epoch = 0
        private var protectedUntil = 0L
        private var shieldUntil = 0L
        var isOut = false
        var isAway = false
        var refusedMoves = 0

        fun readFrames() {
            val frames = player.received
            while (read < frames.size) frames[read++].takeIf { it.text("type") == "game" }?.get("payload")?.let(::handle)
        }

        private fun handle(frame: JsonNode) {
            when (frame.text("t")) {
                "start" -> {
                    startsAt = frame.get("startsAt").longValue()
                    val lanes = frame.number("lanes")
                    bot = RunnerBot(pace, random, lanes = lanes)
                    body = RunnerBody(frame.get("runners").toList().single { it.text("userId") == player.hex }.number("lane"), pace, lanes)
                    addObjects(frame)
                }
                "track" -> addObjects(frame)
                "thrown" -> frame.get("object").toObject().let { objects[it.id] = it }
                "snapshot" -> addObjects(frame)
                "push" -> if (frame.get("toId").toString() == "\"${player.hex}\"") pushed(frame)
                "hit" -> if (frame.text("userId") == player.hex) {
                    isOut = frame.get("isOut").booleanValue()
                    if (objects[frame.get("id").asInt(0)]?.kind == ObjectKind.PLATFORM) body.putOnPlatform()
                }
                "took" -> if (frame.text("userId") == player.hex) when (frame.text("item")) {
                    "SHIELD" -> shieldUntil = frame.get("until").longValue()
                    "PROPELLER" -> frame.get("until").longValue().let { until ->
                        body.fly(world.time - startsAt, until - startsAt)
                        protectedUntil = maxOf(protectedUntil, until + LANDING_SAFE_MS)
                    }
                }
                "moveRefused" -> refusedMoves++
                "matchEnd" -> isOut = true
            }
        }

        private fun addObjects(frame: JsonNode) = frame.get("objects").toList().map { it.toObject() }.forEach { objects[it.id] = it }

        private fun pushed(frame: JsonNode) {
            val at = frame.get("at").longValue()
            epoch = frame.number("epoch")
            if (frame.get("isBlocked").booleanValue()) {
                shieldUntil = 0
                protectedUntil = at + 2_000
                return
            }
            if (frame.number("toLane") != body.lane) body.changeLane(at - startsAt, frame.number("toLane"))
            body.stumble(at - startsAt)
            if (frame.get("isHit").booleanValue()) protectedUntil = at + 2_000
        }

        fun runOn() {
            val now = world.time - startsAt
            if (isOut || now < 0) return
            val distance = body.distanceAt(now)
            objects.values.removeAll { it.at + (it.length ?: 0.0) < distance - 40 }
            val near = objects.values.filter { it.at < distance + 90 }
            val coins = mutableListOf<Int>()
            body.advance(now, near).forEach { contact ->
                // The one before may have cost the last life
                readFrames()
                if (isOut) return
                val at = startsAt + contact.at
                when (contact.kind) {
                    ContactKind.CRASH -> if (at >= protectedUntil) crash(contact.what, at)
                    ContactKind.BUMP, ContactKind.SLIP -> {
                        body.stumble(contact.at)
                        tell("""{"t":"slip","epoch":$epoch,"at":$at,"id":${contact.what.id}}""")
                    }
                    ContactKind.PICKUP -> if (contact.what.kind == ObjectKind.COIN) coins += contact.what.id else tell("""{"t":"take","id":${contact.what.id}}""")
                }
            }
            readFrames()
            if (isOut) return
            if (coins.isNotEmpty()) tell("""{"t":"coins","ids":$coins}""")
            bot.decide(now, body, near, protectedUntil - startsAt)?.let(::move)
            if (!isAway && !body.isFlying() && random.nextInt(60) == 0) player.game("""{"t":"push","side":"${if (random.nextBoolean()) "LEFT" else "RIGHT"}","at":${world.time}}""")
        }

        private fun crash(thing: RunnerObject, at: Long) {
            if (at < shieldUntil) shieldUntil = 0 else body.stumble(at - startsAt)
            protectedUntil = at + 2_000
            tell("""{"t":"hit","epoch":$epoch,"at":$at,"id":${thing.id}}""")
        }

        private fun move(move: RunnerBot.Move) {
            val now = world.time - startsAt
            if (move.lane != body.lane) body.changeLane(now, move.lane)
            if (move.kind == MoveKind.JUMP) body.jump(now)
            if (move.kind == MoveKind.DUCK) body.duck(now)
            tell("""{"t":"move","number":${++number},"epoch":$epoch,"at":${world.time},"kind":"${move.kind}","lane":${move.lane}}""")
        }

        private fun tell(payload: String) {
            if (!isAway) assertNull(player.game(payload), payload)
        }
    }

    private fun startMatch(phones: Int, settings: String): List<Phone> {
        val players = List(phones) { world.player("phone$it") }
        val lobbyId = world.lobby("RUNNER_LIVE", *players.toTypedArray())
        assertNull(players.first().send("""{"type":"setSettings","settings":{"botCount":"0"}}"""))
        assertNull(players.first().send("""{"type":"setSettings","settings":$settings}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players.toTypedArray())
        return players.mapIndexed { index, player -> Phone(player, index) }.onEach { it.readFrames() }
    }

    /** [during] is asked after every step. */
    private fun runToTheEnd(phones: List<Phone>, during: (second: Double) -> Unit = {}) {
        repeat(3_100) { step ->
            if (watcher.games("matchEnd").isNotEmpty()) return
            world.pass(100)
            phones.forEach {
                it.readFrames()
                it.runOn()
            }
            during(step / 10.0)
        }
    }

    private fun assertEndedWell(players: Int) {
        assertTrue(watcher.all("error").isEmpty(), "${watcher.all("error")}")
        assertEquals("ENDED", watcher.phase)
        assertEquals(players, watcher.games("matchEnd").single().get("standings").size())
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `eight phones run to the last one, the server follows each of them`() = runToTheLastOne(lanes = 5)

    @Test
    fun `with seven lanes too`() = runToTheLastOne(lanes = 7)

    @Test
    fun `with two lanes too, and no push costs a life there`() {
        runToTheLastOne(lanes = 2)
        val pushes = watcher.games("push").filter { !it.get("toId").isNull }
        assertTrue(pushes.size > 10 && pushes.none { it.get("isHit").booleanValue() })
        assertTrue(pushes.map { it.number("toLane") }.toSet() == setOf(0, 1))
        // A crash within the time a push is felt: hardly ever, and only for whoever would not have made it anyway
        val hits = watcher.games("hit")
        val after = pushes.count { push -> hits.any { it.text("userId") == push.text("toId") && it.get("at").longValue() - push.get("at").longValue() in 0..1_000 } }
        println("RUNNER two lanes: ${pushes.size} pushes, a crash within a second after $after of them, ${hits.size} crashes in all")
    }

    private fun runToTheLastOne(lanes: Int) {
        val phones = startMatch(8, """{"mode":"LAST_RUNNER","trackLanes":"$lanes"}""")
        runToTheEnd(phones) { second ->
            if (second.toInt() % 10 != 0 || second % 1 != 0.0) return@runToTheEnd
            watcher.disconnect(); watcher.connect()
            val runners = watcher.games("snapshot").last().get("runners").toList().associateBy { it.text("userId") }
            phones.filterNot { it.isOut }.forEach { phone ->
                phone.readFrames()
                assertEquals(phone.body.lane, runners.getValue(phone.player.hex).number("lane"), "lane of ${phone.player.name} after $second s")
            }
        }
        assertEndedWell(8)
        assertEquals(0, phones.sumOf { it.refusedMoves }, "nobody moves against the server")
        val hits = watcher.games("hit").groupBy { it.text("userId") }
        hits.forEach { (user, all) -> assertTrue(all.map { it.number("lives") }.zipWithNext().all { (one, next) -> next in one - 1..one }, "lives of $user") }
    }

    @Test
    fun `with points one phone is away for a while, one for good, and somebody joins`() {
        val phones = startMatch(5, """{"mode":"POINTS","seconds":"180","joinRunning":"EVERYONE"}""")
        val (away, gone) = phones
        runToTheEnd(phones.drop(2)) { second ->
            when (second) {
                10.0 -> listOf(away, gone).forEach { it.player.disconnect() }
                25.0 -> away.player.connect()
                70.0 -> {
                    assertTrue(gone.player.connect().games("snapshot").last().get("runners").toList().single { it.text("userId") == gone.player.hex }.get("outAt").isNumber)
                    assertNull(gone.player.send("""{"type":"joinMatch","join":true}"""), "out, but back on a free seat")
                }
                72.0 -> {
                    val runners = gone.player.games("snapshot").last().get("runners").toList().filter { it.text("userId") == gone.player.hex }
                    assertTrue(runners.single().get("outAt").isNull)
                    assertNull(watcher.send("""{"type":"joinMatch","join":true}"""))
                }
                75.0 -> assertEquals(6, watcher.games("snapshot").last().get("runners").size())
            }
        }
        assertEndedWell(6)
    }

    @Test
    fun `a tick is fast and the track does not pile up`() {
        startMatch(1, """{"botCount":"7","mode":"POINTS","seconds":"180"}""")
        world.pass(3_000)
        val started = System.nanoTime()
        world.pass(170_000)
        val microsPerTick = (System.nanoTime() - started) / 1_000 / 1_700
        println("runner: $microsPerTick microseconds a tick with 8 runners, frames included")
        assertTrue(microsPerTick < 5_000, "$microsPerTick microseconds a tick")
        watcher.disconnect(); watcher.connect()
        val objects = watcher.games("snapshot").last().get("objects").size()
        assertTrue(objects < 600, "$objects objects")
    }
}
