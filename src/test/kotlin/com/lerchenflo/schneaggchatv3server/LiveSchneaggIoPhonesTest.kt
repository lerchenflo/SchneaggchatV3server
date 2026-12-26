package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.SchneaggIoLiveDefinition
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Whole matches with phones that only know what the frames tell them, with bad connections and people who come and go. */
class LiveSchneaggIoPhonesTest {

    private val world: LiveWorld = LiveWorld(SchneaggIoLiveDefinition().apply { now = { world.time } })

    private fun JsonNode.text(name: String) = get(name).stringValue()
    private fun JsonNode.int(name: String) = get(name).intValue()
    private fun JsonNode.node(name: String): JsonNode? = get(name)?.takeUnless { it.isNull }
    private fun JsonNode.list(name: String): List<JsonNode> = node(name)?.toList().orEmpty()
    private fun JsonNode.rows(name: String): List<List<Int>> = list(name).map { row -> row.toList().map { it.intValue() } }

    /** What an app has on the screen. */
    private data class Picture(
        val land: List<Int>,
        val trails: Map<Int, List<Int>>,
        val snails: List<JsonNode>,
        val scores: Map<Int, List<Int>>,
        val regionOwners: Map<Int, Int>,
        val pickups: List<JsonNode>,
        val held: List<JsonNode>,
        val effects: List<JsonNode>,
        val slots: List<JsonNode>,
    )

    private inner class Phone(val player: LivePlayer, private val random: Random) {
        private var land = IntArray(0)
        private val trails = HashMap<Int, List<Int>>()
        private var snails = emptyList<JsonNode>()
        private var scores = emptyMap<Int, List<Int>>()
        private var regionOwners = emptyMap<Int, Int>()
        private var pickups = emptyList<JsonNode>()
        private var held = emptyList<JsonNode>()
        private var effects = emptyList<JsonNode>()
        private var slots = emptyList<JsonNode>()
        private var nextTick: Int? = null
        private var angle = 0.0
        private val reportsPosition = random.nextBoolean()
        private val underway = ArrayDeque<Pair<Long, String>>()

        val roundEnds = mutableListOf<JsonNode>()

        /** The people of the team that won, of every round. */
        val roundWinners = mutableListOf<List<String>>()
        var matchEnd: JsonNode? = null
            private set
        val refusals = mutableListOf<String>()
        var isAway = false
            private set
        val isInRound: Boolean get() = nextTick != null

        val picture: Picture
            get() = Picture(land.toList(), trails.filterValues { it.isNotEmpty() }, snails, scores, regionOwners.filterValues { it >= 0 }, pickups, held, effects, slots)

        val slot: JsonNode? get() = slots.singleOrNull { it.node("userId")?.stringValue() == player.hex }

        fun readFrames() {
            val frames = player.received.toList()
            player.received.clear()
            for (message in frames) when (message.text("type")) {
                "game" -> handle(message.get("payload"))
                "error" -> refusals += message.text("code")
            }
        }

        private fun handle(frame: JsonNode) {
            when (frame.text("t")) {
                "roundStart" -> {
                    land = IntArray(frame.get("map").int("size").let { it * it }) { -1 }
                    slots = frame.list("slots")
                    nextTick = null
                }
                "snapshot" -> {
                    land.fill(-1)
                    trails.clear()
                    frame.rows("owners").forEach(::own)
                    frame.rows("trails").forEach(::grow)
                    snails = frame.list("snails")
                    scores = frame.rows("scores").associateBy { it.first() }
                    regionOwners = frame.rows("regionOwners").associate { (region, team) -> region to team }
                    pickups = frame.list("pickups")
                    held = frame.list("held")
                    effects = frame.list("effects")
                    nextTick = frame.int("tick")
                    val dead = frame.list("dead").map { it.get(0).intValue() }.toSet()
                    assertEquals(slots.map { it.int("slot") }.toSet() - snails.map { it.get(0).intValue() }.toSet(), dead, "whoever is not dead is on the map")
                }
                "tick" -> {
                    assertEquals(nextTick, frame.int("tick"), "${player.name}: no tick is missing")
                    nextTick = frame.int("tick") + 1
                    frame.list("trailClear").forEach { trails -= it.intValue() }
                    frame.rows("trailAdd").forEach(::grow)
                    frame.rows("own").forEach(::own)
                    snails = frame.list("snails")
                    scores = scores + frame.rows("scores").associateBy { it.first() }
                    regionOwners = regionOwners + frame.rows("regionOwners").associate { (region, team) -> region to team }
                    frame.node("pickups")?.let { pickups = it.toList() }
                    frame.node("held")?.let { held = it.toList() }
                    frame.node("effects")?.let { effects = it.toList() }
                    frame.node("slots")?.let { slots = it.toList() }
                }
                "roundEnd" -> {
                    if (roundEnds.none { it.int("round") == frame.int("round") }) {
                        roundEnds.add(frame)
                        roundWinners += slots.filter { it.int("team") == frame.node("winnerTeam")?.intValue() }.mapNotNull { it.node("userId")?.stringValue() }
                    }
                    frame.list("results").forEach { result ->
                        val (_, points, kills) = scores.getValue(result.int("slot"))
                        assertEquals(points to kills, result.int("points") to result.int("kills"), "the result is what the phones had on the screen")
                    }
                }
                "matchEnd" -> matchEnd = frame
            }
        }

        private fun own(row: List<Int>) = land.fill(row[0], row[1], row[1] + row[2])
        private fun grow(row: List<Int>) { trails[row.first()] = trails[row.first()].orEmpty() + row.drop(1) }

        fun disconnect() {
            isAway = true
            underway.clear()
            player.disconnect()
        }

        fun connect() {
            isAway = false
            player.connect()
            readFrames()
        }

        /** Another 100 ms: curves, now and then an extra, all of it up to 300 ms late. */
        fun play() {
            if (isAway || matchEnd != null) return
            angle += random.nextDouble(-0.5, 0.6)
            val own = slot?.let { slot -> snails.find { it.get(0).intValue() == slot.int("slot") } }
            if (own != null) {
                tell("""{"t":"steer","angle":$angle${if (reportsPosition) positionAfter(own) else ""}}""")
                if (held.any { it.int("slot") == slot!!.int("slot") } && random.nextInt(20) == 0) tell("""{"t":"useExtra"}""")
            }
            while (underway.firstOrNull()?.let { it.first <= world.time } == true) player.game(underway.removeFirst().second)
        }

        private fun positionAfter(own: JsonNode): String {
            val way = IoTuning.SPEED * 0.1
            return ""","x":${own.get(1).doubleValue() + cos(angle) * way},"y":${own.get(2).doubleValue() + sin(angle) * way}"""
        }

        private fun tell(payload: String) {
            val arrives = maxOf(world.time + random.nextLong(300), underway.lastOrNull()?.first ?: 0L)
            underway += arrives to payload
        }
    }

