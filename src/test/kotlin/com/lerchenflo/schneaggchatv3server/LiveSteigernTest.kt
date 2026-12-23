package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.jass.JASS_DECK
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassCall
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.jass.Rank
import com.lerchenflo.schneaggchatv3server.games.live.jass.Suit
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Steigern for three over the game socket (docs/live-jass-frames.md). The rules themselves are in SteigerRulesTest. */
class LiveSteigernTest {

    private val definition = JassLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val players = List(5) { world.player("player$it") }
    private val watcher = world.player("watcher")
    private var playing = emptyList<LivePlayer>()

    private val state: JsonNode get() = watcher.games("state").last()
    private val steigern: JsonNode get() = state.get("steigern")
    private val phase: String get() = state.text("phase")!!
    private val step: Int get() = state.get("step").intValue()
    private val matchEnd: JsonNode? get() = watcher.games("matchEnd").singleOrNull()
    private val currentSeat: Int? get() = state.get("currentSeat").takeUnless { it.isNull }?.intValue()
    private val current: LivePlayer? get() = currentSeat?.let { seat -> players.find { it.hex == state.get("seats").get(seat).text("userId") } }
    private val LivePlayer.hand: JsonNode get() = games("hand").last()
    private fun JsonNode.text(name: String): String? = get(name)?.takeUnless { it.isNull }?.stringValue()
    private fun JsonNode.ints(name: String): List<Int> = get(name).toList().map { it.intValue() }
    private fun JsonNode.allCards(): List<JsonNode> = if (isObject && has("suit") && has("rank")) listOf(this) else toList().flatMap { it.allCards() }

    private fun LivePlayer.bid(points: Int) = game("""{"t":"bid","step":$step,"points":$points}""")
    private fun LivePlayer.pass() = game("""{"t":"pass","step":$step}""")
    private fun LivePlayer.layAway(cards: List<JsonNode>) = game("""{"t":"layAway","step":$step,"cards":$cards}""")
    private fun LivePlayer.swap(wish: JsonNode, give: JsonNode) = game("""{"t":"swap","step":$step,"wish":$wish,"give":$give}""")
    private fun LivePlayer.callPartner(card: JsonNode) = game("""{"t":"callPartner","step":$step,"suit":"${card.text("suit")}","rank":"${card.text("rank")}"}""")

    /** A card somebody else holds. */
    private fun LivePlayer.foreignCard(random: Random): JsonNode =
        playing.filter { it !== this }.flatMap { it.hand.get("cards").toList() }.random(random)

    private fun LivePlayer.call(call: String) = game("""{"t":"call","step":$step,"call":"$call"}""")
    private fun LivePlayer.play(card: JsonNode) = game("""{"t":"play","step":$step,"suit":"${card.text("suit")}","rank":"${card.text("rank")}","weis":true}""")

