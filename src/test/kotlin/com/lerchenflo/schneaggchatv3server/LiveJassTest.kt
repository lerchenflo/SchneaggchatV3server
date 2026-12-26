package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.jass.JASS_DECK
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassCall
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.jass.Rank
import com.lerchenflo.schneaggchatv3server.games.live.jass.Suit
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Jass over the game socket (docs/live-jass-frames.md). The rules themselves are in JassRulesTest. */
class LiveJassTest {

    private val definition = JassLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val players = List(4) { world.player("player$it") }
    private val watcher = world.player("watcher")

    private val state: JsonNode get() = watcher.games("state").last()
    private val phase: String get() = state.get("phase").stringValue()
    private val step: Int get() = state.get("step").intValue()
    private val matchEnd: JsonNode? get() = watcher.games("matchEnd").singleOrNull()
    private val totals: List<Int> get() = state.get("totals").toList().map { it.intValue() }
    private val current: LivePlayer? get() = state.get("currentSeat").takeUnless { it.isNull }?.let { seat -> players.find { it.hex == seatAt(seat.intValue()).text("userId") } }
    private val trickWinner: LivePlayer get() = players.single { it.hex == seatAt(state.get("lastTrick").get("winnerSeat").intValue()).text("userId") }
    private fun seatAt(seat: Int): JsonNode = state.get("seats").get(seat)
    private fun seatOf(player: LivePlayer): JsonNode = state.get("seats").toList().single { it.text("userId") == player.hex }
    private val LivePlayer.hand: JsonNode get() = games("hand").last()
    private fun JsonNode.text(name: String): String? = get(name)?.takeUnless { it.isNull }?.stringValue()

    /** Every card anywhere in a frame. */
    private fun JsonNode.allCards(): List<JsonNode> = if (isObject && has("suit") && has("rank")) listOf(this) else toList().flatMap { it.allCards() }

    private fun LivePlayer.play(card: JsonNode, at: Int = step, weis: Boolean = true) =
        game("""{"t":"play","step":$at,"suit":"${card.text("suit")}","rank":"${card.text("rank")}","weis":$weis}""")
    private fun LivePlayer.call(call: String, at: Int = step) = game("""{"t":"call","step":$at,"call":"$call"}""")
    private fun LivePlayer.push(at: Int = step) = game("""{"t":"push","step":$at}""")