    private fun assertSnapshotFits(phone: Phone) {
        val before = phone.picture
        phone.disconnect()
        phone.connect()
        val after = phone.picture
        // A bot steered for the moment in between
        fun Picture.comparable() = copy(slots = slots.map { it.get("userId") }, land = emptyList())
        assertEquals(before.comparable(), after.comparable(), "${phone.player.name}: the snapshot and the frames before")
        assertEquals(before.land, after.land, "${phone.player.name}: land")
    }

    /** What the rounds told adds up to the end of the match, for everybody who played from the start. */
    private fun assertAddsUp(phones: List<Phone>, watcher: Phone) {
        val matchEnd = watcher.matchEnd!!
        for (phone in phones) {
            val rounds = watcher.roundEnds.map { round -> round.list("results").single { it.node("userId")?.stringValue() == phone.player.hex } }
            val total = matchEnd.list("results").single { it.node("userId")?.stringValue() == phone.player.hex }
            assertEquals(rounds.sumOf { it.int("points") } to rounds.sumOf { it.int("kills") }, total.int("points") to total.int("kills"), "${phone.player.name} in all rounds")
            val team = matchEnd.list("teamResults").single { it.int("team") == phone.slot!!.int("team") }
            assertEquals(watcher.roundWinners.count { phone.player.hex in it }, team.int("roundsWon"), "rounds ${phone.player.name} won")
        }
    }

    private fun playMatch(seed: Int, people: Int, settings: String, joinsAfter: Int? = null) {
        val random = Random(seed)
        val phones = List(people) { Phone(world.player("phone$seed-$it"), Random(seed * 100 + it)) }
        val watcher = Phone(world.player("watcher$seed"), Random(seed))
        val everybody = phones + watcher
        val all = phones.map { it.player }.toTypedArray()
        val lobbyId = world.lobby("SCHNEAGG_IO", *all)
        assertEquals(null, all.first().send("""{"type":"setSettings","settings":$settings}"""))
        watcher.player.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*all)
        val away = phones.last()
        for (step in 0 until 12_000) {
            everybody.forEach { it.readFrames() }
            if (watcher.matchEnd != null) break
            // Before anybody plays: an extra used between two ticks is in a snapshot at once, the others hear of it with the next tick
            if (step % 9 == 0) everybody.random(random).takeIf { !it.isAway && it.isInRound }?.let(::assertSnapshotFits)
            everybody.forEach { it.play() }
            everybody.forEach { it.readFrames() }
            if (people > 1 && step % 400 == 100) away.disconnect()
            if (people > 1 && step % 400 == 250) away.connect()
            if (step == joinsAfter) watcher.player.send("""{"type":"joinMatch","join":true}""")
            val users = watcher.picture.slots.mapNotNull { it.node("userId")?.stringValue() }
            assertEquals(users.distinct(), users, "nobody has two snails")
            if (watcher.isInRound) assertTrue(phones.all { it.player.hex in users }, "everybody keeps a snail")
            world.pass(100)
        }
        println("MATCH $seed: rounds ${watcher.roundEnds.map { it.text("reason") }}, watcher plays ${watcher.slot != null}, refused ${everybody.flatMap { it.refusals }.groupingBy { it }.eachCount()}")
        assertAddsUp(phones, watcher)
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `teams with extras`() = playMatch(1, people = 4, """{"mode":"TEAMS","teamCount":"2","botCount":"4","roundLength":"120","joinRunning":"EVERYONE"}""", joinsAfter = 200)

    @Test
    fun `alone against bots, whoever dies goes on as one of them, best of three`() =
        playMatch(2, people = 5, """{"mode":"SOLO","bestOf":"3","respawn":"BOT","botCount":"7","roundLength":"120","joinRunning":"EVERYONE"}""")

    @Test
    fun `without a zone everybody comes back`() = playMatch(3, people = 3, """{"mode":"SOLO","zone":"OFF","respawn":"FREE","roundLength":"120","botCount":"5","joinRunning":"EVERYONE"}""", joinsAfter = 300)

    @Test
    fun `best of three in teams, a viewer joins in the middle`() =
        playMatch(4, people = 6, """{"mode":"TEAMS","teamCount":"3","bestOf":"3","respawn":"BOT","botCount":"6","zone":"CLOSE_COMPLETELY","roundLength":"120","joinRunning":"EVERYONE"}""", joinsAfter = 400)
}
