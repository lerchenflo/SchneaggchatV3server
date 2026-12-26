package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockBonus
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockContract
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockSuit
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tarock as a live match: what everybody gets to see, computer players, the clock (docs/live-tarock-frames.md). */
class LiveTarockTest {

    private val definition = TarockLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val players = List(4) { world.player("player$it") }
    private val watcher = world.player("watcher")

    private val state: JsonNode get() = watcher.games("state").last()
    private val tablePhase: String get() = state.get("phase").stringValue()
    private val step: Int get() = state.get("step").intValue()
    private val LivePlayer.hand: JsonNode get() = games("hand").last()
    private fun JsonNode.items(name: String): List<JsonNode> = get(name).toList()

    private fun startMatch(humans: Int, settings: String = """"rounds":"4"""") {
        val playing = players.take(humans).toTypedArray()
        val lobbyId = world.lobby("TAROCK_LIVE", *playing)
        assertNull(players.first().send("""{"type":"setSettings","settings":{$settings}}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*playing)
    }

    private fun current(): LivePlayer? {
        val seat = state.get("currentSeat").takeUnless { it.isNull }?.intValue() ?: return null
        return players.find { it.hex == state.items("seats")[seat].get("userId").takeUnless { id -> id.isNull }?.stringValue() }
    }

    /** One of the moves the own hand frame offers. */
    private fun LivePlayer.moveAtRandom(random: Random): String? {
        val hand = hand
        fun act(rest: String) = game("""{"step":${hand.get("step")},$rest}""")
        fun some(name: String, share: Int) = hand.items(name).filter { random.nextInt(share) == 0 }
        return when (tablePhase) {
            "BIDDING" -> {
                val bid = hand.items("bids").randomOrNull(random)?.takeUnless { hand.get("canPass").booleanValue() && random.nextInt(3) > 0 }
                if (bid == null) act(""""t":"pass"""") else act(""""t":"bid","contract":$bid""")
            }
            "CALLING_KING" -> act(""""t":"call","card":${hand.items("callable").random(random)}""")
            "CHOOSING_TALON" -> if (hand.get("canGiveUp").booleanValue() && random.nextBoolean()) act(""""t":"giveUp"""") else act(""""t":"half","index":${random.nextInt(2)}""")
            "LAYING_AWAY" -> {
                val must = hand.items("mustLayAway")
                act(""""t":"layAway","cards":${(must + (hand.items("canLayAway") - must.toSet()).shuffled(random)).take(hand.get("layAwayCount").intValue())}""")
            }
            "ANNOUNCING" -> act(""""t":"announce","bonuses":${some("canAnnounce", 6).filter { it.stringValue() != "VALAT" }},"doubles":${some("canDouble", 4)}""")
            "PLAYING" -> act(""""t":"play","card":${hand.items("playable").random(random)}""")
            else -> error("Nobody moves in $tablePhase")
        }
    }

    private fun playMatch(random: Random) {
        var moves = 0
        while (watcher.games("matchEnd").isEmpty()) {
            val player = current()
            if (player == null) world.pass(500) else assertNull(player.moveAtRandom(random), "$tablePhase ${player.hand}")
            assertTrue(moves++ < 5_000, "stuck: $state")
        }
    }

    @Test
    fun `whole matches of four, everything the hand offers is allowed, the points add up`() {
        for (seed in 1..12) LiveTarockTest().apply {
            startMatch(humans = 4)
            playMatch(Random(seed))
            val end = watcher.games("matchEnd").single()
            assertEquals(0, end.items("totals").sumOf { it.intValue() })
            assertEquals(4, end.get("rounds").intValue())
            val results = watcher.games("state").filter { it.get("phase").stringValue() == "ROUND_DONE" }.distinctBy { it.get("round").intValue() }
            assertEquals(4, results.size)
            assertTrue(results.all { it.get("talon").size() == 2 && !it.get("result").isNull })
            assertEquals(4, results.map { it.get("dealerSeat").intValue() }.toSet().size, "everybody deals once")
        }
    }

    @Test
    fun `nobody gets to know what is secret`() {
        for (seed in 1..12) LiveTarockTest().apply {
            startMatch(humans = 4)
            playMatch(Random(seed))
            for (frame in watcher.games("state")) {
                val phase = frame.get("phase").stringValue()
                val isDone = phase == "ROUND_DONE"
                val contract = frame.get("contract").takeUnless { it.isNull }?.let { TarockContract.valueOf(it.stringValue()) }
                val shown = (frame.items("table").map { it.get("card") } + frame.items("laidAwayOpen")).toSet()
                assertTrue(watcher.games("hand").isEmpty(), "a watcher gets no cards")
                if (contract?.isOuvert != true) assertEquals(0, frame.get("openHands").size())
                if (phase == "BIDDING" || phase == "CALLING_KING") assertEquals(0, frame.get("talon").size())
                if (contract == TarockContract.SECHSERDREIER && !isDone) assertEquals(0, frame.get("talon").size())
                if (frame.get("isFourthKing").booleanValue() && !isDone && frame.get("partnerSeat").isNull && !frame.get("isAlone").booleanValue()) assertTrue(frame.get("calledCard").isNull)
                if (!frame.get("partnerSeat").isNull && !isDone) {
                    val partner = frame.get("partnerSeat").intValue()
                    val hasSpoken = frame.items("announcements").any { it.get("seat").intValue() == partner } || frame.get("doubles").size() > 0
                    val round = frame.get("round").intValue()
                    val wasPlayed = watcher.games("state").takeWhile { it != frame }.filter { it.get("round").intValue() == round }.any { before -> before.items("table").any { it.get("card") == frame.get("calledCard") } }
                    assertTrue(hasSpoken || wasPlayed || frame.get("calledCard") in shown, "$frame")
                }
            }
        }
    }

    @Test
    fun `one person and three computer players, to the end`() {
        startMatch(humans = 1)
        assertEquals(3, state.items("seats").count { it.get("userId").isNull })
        assertEquals(listOf(3, 1), listOf("botCount", "minPlayers").map { players[0].lobby.get(it).intValue() })
        playMatch(Random(2))
        assertEquals(4, watcher.games("matchEnd").single().get("rounds").intValue())
    }

    @Test
    fun `a match nobody plays any more still ends`() {
        startMatch(humans = 2)
        repeat(4_000) { if (watcher.games("matchEnd").isEmpty()) world.pass(1_000) }
        assertEquals(0, watcher.games("matchEnd").single().items("totals").sumOf { it.intValue() })
    }

    @Test
    fun `out of turn, too late, not allowed`() {
        startMatch(humans = 4)
        val now = current()!!
        val other = players.first { it !== now }
        assertEquals("NOT_YOUR_TURN", other.game("""{"t":"pass","step":$step}"""))
        assertEquals("NOT_YOUR_TURN", now.game("""{"t":"pass","step":${step - 1}}"""))
        assertEquals("BAD_MOVE", now.game("""{"t":"bid","step":$step,"contract":"RUFER"}"""))
        assertEquals("BAD_MESSAGE", now.game("""{"t":"bid","step":$step,"contract":"SKAT"}"""))
        assertEquals("BAD_MOVE", now.game("""{"t":"play","step":$step,"card":{"suit":"HERZ","rank":1}}"""))
        assertEquals("BAD_MESSAGE", now.game("""{"t":"announce","step":$step,"bonuses":["X"],"doubles":[]}"""))
        assertEquals("NOT_PLAYER", watcher.game("""{"t":"pass","step":$step}"""))
        assertNull(now.game("""{"t":"pass","step":$step}"""))
        assertEquals(setOf("suit", "rank"), now.hand.items("cards").first().propertyNames().toSet())
    }

    @Test
    fun `without computer players four people are needed`() {
        world.lobby("TAROCK_LIVE", players[0], players[1])
        assertNull(players[0].send("""{"type":"setSettings","settings":{"bots":false}}"""))
        assertEquals(4, players[0].lobby.get("minPlayers").intValue())
        players.take(2).forEach { it.send("""{"type":"setReady","ready":true}""") }
        assertEquals("TOO_FEW_PLAYERS", players[0].send("""{"type":"start"}"""))
    }

    @Test
    fun `no frame of a client ends the match of the others`() {
        val step: Pair<String, (JsonNode) -> List<Any?>> = "step" to { listOf(it.get("step")) }
        fun names(values: List<Enum<*>>) = { _: JsonNode -> values.map { "\"${it.name}\"" } }
        val card = { _: JsonNode -> TarockSuit.entries.flatMap { suit -> (1..22).map { """{"suit":"$suit","rank":$it}""" } } }
        world.surviveHostileInput(
            "TAROCK_LIVE", players, watcher, "state", settings = """{"rounds":"4"}""",
            HostileFrame("bid", step, "contract" to names(TarockContract.entries)),
            HostileFrame("pass", step),
            HostileFrame("pass", step),
            HostileFrame("call", step, "card" to card),
            HostileFrame("half", step, "index" to { listOf(0, 1) }),
            HostileFrame("giveUp", step),
            HostileFrame("layAway", step, "cards" to { listOf("[]", """[{"suit":"HERZ","rank":1},{"suit":"HERZ","rank":2},{"suit":"PIK","rank":3}]""") }),
            HostileFrame("announce", step, "bonuses" to { listOf("[]") + TarockBonus.entries.map { "[\"$it\"]" } }, "doubles" to { listOf("[]", "[\"GAME\"]") }),
            HostileFrame("play", step, "card" to card),
            HostileFrame("play", step, "card" to card),
            HostileFrame("back"),
        )
    }

    @Test
    fun `a dropped card lies there for everybody`() {
        startMatch(humans = 4, settings = """"messyPile":true""")
        val random = Random(1)
        while (tablePhase != "PLAYING") current()?.let { assertNull(it.moveAtRandom(random)) } ?: world.pass(500)
        val player = current()!!
        assertNull(player.game("""{"t":"play","step":${player.hand.get("step")},"card":${player.hand.items("playable").first()},"dropX":0.5,"dropY":-0.25}"""))
        assertNull(current()!!.moveAtRandom(random))
        val (dropped, tapped) = state.items("table")
        assertEquals(listOf(.5, -.25), listOf("dropX", "dropY").map { dropped.get(it).doubleValue() })
        assertTrue(tapped.get("dropX").isNull && tapped.get("dropY").isNull)
    }
}