    private fun startMatch(humans: Int, settings: String = """"target":"500"""") {
        val playing = players.take(humans).toTypedArray()
        val lobbyId = world.lobby("JASS_LIVE", *playing)
        assertNull(players.first().send("""{"type":"setSettings","settings":{$settings}}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*playing)
    }

    /** The current player does something allowed. */
    private fun moveOn(random: Random) {
        val player = current ?: return world.pass(100)
        if (phase == "CALLING") {
            val calls = state.get("possibleCalls").toList().map { it.stringValue() }
            if (state.get("canPush").booleanValue() && random.nextBoolean()) assertNull(player.push()) else assertNull(player.call(calls.random(random)))
        } else {
            assertNull(player.play(player.hand.get("playable").toList().random(random)))
        }
    }

    @Test
    fun `no frame of a client ends the match of the others`() {
        val step: Pair<String, (JsonNode) -> List<Any?>> = "step" to { listOf(it.get("step")) }
        val names = { values: List<Enum<*>> -> { _: JsonNode -> values.map { "\"${it.name}\"" } } }
        world.surviveHostileInput(
            "JASS_LIVE", players, watcher, "state", settings = """{"noTrump":true}""",
            HostileFrame("call", step, "call" to names(JassCall.entries)),
            HostileFrame("push", step),
            HostileFrame("play", step, "suit" to names(Suit.entries), "rank" to names(Rank.entries), "weis" to { listOf(true, false) }),
            HostileFrame("back"),
        )
    }

    @Test
    fun `a whole match - everybody only ever sees the own hand, points add up`() {
        startMatch(humans = 4, settings = """"target":"500","noTrump":true""")
        val random = Random(4)
        while (matchEnd == null) moveOn(random)

        assertTrue(watcher.games("hand").isEmpty(), "a spectator gets no hand")
        val states = watcher.games("state")
        states.groupBy { it.get("round").intValue() }.forEach { (round, ofRound) ->
            val dealt = players.map { player -> cardsDealt(player, ofRound) }
            assertEquals(JASS_DECK.size, dealt.flatten().toSet().size, "round $round: four different hands")
            checkStatesHideCards(ofRound)
        }
        states.filter { it.text("phase") == "ROUND_DONE" }.forEach { done ->
            val points = done.get("roundScores").toList().filter { it.text("reason") == "TRICK" }.sumOf { it.get("points").intValue() }
            assertEquals(157, points)
        }
        checkEnd(states.last())
        assertTrue(players.all { it.hand.get("step") == states.last().get("step") && it.hand.get("playable").isEmpty }, "nobody may lead after the end")
    }

    private fun cardsDealt(player: LivePlayer, ofRound: List<JsonNode>): Set<JsonNode> {
        val steps = ofRound.map { it.get("step").intValue() }
        val hands = player.games("hand").filter { it.get("step").intValue() in steps }
        val dealt = hands.first().get("cards").toList().toSet()
        assertEquals(9, dealt.size)
        assertTrue(hands.all { hand -> dealt.containsAll(hand.allCards()) }, "only the own cards")
        return dealt
    }

    /** A state only has cards that lie or lay on the table, and the Weis of the team that writes them after the first trick. */
    private fun checkStatesHideCards(ofRound: List<JsonNode>) {
        val played = mutableSetOf<JsonNode>()
        ofRound.forEach { state ->
            played += state.get("table").allCards() + state.get("lastTrick").allCards()
            val tricks = state.get("tricksOfTeams").toList().sumOf { it.intValue() }
            val said = state.get("weis").toList()
            if (tricks == 0) assertTrue(said.all { it.get("cards").isNull }, "before the end of the first trick only points")
            assertTrue(said.filter { !it.get("cards").isNull }.map { it.get("seat").intValue() % 2 }.toSet().size <= 1, "only one team shows")
            val shown = said.flatMap { it.get("cards").allCards() }
            assertTrue((played + shown).containsAll(state.allCards()))
            assertEquals(state.get("table").size() + state.get("lastTrick").allCards().size + shown.size, state.allCards().size)
        }
    }

    private fun checkEnd(last: JsonNode) {
        assertEquals("MATCH_DONE", last.text("phase"))
        val end = matchEnd!!
        val winner = end.get("winnerTeam").intValue()
        assertTrue(end.get("totals").get(winner).intValue() >= 500 && end.get("totals").get(1 - winner).intValue() < 500)
        val winners = end.get("seats").toList().filter { it.get("team").intValue() == winner }.mapNotNull { it.text("userId") }
        assertEquals(winners.toSet(), end.get("winnerIds").toList().map { it.stringValue() }.toSet())
        assertEquals(end, watcher.lobby.get("results"))
        assertEquals("ENDED", watcher.phase)
        assertEquals(0, world.runningTimers)
    }

    @Test
    fun `refused moves`() {
        startMatch(humans = 4)
        val caller = current!!
        val other = players.first { it !== caller }
        assertEquals("NOT_YOUR_TURN", other.call("HERZ"))
        assertEquals("BAD_MOVE", caller.push(), "no pushing in the first round")
        assertEquals("BAD_MOVE", caller.call("BOCK"))
        assertEquals("BAD_MOVE", caller.play(caller.hand.get("cards").get(0)), "no trump yet")
        assertEquals("BAD_MESSAGE", caller.call("NOPE"))
        assertEquals(0, caller.hand.get("playable").size())
        assertNull(caller.call("HERZ"))
        assertEquals("PLAYING", phase)
        assertEquals("NOT_YOUR_TURN", caller.play(caller.hand.get("cards").get(0), at = step - 1), "an old step")
        assertEquals("BAD_MOVE", caller.play(other.hand.get("cards").get(0)), "a card of somebody else")
        assertEquals("BAD_MOVE", caller.call("LAUB"))
        assertEquals("NOT_PLAYER", watcher.play(caller.hand.get("cards").get(0)))
        listOf("""{"t":"play","step":2,"suit":"HERZ","rank":"SAU"}""", """{"t":"play","step":2,"suit":"X","rank":"SAU","weis":true}""", """{"t":"push"}""", """{"t":"x"}""", "{}")
            .forEach { assertEquals("BAD_MESSAGE", caller.game(it), it) }
        assertEquals(9, caller.hand.get("playable").size())
        assertNull(caller.play(caller.hand.get("cards").get(0)))
        assertEquals(8, caller.hand.get("cards").size())
        assertEquals(8, seatOf(caller).get("cardCount").intValue())
    }

    @Test
    fun `a finished trick stays on the table, a Weis can be kept quiet`() {
        startMatch(humans = 4)
        current!!.call("EICHEL")
        repeat(4) { current!!.let { it.play(it.hand.get("playable").get(0), weis = false) } }
        assertEquals("TRICK_DONE", phase)
        assertTrue(state.get("currentSeat").isNull)
        assertEquals(4, state.get("table").size())
        assertEquals(0, state.get("weis").size())
        assertTrue(players.filter { it !== trickWinner }.all { it.play(it.hand.get("cards").get(0)) == "NOT_YOUR_TURN" })
        world.pass(1_900)
        assertEquals("TRICK_DONE", phase)
        world.pass(100)
        assertEquals("PLAYING", phase)
        assertEquals(0, state.get("table").size())
        assertEquals(state.get("lastTrick").get("winnerSeat"), state.get("currentSeat"))
        assertEquals(4, state.get("lastTrick").get("cards").size())
        assertTrue(players.all { it.hand.get("weis").size() == 0 })
    }

    @Test
    fun `the winner of a trick may lead the next one while it still lies there`() {
        startMatch(humans = 4)
        current!!.call("EICHEL")
        repeat(4) { moveOn(Random(1)) }
        val winner = trickWinner
        val pause = step
        assertEquals("TRICK_DONE", phase)
        assertTrue(state.get("currentSeat").isNull)
        assertEquals(pause, winner.hand.get("step").intValue())
        assertEquals(winner.hand.get("cards"), winner.hand.get("playable"))
        assertTrue(players.filter { it !== winner }.all { it.hand.get("playable").isEmpty })
        assertEquals("BAD_MOVE", winner.call("HERZ"))
        world.pass(500)
        val (card, other) = winner.hand.get("playable").toList()
        assertNull(winner.play(card))
        assertEquals("PLAYING", phase)
        assertEquals(listOf(card), state.get("table").toList().map { it.get("card") })
        assertEquals((state.get("lastTrick").get("winnerSeat").intValue() + 1) % 4, state.get("currentSeat").intValue())
        assertEquals(world.time + 30_000, state.get("phaseEndsAt").longValue())
        assertEquals("NOT_YOUR_TURN", winner.play(other, at = pause))
    }

    @Test
    fun `a card led just too late for the pause still counts, once`() {
        startMatch(humans = 4)
        val callStep = step
        current!!.call("EICHEL")
        assertEquals("NOT_YOUR_TURN", current!!.play(current!!.hand.get("playable").get(0), at = callStep), "only after a trick")
        repeat(4) { moveOn(Random(1)) }
        val winner = trickWinner
        val pause = step
        world.pass(2_000)
        assertEquals("PLAYING", phase)
        val (card, other) = winner.hand.get("playable").toList()
        assertTrue(players.filter { it !== winner }.all { it.play(it.hand.get("cards").get(0), at = pause) == "NOT_YOUR_TURN" })
        assertEquals("NOT_YOUR_TURN", winner.play(card, at = pause - 1), "the step of the last trick")
        assertNull(winner.play(card, at = pause))
        assertEquals(listOf(card), state.get("table").toList().map { it.get("card") })
        assertEquals("NOT_YOUR_TURN", winner.play(other, at = pause))
    }

    @Test
    fun `after the last trick of a round nobody may lead`() {
        startMatch(humans = 4)
        while (phase != "TRICK_DONE" || state.get("tricksOfTeams").sumOf { it.intValue() } < 9) moveOn(Random(1))
        val lastCard = state.get("table").get(0).get("card")
        assertTrue(players.all { it.hand.get("playable").isEmpty })
        assertEquals("NOT_YOUR_TURN", trickWinner.play(lastCard))
        world.pass(2_000)
        assertEquals("ROUND_DONE", phase)
    }

    @Test
    fun `one person and three computer players, who take their time`() {
        startMatch(humans = 1)
        val me = players.first()
        assertEquals(listOf(me.hex, null, null, null), state.get("seats").toList().map { it.text("userId") })
        var moves = 0
        while (state.get("round").intValue() == 1) {
            if (current === me || state.get("currentSeat").isNull) {
                moveOn(Random(1))
            } else {
                val before = step
                world.pass(700)
                assertEquals(before, step, "a computer player thinks first")
                world.pass(100)
                assertTrue(step > before)
            }
            assertTrue(moves++ < 500, "stuck: $state")
        }
        assertNotEquals(listOf(0, 0), totals)
    }

    @Test
    fun `out of time - the computer plays, after two moves it doesn't wait any more, the person can come back`() {
        startMatch(humans = 1)
        val me = players.first()
        fun waitForMyMove() { while (current !== me) world.pass(100) }
        repeat(2) { missed ->
            waitForMyMove()
            assertEquals(missed == 2, seatOf(me).get("isAway").booleanValue())
            val before = step
            world.pass(30_900)
            assertEquals(before, step)
            world.pass(100)
            assertTrue(step > before)
        }
        assertTrue(seatOf(me).get("isAway").booleanValue())
        waitForMyMove()
        val before = step
        world.pass(900)
        assertTrue(step > before, "nobody waits any more")
        assertNull(me.game("""{"t":"back"}"""))
        assertTrue(!seatOf(me).get("isAway").booleanValue())
        waitForMyMove()
        val mine = step
        world.pass(5_000)
        assertEquals(mine, step)
        moveOn(Random(1))
        assertTrue(step > mine)
    }

    @Test
    fun `the computer plays for a lost player until they are back`() {
        startMatch(humans = 4)
        val lost = current!!
        lost.disconnect()
        world.pass(9_900)
        assertEquals("CALLING", phase)
        world.pass(200)
        assertEquals("PLAYING", phase)
        world.pass(1_000)
        assertEquals(8, seatOf(lost).get("cardCount").intValue())
        lost.connect()
        assertTrue(seatOf(lost).get("goneSince").isNull)
        assertEquals(8, lost.hand.get("cards").size())
        assertEquals(step, lost.hand.get("step").intValue())
        assertEquals(state, lost.games("state").last())
    }

    @Test
    fun `nobody waits for a player who left the lobby`() {
        startMatch(humans = 4)
        val left = current!!
        assertNull(left.send("""{"type":"leaveLobby"}"""))
        assertFalse(seatOf(left).get("goneSince").isNull)
        world.pass(1_000)
        assertEquals("PLAYING", phase)
    }

    @Test
    fun `a match nobody plays any more still ends`() {
        startMatch(humans = 1)
        var minutes = 0
        while (matchEnd == null) {
            assertTrue(minutes++ < 60, "stuck: $state")
            repeat(60) { if (matchEnd == null) world.pass(1_000) }
        }
        checkEnd(watcher.games("state").last())
    }

    // ── Lobby ──

    @Test
    fun `seats - picked teams first, the others clockwise`() {
        val (a, b, c, d) = List(4) { ObjectId.get() }
        fun seats(vararg players: Pair<ObjectId, Int?>) = definition.seatPlayers(players.map { (id, team) -> LobbyPlayer(id, team) })
        assertEquals(listOf(a, b, c, d), seats(a to null, b to null, c to null, d to null))
        assertEquals(listOf(a, null, b, null), seats(a to 0, b to 0))
        assertEquals(listOf(c, a, d, b), seats(a to 1, b to 1, c to null, d to null))
        assertEquals(listOf(b, a, null, null), seats(a to null, b to 0))
        assertEquals(listOf(a, null, null, null), seats(a to null))
    }

    @Test
    fun `two people play together against the computer unless both picked a team`() {
        val (a, b, c) = List(3) { ObjectId.get() }
        fun seats(vararg players: Pair<ObjectId, Int?>) = definition.seatPlayers(definition.pairedUp(players.map { (id, team) -> LobbyPlayer(id, team) }))
        assertEquals(listOf(a, null, b, null), seats(a to null, b to null))
        assertEquals(listOf(null, a, null, b), seats(a to null, b to 1))
        assertEquals(listOf(a, null, b, null), seats(a to 0, b to null))
        assertEquals(listOf(b, a, null, null), seats(a to 1, b to 0))
        assertEquals(listOf(a, b, c, null), seats(a to null, b to null, c to null))
    }

    @Test
    fun `a start needs four players without computer players, and two per team`() {
        val (anna, ben, cleo) = players
        world.lobby("JASS_LIVE", anna, ben, cleo)
        assertEquals(1, anna.lobby.get("botCount").intValue())
        fun tryStart(): String? {
            listOf(anna, ben, cleo).forEach { it.send("""{"type":"setReady","ready":true}""") }
            return anna.send("""{"type":"start"}""")
        }
        anna.send("""{"type":"setSettings","settings":{"bots":false}}""")
        assertEquals("TOO_FEW_PLAYERS", tryStart())
        anna.send("""{"type":"setSettings","settings":{"bots":true}}""")
        listOf(anna, ben, cleo).forEach { assertNull(it.send("""{"type":"setTeam","team":1}""")) }
        assertEquals("TOO_MANY_PLAYERS", tryStart())
        assertNull(cleo.send("""{"type":"setTeam","team":null}"""))
        assertNull(tryStart())
    }

    private fun firstCalls(): Set<String> = state.get("possibleCalls").toList().map { it.stringValue() }.toSet()

    @Test
    fun `in the first round only a suit can be called`() {
        startMatch(humans = 4)
        assertEquals(JassCall.WITH_TRUMP.map { it.name }.toSet(), firstCalls())
        assertEquals("BAD_MOVE", current!!.call("GEISS"))
    }

    @Test
    fun `the lobby can allow every mode from the first round on`() {
        startMatch(humans = 4, settings = """"firstRoundTrumpOnly":false""")
        assertEquals(JassCall.entries.map { it.name }.toSet(), firstCalls())
        assertEquals(false, state.get("canPush").booleanValue())
        assertNull(current!!.call("GEISS"))
        assertEquals("PLAYING", phase)
    }

    private fun drops(cards: JsonNode): List<Any?> = cards.toList().map { card -> listOf("dropX", "dropY").map { name -> card.get(name).takeUnless { it.isNull }?.doubleValue() } }

    private fun LivePlayer.playDropped(card: JsonNode, x: Double, y: Double) =
        game("""{"t":"play","step":$step,"suit":"${card.text("suit")}","rank":"${card.text("rank")}","weis":false,"dropX":$x,"dropY":$y}""")

    @Test
    fun `a dropped card lies there for everybody, also in the pause and after a reconnect`() {
        startMatch(humans = 4, settings = """"messyPile":true""")
        assertNull(current!!.call(state.get("possibleCalls").get(0).stringValue()))
        assertNull(current!!.run { playDropped(hand.get("playable").get(0), .5, -.25) })
        assertNull(current!!.run { play(hand.get("playable").get(0)) })
        assertNull(current!!.run { playDropped(hand.get("playable").get(0), 9.0, 0.0) })
        val lying = listOf(listOf(.5, -.25), listOf(null, null), listOf(1.0, 0.0))
        assertEquals(lying, drops(state.get("table")))
        players[0].connect()
        assertEquals(lying, drops(players[0].games("state").last().get("table")))
        assertNull(current!!.run { play(hand.get("playable").get(0)) })
        assertEquals("TRICK_DONE", phase)
        assertEquals(lying.plusElement(listOf(null, null)), drops(state.get("table")))
        assertEquals(drops(state.get("table")), drops(state.get("lastTrick").get("cards")))
    }

    @Test
    fun `without a messy pile nobody hears where a card was dropped`() {
        startMatch(humans = 4)
        assertNull(current!!.call(state.get("possibleCalls").get(0).stringValue()))
        assertNull(current!!.run { playDropped(hand.get("playable").get(0), .5, -.25) })
        assertEquals(listOf<Any?>(listOf(null, null)), drops(state.get("table")))
    }
}
