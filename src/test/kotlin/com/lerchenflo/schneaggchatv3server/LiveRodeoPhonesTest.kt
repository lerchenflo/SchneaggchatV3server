package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.rodeo.RodeoLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.rodeo.RodeoMatch
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Whole matches with phones that ride their own runs, as the app does (docs/live-rodeo-frames.md). */
class LiveRodeoPhonesTest {

    private val world: LiveWorld = LiveWorld(RodeoLiveDefinition().apply { now = { world.time } })
    private val watcher = world.player("watcher")

    private fun JsonNode.text(name: String) = get(name).stringValue()
    private fun JsonNode.number(name: String) = get(name).intValue()

    private inner class Phone(val player: LivePlayer, seed: Int) {
        private val random = Random(seed)
        private var read = 0
        private var startsAt = 0L

        /** Frames on their way to the server, with the time they arrive. */
        private val underway = ArrayDeque<Pair<Long, String>>()
        private var score = 0
        private var distance = 0.0
        private var snails = 0

        /** The ravens reach the cowboy after so many seconds, earlier with every attack. */
        private var fallsAfter = random.nextInt(60, 200).toDouble()
        private val pending = LinkedHashMap<Int, Long>()
        private val strengths = HashMap<Int, Int>()

        var charges = 0
        var struck = 0
        var finalScore: Int? = null
        var isAway = false
            private set
        val errors = mutableListOf<String>()
        val pendingIds: Set<Int> get() = pending.keys

        fun readFrames() {
            val frames = player.received
            while (read < frames.size) handle(frames[read++])
        }

        private fun handle(message: JsonNode) {
            if (message.text("type") == "error") errors += message.text("code")
            val frame = message.takeIf { it.text("type") == "game" }?.get("payload") ?: return
            when (frame.text("t")) {
                "start" -> startsAt = frame.get("startsAt").longValue()
                "charges" -> charges = frame.number("charges")
                "attacked" -> if (frame.text("toId") == player.hex) hasRavens(frame)
                "snapshot" -> {
                    charges = frame.number("charges")
                    frame.get("pending").toList().filter { it.number("id") !in strengths }.forEach(::hasRavens)
                }
            }
        }

        /** The app waits until the cowboy can be struck. */
        private fun hasRavens(attacked: JsonNode) {
            pending[attacked.number("id")] = world.time + random.nextLong(200, 6_000)
            strengths[attacked.number("id")] = attacked.number("strength")
        }

        fun disconnect() {
            isAway = true
            underway.clear()
            player.disconnect()
        }

        fun connect() {
            isAway = false
            read = player.received.size
            player.connect()
        }

        /** Another 100 ms of the run, which goes on without a connection too. */
        fun ride() {
            val seconds = (world.time - startsAt) / 1000.0
            if (finalScore == null && seconds > 0) {
                distance += minOf(135.0, 80 + 1.1 * seconds) / 10
                if (random.nextInt(50) == 0) lasso()
                score = maxOf(score, (distance / 10).toInt() + snails * 60)
                if (!isAway) pending.filterValues { it <= world.time }.keys.toList().forEach(::isStruckBy)
                if (seconds >= fallsAfter) fall(seconds) else goOn()
            }
            if (!isAway) while (underway.firstOrNull()?.let { it.first <= world.time } == true) player.game(underway.removeFirst().second)
        }

        private fun lasso() {
            snails++
            if (snails % 3 == 0) tell("""{"t":"charge","number":${snails / 3}}""")
        }

        private fun isStruckBy(id: Int) {
            pending -= id
            struck++
            fallsAfter -= strengths.getValue(id) * 0.6
            tell("""{"t":"struck","id":$id}""")
        }

        private fun goOn() {
            if (world.time % 200 == 0L) tell("""{"t":"ride","score":$score,"distance":${distance.toInt()},"height":0,"ride":"HORSE","wounds":0,"gap":45}""")
            if (charges > 0 && random.nextInt(30) == 0) tell("""{"t":"attack"}""")
        }

        private fun fall(seconds: Double) {
            finalScore = score
            tell("""{"t":"out","score":$score,"seconds":${seconds.toInt()}}""")
        }

        /** In order, each up to 300 ms late; without a connection it is lost. */
        private fun tell(payload: String) {
            if (isAway) return
            val arrives = maxOf(world.time + random.nextLong(300), underway.lastOrNull()?.first ?: 0L)
            underway += arrives to payload
        }
    }

