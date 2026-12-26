package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoColor
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoLiveDefinition
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Schneaggo over the game socket (docs/live-schneaggo-frames.md). The rules themselves are in SchneaggoRulesTest. */
class LiveSchneaggoTest {

    private val definition = SchneaggoLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val players = List(4) { world.player("player$it") }
    private val watcher = world.player("watcher")
    private val random = Random(7)

    private val state: JsonNode get() = watcher.games("state").last()
    private val step: Int get() = state.int("step")
    private val phase: String get() = state.get("phase").stringValue()
    private val current: LivePlayer get() = players.single { it.hex == state.get("seats").get(state.int("currentSeat")).get("userId").stringValue() }
    private fun seatOf(player: LivePlayer): JsonNode = state.get("seats").toList().single { it.get("userId").stringValue() == player.hex }
    private val LivePlayer.hand: JsonNode get() = games("hand").last()
    private fun JsonNode.int(name: String): Int = get(name).intValue()
    private fun JsonNode.ids(name: String): List<Int> = get(name).toList().map { it.intValue() }
    private fun LivePlayer.can(name: String): Boolean = hand.get(name).booleanValue()

    private fun LivePlayer.draw(at: Int = step) = game("""{"t":"draw","step":$at}""")
    private fun LivePlayer.pass(at: Int = step) = game("""{"t":"pass","step":$at}""")
    private fun LivePlayer.play(cardId: Int, at: Int = step): String? {
        val target = (seatOf(this).int("seat") + 1) % state.get("seats").size()
        return game("""{"t":"play","step":$at,"cardId":$cardId,"color":"${SchneaggoColor.entries.random(random)}","targetSeat":$target}""")
    }