    private fun startMatch(humans: Int, settings: String = """"target":"500","minBid":"500"""") {
        playing = players.take(humans)
        val lobbyId = world.lobby("JASS_LIVE", *playing.take(4).toTypedArray())
        assertNull(players.first().send("""{"type":"setSettings","settings":{"variant":"STEIGERN",$settings}}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        playing.drop(4).forEach { assertNull(it.send("""{"type":"joinLobby","lobbyId":"$lobbyId"}""")) }
        world.start(*playing.toTypedArray())
    }

    /** The current player does something allowed. */
    private fun moveOn(random: Random) {
        val player = current ?: return world.pass(100)
        val error = when (phase) {
            "BIDDING" -> if (random.nextInt(3) == 0) player.bid(steigern.get("nextBid").intValue()) else player.pass()
            "LAYING_AWAY" -> player.layAway(player.hand.get("cards").toList().shuffled(random).take(6))
            "SWAPPING" -> player.swap(player.foreignCard(random), player.hand.get("cards").toList().random(random))
            "CALLING_PARTNER" -> player.callPartner(player.foreignCard(random))
            "CALLING" -> player.call(state.get("possibleCalls").toList().random(random).stringValue())
            else -> player.play(player.hand.get("playable").toList().random(random))
        }
        assertNull(error, "in $phase")
    }

    @Test
    fun `a whole match - secrets stay secret, points and goals are right`() {
        for (seed in 1..8) LiveSteigernTest().playWholeMatch(Random(seed))
    }

    private fun playWholeMatch(random: Random) {
        startMatch(humans = 3)
        while (matchEnd == null) moveOn(random)

        assertTrue(watcher.games("hand").isEmpty(), "a spectator gets no hand")
        checkMiddle()
        checkRounds()
        val end = matchEnd!!
        val (totals, goals) = end.ints("totals") to end.ints("goals")
        val winner = end.get("winnerTeam").intValue()
        assertTrue(totals[winner] >= goals[winner] && totals[1 - winner] < goals[1 - winner])
        assertEquals(500, goals[1])
        val winners = end.get("seats").toList().filter { it.get("team").intValue() == winner }.map { it.text("userId") }
        assertEquals(if (winner == 0) 1 else 2, winners.size)
        assertEquals(winners.toSet(), end.get("winnerIds").toList().map { it.stringValue() }.toSet())
        assertEquals(end, watcher.lobby.get("results"))
        assertEquals(0, world.runningTimers)
    }

    /** During the bidding nobody gets a card of the hidden ones, not even in a hand frame. */
    private fun checkMiddle() {
        val open = watcher.games("state").first { it.text("phase") == "LAYING_AWAY" }
        val dealt = watcher.games("state").filter { it.text("phase") == "BIDDING" && it.get("steigern").get("middle").toList() == open.get("steigern").get("middle").toList().take(3) }
        assertEquals(6, open.get("steigern").get("middle").size())
        assertTrue(dealt.isNotEmpty())
        val hidden = open.get("steigern").get("middle").toList().drop(3)
        val steps = dealt.map { it.get("step").intValue() }
        dealt.forEach { bidding ->
            assertEquals(3, bidding.get("steigern").get("hiddenCards").intValue())
            assertTrue(bidding.allCards().none { it in hidden } && bidding.get("goals").isNull)
            assertTrue(bidding.get("seats").toList().all { it.get("team").isNull && it.get("cardCount").intValue() == 10 })
        }
        val hands = players.take(3).map { player -> player.games("hand").filter { it.get("step").intValue() in steps } }
        assertTrue(hands.flatten().flatMap { it.allCards() }.none { it in hidden })
        assertEquals(30, hands.flatMap { it.first().get("cards").toList() }.toSet().size)
    }

    private fun checkRounds() {
        val states = watcher.games("state")
        val soloSeat = states.last().get("steigern").get("highestSeat").intValue()
        val solo = players.first { it.hex == states.last().get("seats").get(soloSeat).text("userId") }
        val houseSuit = states.last().get("steigern").text("houseSuit")
        val away = solo.games("hand").map { it.get("laidAway").toList() }.first { it.isNotEmpty() }
        assertEquals(6, away.size)
        assertTrue(players.filter { it !== solo }.all { other -> other.games("hand").all { it.get("laidAway").size() == 0 } }, "only the solo player knows them")
        val firstRound = states.filter { it.get("round").intValue() == 1 && it.text("phase") in setOf("CALLING", "PLAYING", "TRICK_DONE") }
        val shown = firstRound.flatMap { state -> state.allCards() - state.get("weis").allCards().toSet() }
        assertTrue(shown.none { it in away }, "nobody sees what was laid away")
        states.filter { !it.get("call").isNull }.forEach { state ->
            assertEquals(if (state.get("round").intValue() == 1 || state.text("call") == houseSuit) 2 else 1, state.get("multiplier").intValue())
            assertEquals(0, state.get("steigern").get("middle").size())
            assertEquals(listOf(soloSeat), state.get("seats").toList().filter { it.get("team").intValue() == 0 }.map { it.get("seat").intValue() })
        }
        states.filter { it.text("phase") == "ROUND_DONE" }.forEach { done ->
            val points = done.get("roundScores").toList().filter { it.text("reason") in setOf("TRICK", "LAID_AWAY") }.sumOf { it.get("points").intValue() }
            assertEquals(157 * done.get("multiplier").intValue(), points)
        }
        states.filter { it.get("round").intValue() > 1 }.forEach { assertTrue(it.text("phase") !in setOf("BIDDING", "LAYING_AWAY", "CALLING")) }
    }

    // ── Five players ──

    private val five = """"seats":"5","target":"500","minBid":"500""""

    @Test
    fun `five players - a whole match`() {
        for (seed in 1..8) LiveSteigernTest().playWholeMatchOfFive(Random(seed))
    }

    private fun playWholeMatchOfFive(random: Random) {
        startMatch(humans = 5, settings = five)
        assertEquals(5, state.get("seats").size())
        while (matchEnd == null) moveOn(random)

        assertTrue(watcher.games("hand").isEmpty(), "a spectator gets no hand")
        val states = watcher.games("state")
        val before = states.last { it.text("phase") == "CALLING_PARTNER" }
        val after = states.first { it.text("phase") == "CALLING" }
        val bidder = after.get("starterSeat").intValue()
        assertTrue(states.filter { it.text("phase") in setOf("BIDDING", "SWAPPING", "CALLING_PARTNER") }.all { state -> state.get("seats").toList().all { it.get("team").isNull } })
        val partners = after.get("seats").toList().filter { it.get("team").intValue() == 0 }.map { it.get("seat").intValue() }
        assertTrue(bidder in partners && partners.size == 2 && (partners[1] - partners[0]) in setOf(2, 3), "$partners")
        checkSwap(before, after)
        states.filter { it.text("phase") == "ROUND_DONE" }.forEach { done ->
            assertEquals(157 * done.get("multiplier").intValue(), done.get("roundScores").toList().filter { it.text("reason") == "TRICK" }.sumOf { it.get("points").intValue() })
        }
        val end = matchEnd!!
        val winner = end.get("winnerTeam").intValue()
        assertTrue(end.ints("totals")[winner] >= end.ints("goals")[winner])
        assertEquals(if (winner == 0) 2 else 3, end.get("winnerIds").size())
    }

    /** Only the two who swapped know the card that was given back, and everybody keeps the own cards when seats change. */
    private fun checkSwap(before: JsonNode, after: JsonNode) {
        val swap = before.get("steigern")
        fun playerAt(state: JsonNode, seat: Int) = players.first { it.hex == state.get("seats").get(seat).text("userId") }
        fun LivePlayer.handAt(state: JsonNode) = games("hand").last { it.get("step") == state.get("step") }.get("cards").toList()
        val bidder = playerAt(before, swap.get("highestSeat").intValue())
        assertTrue(swap.get("wishedCard") in bidder.handAt(before))
        assertTrue(playerAt(before, swap.get("giverSeat").intValue()) !== bidder)
        val swapping = watcher.games("state").last { it.text("phase") == "SWAPPING" }
        val given = (bidder.handAt(swapping) - bidder.handAt(before).toSet()).single()
        assertTrue(given in playerAt(before, swap.get("giverSeat").intValue()).handAt(before))
        assertTrue(listOf(swapping, before, after).none { given in it.allCards() - listOf(it.get("steigern").get("calledCard")).toSet() }, "the others don't see it")
        val moved = after.get("steigern").ints("movedSeats")
        assertTrue(moved.size in setOf(0, 2))
        moved.forEach { seat -> assertEquals(playerAt(before, moved.first { it != seat }), playerAt(after, seat)) }
        assertTrue(after.get("steigern").get("wishedCard").isNull && after.get("steigern").get("giverSeat").isNull)
        assertTrue(players.all { it.handAt(before) == it.handAt(after) })
        val called = after.get("steigern").get("calledCard")
        val partner = after.get("seats").toList().first { it.get("team").intValue() == 0 && it.get("seat") != after.get("starterSeat") }
        assertTrue(called in playerAt(after, partner.get("seat").intValue()).handAt(after))
    }

    @Test
    fun `five players - refused moves and a bidder who does nothing`() {
        startMatch(humans = 5, settings = five)
        val random = Random(1)
        val bidder = current!!
        val cards = bidder.hand.get("cards").toList()
        assertEquals(7, cards.size)
        assertEquals("BAD_MOVE", bidder.swap(bidder.foreignCard(random), cards.first()), "still bidding")
        assertNull(bidder.bid(500))
        repeat(4) { assertNull(current!!.pass()) }
        assertEquals("SWAPPING", phase)
        assertEquals("NOT_YOUR_TURN", players.first { it !== bidder }.swap(cards[0], cards[1]))
        assertEquals("BAD_MOVE", bidder.swap(cards[0], cards[1]))
        assertEquals("BAD_MOVE", bidder.layAway(cards.take(6)))
        assertEquals("BAD_MOVE", bidder.callPartner(bidder.foreignCard(random)))
        assertEquals("BAD_MESSAGE", bidder.game("""{"t":"swap","step":$step,"wish":"SAU","give":{}}"""))
        world.pass(62_000)
        assertTrue(state.get("round").intValue() == 1 && phase != "SWAPPING", "the computer has swapped")
    }

    @Test
    fun `five players - one person and four computer players`() {
        startMatch(humans = 1, settings = five)
        val random = Random(2)
        var turns = 0
        while (matchEnd == null) {
            assertTrue(turns++ < 60_000, "stuck: $state")
            // Only the test knows what others hold, and not what the computer players do: it swaps and calls for the person
            if (current != null && phase !in setOf("SWAPPING", "CALLING_PARTNER")) moveOn(random) else world.pass(100)
        }
    }

    @Test
    fun `refused moves`() {
        startMatch(humans = 3, settings = """"minBid":"850"""")
        val first = current!!
        assertEquals((steigern.get("dealerSeat").intValue() + 1) % 3, currentSeat, "left of the dealer starts")
        assertEquals("NOT_YOUR_TURN", players.take(3).first { it !== first }.bid(850))
        assertEquals("NOT_PLAYER", watcher.bid(850))
        listOf(840, 855, 3010, -10).forEach { assertEquals("BAD_MOVE", first.bid(it), "$it") }
        assertEquals("BAD_MOVE", first.layAway(first.hand.get("cards").toList().take(6)))
        assertEquals("BAD_MOVE", first.call("HERZ"))
        assertEquals("BAD_MOVE", first.play(first.hand.get("cards").get(0)))
        listOf("""{"t":"bid","step":1}""", """{"t":"bid","step":1,"points":"850"}""", """{"t":"layAway","step":1,"cards":[1]}""", """{"t":"layAway","step":1,"cards":[{"suit":"HERZ"}]}""")
            .forEach { assertEquals("BAD_MESSAGE", first.game(it), it) }
        assertNull(first.bid(900))
        assertEquals(listOf(900, 910), listOf("highestBid", "nextBid").map { steigern.get(it).intValue() })
        repeat(2) { assertNull(current!!.pass()) }

        assertEquals("LAYING_AWAY", phase)
        assertEquals(first, current)
        assertEquals(listOf(900, 1000), state.ints("goals"))
        val cards = first.hand.get("cards").toList()
        assertEquals(16, cards.size)
        val foreign = players.take(3).first { it !== first }.hand.get("cards").get(0)
        assertEquals("BAD_MOVE", first.bid(910))
        assertEquals("BAD_MOVE", first.layAway(cards.take(5)))
        assertEquals("BAD_MOVE", first.layAway(cards.take(5) + listOf(cards.first())))
        assertEquals("BAD_MOVE", first.layAway(cards.take(5) + listOf(foreign)))
        assertEquals("BAD_MESSAGE", first.layAway(cards.take(7)))
        assertNull(first.layAway(cards.take(6)))
        assertEquals("CALLING", phase)
        assertEquals("BAD_MOVE", first.call("BOCK"))
        assertEquals("BAD_MOVE", first.game("""{"t":"push","step":$step}"""))
        assertNull(first.call("HERZ"))
        assertEquals("HERZ", steigern.text("houseSuit"))
        assertEquals(cards.take(6), first.hand.get("laidAway").toList())
    }

    @Test
    fun `nobody bids - new cards after a moment`() {
        startMatch(humans = 3)
        val before = steigern.get("middle").toList()
        repeat(3) { assertNull(current!!.pass()) }
        assertEquals("PASSED_OUT", phase)
        assertEquals(3, steigern.get("middle").size(), "the hidden cards stay hidden")
        assertTrue(steigern.get("nextBid").isNull && state.get("currentSeat").isNull)
        world.pass(2_100)
        assertEquals("BIDDING", phase)
        assertNotEquals(before, steigern.get("middle").toList())
        assertEquals(1, state.get("round").intValue())
        assertEquals(0, steigern.get("passedSeats").size())
    }

    @Test
    fun `one person and two computer players, also when the person does nothing`() {
        for (isPlaying in listOf(true, false)) LiveSteigernTest().playAlone(isPlaying)
    }

    private fun playAlone(isPlaying: Boolean) {
        startMatch(humans = 1)
        assertEquals(3, state.get("seats").size())
        val random = Random(5)
        var turns = 0
        while (matchEnd == null) {
            assertTrue(turns++ < 60_000, "stuck: $state")
            if (isPlaying && current != null) moveOn(random) else world.pass(100)
        }
    }

    @Test
    fun `nobody bids for a person who is away, until three deals found nobody`() {
        startMatch(humans = 3)
        var turns = 0
        while (matchEnd == null) {
            assertTrue(turns++ < 60_000, "stuck: $state")
            world.pass(100)
        }
        val passedOut = watcher.games("state").count { it.text("phase") == "PASSED_OUT" }
        assertTrue(passedOut >= 3, "only $passedOut deals without a bid")
    }

    @Test
    fun `a reconnect brings back the sixteen cards`() {
        startMatch(humans = 3)
        val solo = current!!
        solo.bid(500)
        repeat(2) { current!!.pass() }
        val hand = solo.hand
        solo.disconnect(); solo.connect()
        assertEquals(hand.get("cards"), solo.hand.get("cards"))
        assertEquals(state, solo.games("state").last())
        world.pass(100)
        assertEquals("LAYING_AWAY", phase)
    }

    @Test
    fun `no frame of a client ends the match of the others`() {
        val step: Pair<String, (JsonNode) -> List<Any?>> = "step" to { listOf(it.get("step")) }
        world.surviveHostileInput(
            "JASS_LIVE", players.take(3), watcher, "state", settings = """{"variant":"STEIGERN","minBid":"500"}""",
            HostileFrame("bid", step, "points" to { listOf(it.get("steigern").get("nextBid"), 500, 3_000) }),
            HostileFrame("pass", step),
            HostileFrame("layAway", step, "cards" to { listOf(it.get("steigern").get("middle"), "[]") }),
            HostileFrame("call", step, "call" to { JassCall.entries.map { "\"${it.name}\"" } }),
            HostileFrame("play", step, "suit" to { Suit.entries.map { "\"${it.name}\"" } }, "rank" to { Rank.entries.map { "\"${it.name}\"" } }, "weis" to { listOf(true) }),
            HostileFrame("back"),
        )
        val phases = watcher.games("state").mapNotNull { it.text("phase") }.toSet()
        assertTrue(phases.containsAll(listOf("BIDDING", "LAYING_AWAY", "CALLING", "PLAYING")), "$phases")
    }

    @Test
    fun `five players - no frame of a client ends the match of the others`() {
        val step: Pair<String, (JsonNode) -> List<Any?>> = "step" to { listOf(it.get("step")) }
        val cards = JASS_DECK.map { """{"suit":"${it.suit}","rank":"${it.rank}"}""" }
        world.surviveHostileInput(
            "JASS_LIVE", players.take(4), watcher, "state", settings = """{"variant":"STEIGERN",$five}""",
            HostileFrame("bid", step, "points" to { listOf(it.get("steigern").get("nextBid")) }),
            HostileFrame("pass", step),
            HostileFrame("swap", step, "wish" to { cards }, "give" to { cards }),
            HostileFrame("callPartner", step, "suit" to { Suit.entries.map { "\"${it.name}\"" } }, "rank" to { Rank.entries.map { "\"${it.name}\"" } }),
            HostileFrame("call", step, "call" to { JassCall.entries.map { "\"${it.name}\"" } }),
            HostileFrame("play", step, "suit" to { Suit.entries.map { "\"${it.name}\"" } }, "rank" to { Rank.entries.map { "\"${it.name}\"" } }, "weis" to { listOf(true) }),
            HostileFrame("back"),
        )
        val phases = watcher.games("state").mapNotNull { it.text("phase") }.toSet()
        assertTrue(phases.containsAll(listOf("SWAPPING", "CALLING_PARTNER", "CALLING", "PLAYING")), "$phases")
    }

    // ── Lobby ──

    @Test
    fun `five seats have their own usual goals`() {
        world.lobby("JASS_LIVE", players.first())
        val host = players.first()
        fun goals() = listOf("minBid", "target").map { host.lobby.get("settings").text(it) }
        assertNull(host.send("""{"type":"setSettings","settings":{"variant":"STEIGERN","seats":"5"}}"""))
        assertEquals(listOf("1100", "1200"), goals())
        assertEquals(5, host.lobby.get("maxPlayers").intValue())
        assertEquals(4, host.lobby.get("botCount").intValue())
        assertNull(host.send("""{"type":"setSettings","settings":{"minBid":"1500"}}"""))
        assertEquals(listOf("1500", "1200"), goals())
        assertNull(host.send("""{"type":"setSettings","settings":{"seats":"3","target":"700"}}"""))
        assertEquals(listOf("850", "700"), goals())
    }

    @Test
    fun `three seats - the fourth watches and plays again in Kreuzjass`() {
        world.lobby("JASS_LIVE", *players.take(4).toTypedArray())
        val host = players.first()
        fun roles() = host.lobby.get("members").toList().map { it.text("role") }
        assertNull(host.send("""{"type":"setTeam","team":1}"""))
        assertNull(host.send("""{"type":"setSettings","settings":{"variant":"STEIGERN"}}"""))
        assertEquals(listOf("PLAYER", "PLAYER", "PLAYER", "SPECTATOR"), roles())
        assertEquals(3, host.lobby.get("maxPlayers").intValue())
        world.pass(600)
        assertEquals(3, watcher.last("lobbies").get("items").get(0).get("maxPlayers").intValue())
        assertTrue(host.lobby.get("members").toList().all { it.get("team").isNull }, "the bidding makes the teams")
        assertEquals("NOT_ALLOWED", host.send("""{"type":"setTeam","team":1}"""))
        assertNull(host.send("""{"type":"setSettings","settings":{"variant":"KREUZJASS"}}"""))
        assertEquals(List(4) { "PLAYER" }, roles())
        assertEquals(4, host.lobby.get("maxPlayers").intValue())
    }
}