    private fun startMatch(phones: Int, settings: String): List<Phone> {
        val players = List(phones) { world.player("phone$it") }
        val lobbyId = world.lobby("SCHNEAGG_RODEO_LIVE", *players.toTypedArray())
        players.first().send("""{"type":"setSettings","settings":$settings}""")
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*players.toTypedArray())
        return players.mapIndexed { index, player -> Phone(player, index) }
    }

    /** [during] is asked after every step. */
    private fun rideToTheEnd(phones: List<Phone>, during: (second: Double) -> Unit = {}) {
        repeat(3_800) { step ->
            if (watcher.games("matchEnd").isNotEmpty()) return
            world.pass(100)
            phones.forEach {
                it.readFrames()
                it.ride()
                it.readFrames()
            }
            during(step / 10.0)
        }
    }

    private val standings: Map<String, JsonNode> get() = watcher.games("matchEnd").single().get("standings").toList().associateBy { it.text("userId") }

    private fun assertEndedWell(phones: List<Phone>, players: Int) {
        assertEquals("ENDED", watcher.phase)
        assertEquals(players, standings.size)
        assertEquals(0, world.runningTimers)
        assertTrue(phones.flatMap { it.errors }.all { it == RodeoMatch.BUSY || it == RodeoMatch.NO_CHARGE }, "${phones.map { it.errors }}")
        val attacks = watcher.games("attacked")
        standings.forEach { (user, own) -> assertEquals(attacks.count { it.text("fromId") == user }, own.number("sent"), "attacks of $user") }
        assertEquals(attacks.size, attacks.map { it.number("id") }.toSet().size)
    }

    @Test
    fun `eight phones ride to the last one, the server counts what they did`() {
        val phones = startMatch(8, """{"mode":"LAST_RIDER"}""")
        rideToTheEnd(phones) { second ->
            if (second % 20 != 0.0) return@rideToTheEnd
            phones.filter { it.finalScore == null }.forEach { phone ->
                phone.disconnect()
                phone.connect()
                phone.readFrames()
                val snapshot = phone.player.games("snapshot").last()
                val told = snapshot.get("pending").toList().map { it.number("id") }.toSet()
                assertTrue(told.containsAll(phone.pendingIds), "${phone.player.name} after $second s waits for ${phone.pendingIds}, the server for $told")
            }
        }
        assertEndedWell(phones, players = 8)
        val fallen = phones.filter { it.finalScore != null && watcher.games("out").any { out -> out.text("userId") == it.player.hex } }
        assertTrue(fallen.size >= 7)
        fallen.forEach { assertEquals(it.finalScore, standings.getValue(it.player.hex).number("score"), it.player.name) }
        val outOrder = watcher.games("out").map { it.text("userId") }
        val places = outOrder.map { standings.getValue(it).number("place") }
        assertTrue(places.zipWithNext().all { (earlier, later) -> earlier >= later - 1 }, "places in the order of falling: $places")
        assertTrue(watcher.games("attacked").size > 10, "there were attacks")
    }

    @Test
    fun `with points one phone is away for a while, one for good`() {
        val phones = startMatch(5, """{"mode":"POINTS","botCount":"2"}""")
        val (away, gone) = phones
        rideToTheEnd(phones) { second ->
            if (second == 10.0) listOf(away, gone).forEach { it.disconnect() }
            if (second == 25.0) away.connect()
        }
        assertEndedWell(phones, players = 7)
        assertEquals(away.finalScore, standings.getValue(away.player.hex).number("score"), "what happened without a connection counts")
        assertTrue(standings.getValue(gone.player.hex).number("seconds") in 36..42, "out after half a minute of silence")
        val best = standings.values.maxOf { it.number("score") }
        assertTrue(standings.values.all { (it.number("place") == 1) == (it.number("score") == best) })
    }
}