    private fun startMatch(people: Int, settings: String = """"rounds":"1"""") {
        val playing = players.take(people).toTypedArray()
        val lobbyId = world.lobby("SCHNEAGGO_LIVE", *playing)
        assertNull(players.first().send("""{"type":"setSettings","settings":{$settings}}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*playing)
        assertEquals("RUNNING", watcher.phase)
    }

    /** The current player plays something, or draws and passes. */
    private fun moveOn() {
        val player = current
        val card = player.hand.ids("playable").randomOrNull(random)
        assertNull(if (card != null) player.play(card) else if (player.can("canDraw")) player.draw() else player.pass())
    }

    private fun playUntil(what: String, isDone: () -> Boolean) {
        repeat(20_000) {
            if (isDone()) return
            if (phase == "PLAYING") moveOn() else world.pass(500)
        }
        assertTrue(isDone(), what)
    }

    @Test
    fun `no frame of a client ends the match of the others`() {
        val step: Pair<String, (JsonNode) -> List<Any?>> = "step" to { listOf(it.get("step")) }
        val cards: Pair<String, (JsonNode) -> List<Any?>> = "cardId" to { (1..60).toList() }
        val seats: (JsonNode) -> List<Any?> = { listOf(0, 1, 2, 3) }
        world.surviveHostileInput(
            "SCHNEAGGO_LIVE", players, watcher, "state", settings = """{"throwIn":true}""",
            HostileFrame("play", step, cards, "color" to { SchneaggoColor.entries.map { "\"${it.name}\"" } }, "targetSeat" to seats),
            HostileFrame("throwIn", step, cards),
            HostileFrame("draw", step),
            HostileFrame("pass", step),
            HostileFrame("call"),
            HostileFrame("catch", "seat" to seats),
            HostileFrame("back"),
        )
    }

    @Test
    fun `a whole match - points add up, the winner begins, nobody sees foreign cards`() {
        startMatch(people = 4, settings = """"rounds":"3"""")
        playUntil("the match ends") { watcher.phase == "ENDED" }

        val states = watcher.games("state")
        val roundEnds = states.filter { it.get("phase").stringValue() != "PLAYING" }.distinctBy { it.int("round") }
        assertEquals(listOf(1, 2, 3), roundEnds.map { it.int("round") })
        assertEquals("MATCH_DONE", roundEnds.last().get("phase").stringValue())
        val firstWinner = roundEnds.first().int("roundWinnerSeat")
        assertEquals(firstWinner, states.first { it.int("round") == 2 }.int("currentSeat"))
        assertEquals(0, roundEnds.first().get("seats").get(firstWinner).int("cardCount"))

        val places = watcher.games("matchEnd").single().get("places").toList()
        assertEquals(roundEnds.sumOf { it.int("roundPoints") }, places.sumOf { it.int("points") })
        assertEquals(places.sortedByDescending { it.int("points") }, places)
        assertEquals(1, places.first().int("place"))

        assertTrue(watcher.games("hand").isEmpty(), "a spectator gets no hand")
        states.forEach { frame ->
            assertFalse(frame.has("cards"))
            val move = frame.get("lastMove")
            if (move.get("kind")?.stringValue() == "DREW") assertTrue(move.get("card").isNull, "a drawn card stays secret")
        }
        players.forEach { player ->
            val counts = states.associate { it.int("step") to it.get("seats").toList().single { seat -> seat.get("userId").stringValue() == player.hex }.int("cardCount") }
            player.games("hand").groupBy { it.int("step") }.forEach { (step, hands) -> assertEquals(counts[step], hands.last().get("cards").size()) }
        }
    }

    @Test
    fun `refused moves - not the turn, old step, watcher, broken frames`() {
        startMatch(people = 2)
        val player = current
        val other = players.first { it !== player && it in players.take(2) }
        assertEquals("NOT_YOUR_TURN", other.draw())
        assertEquals("NOT_YOUR_TURN", player.draw(at = step - 1))
        assertEquals("NOT_PLAYER", watcher.draw())
        assertEquals("BAD_MOVE", player.play(cardId = 9_999))
        assertEquals("BAD_MOVE", player.pass())
        listOf("""{"t":"play","step":1}""", """{"t":"play","step":1,"cardId":"1"}""", """{"t":"play","step":1,"cardId":1,"color":"RED"}""", """{"t":"catch"}""", """{"t":"x"}""", "{}")
            .forEach { assertEquals("BAD_MESSAGE", player.game(it), it) }
        assertEquals("BAD_MOVE", other.game("""{"t":"throwIn","step":$step,"cardId":1}"""), "throwing in is off")
        assertNull(other.game("""{"t":"throwIn","step":${step - 1},"cardId":1}"""), "too late is no error")
        assertNull(other.game("""{"t":"catch","seat":0}"""), "nobody to catch is no error")
    }

    @Test
    fun `catching and calling keep the step, so the current player can still move`() {
        startMatch(people = 3, settings = """"rounds":"5","penaltyCards":"3"""")
        fun forgetful() = players.take(3).find { seatOf(it).get("isCatchable").booleanValue() }

        playUntil("somebody forgets to call") { forgetful() != null }
        val caught = checkNotNull(forgetful())
        val stepBefore = step
        val catcher = players.take(3).first { it !== caught }
        assertNull(catcher.game("""{"t":"catch","seat":${seatOf(caught).int("seat")}}"""))
        assertEquals(stepBefore, step)
        assertEquals(4, seatOf(caught).int("cardCount"))
        assertEquals("CAUGHT", state.get("lastMove").get("kind").stringValue())
        assertEquals(listOf(seatOf(catcher).int("seat"), seatOf(caught).int("seat"), 3), listOf("seat", "targetSeat", "drawnCount").map { state.get("lastMove").int(it) })
        assertNull(current.draw(at = stepBefore))

        playUntil("somebody forgets again") { forgetful() != null }
        val calling = checkNotNull(forgetful())
        assertTrue(calling.can("canCall"))
        val stepOfCall = step
        assertNull(calling.game("""{"t":"call"}"""))
        assertEquals(stepOfCall, step)
        assertTrue(seatOf(calling).get("hasCalled").booleanValue())
        assertFalse(seatOf(calling).get("isCatchable").booleanValue())
    }

    @Test
    fun `out of time - one card and the next player, after two missed moves the computer plays until the person is back`() {
        startMatch(people = 2, settings = """"rounds":"1","moveSeconds":"10"""")
        val sleepy = current
        world.pass(10_900)
        assertEquals(sleepy, current)
        world.pass(100)
        assertNotEquals(sleepy, current)
        assertEquals("DREW", state.get("lastMove").get("kind").stringValue())
        assertFalse(seatOf(sleepy).get("isAway").booleanValue())

        playUntil("the sleepy one again") { current === sleepy }
        world.pass(11_000)
        assertTrue(seatOf(sleepy).get("isAway").booleanValue())
        playUntil("the sleepy one a third time") { current === sleepy }
        val stepBefore = step
        world.pass(2_500)
        assertTrue(step > stepBefore, "the computer plays at its own pace")
        assertNull(sleepy.game("""{"t":"back"}"""))
        assertFalse(seatOf(sleepy).get("isAway").booleanValue())
    }

    @Test
    fun `a lost connection - the computer takes over after a while, coming back brings state and hand`() {
        startMatch(people = 2)
        val lost = current
        lost.disconnect()
        assertFalse(seatOf(lost).get("goneSince").isNull)
        world.pass(9_000)
        assertEquals(lost, current)
        val stepBefore = step
        world.pass(1_500)
        assertTrue(step > stepBefore)
        lost.connect()
        assertTrue(seatOf(lost).get("goneSince").isNull)
        assertEquals(step, lost.hand.int("step"))
        assertEquals(step, lost.games("state").last().int("step"))
    }

    @Test
    fun `alone against computer players, also with 50 seats`() {
        for (bots in listOf(1, 3, 49)) {
            startMatch(people = 1, settings = """"rounds":"1","throwIn":true,"botCount":"$bots"""")
            assertEquals(bots + 1, state.get("seats").size())
            val before = watcher.games("matchEnd").size
            repeat(40_000) { if (watcher.phase == "RUNNING") world.pass(500) }
            assertEquals(before + 1, watcher.games("matchEnd").size, "$bots computer players finish: ${watcher.all("error")}")
            (players.take(1) + watcher).forEach { it.send("""{"type":"leaveLobby"}""") }
            watcher.received.clear()
        }
    }

    @Test
    fun `computer players take 2 and a half seconds, from 10 seats on 1 and a half`() {
        for ((bots, millis) in listOf(3 to 2_500L, 8 to 2_500L, 9 to 1_500L)) {
            startMatch(people = 1, settings = """"rounds":"1","botCount":"$bots"""")
            repeat(40) {
                if (phase != "PLAYING") return@repeat
                if (seatOf(players.first()).int("seat") == state.int("currentSeat")) return@repeat moveOn()
                val stepBefore = step
                world.pass(millis - 100)
                assertEquals(stepBefore, step)
                world.pass(100)
                assertEquals(stepBefore + 1, step)
            }
            (players.take(1) + watcher).forEach { it.send("""{"type":"leaveLobby"}""") }
            watcher.received.clear()
        }
    }

    @Test
    fun `a dropped card lies there for everybody, only with a messy pile`() {
        for (isMessy in listOf(true, false)) LiveSchneaggoTest().apply {
            startMatch(people = 2, settings = """"rounds":"1","messyPile":$isMessy""")
            while (current.hand.ids("playable").isEmpty()) moveOn()
            val (player, card) = current to current.hand.ids("playable").first()
            assertNull(player.game("""{"t":"play","step":$step,"cardId":$card,"color":"${SchneaggoColor.entries.first()}","targetSeat":${1 - seatOf(player).int("seat")},"dropX":0.5,"dropY":-3}"""))
            fun drop() = listOf("dropX", "dropY").map { name -> state.get("lastMove").get(name).takeUnless { it.isNull }?.doubleValue() }
            assertEquals(if (isMessy) listOf(.5, -1.0) else listOf(null, null), drop())
            moveOn()
            assertEquals(listOf(null, null), drop(), "the next one was not dropped")
        }
    }
}
