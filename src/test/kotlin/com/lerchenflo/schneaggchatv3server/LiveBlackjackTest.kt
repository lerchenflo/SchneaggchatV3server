package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.blackjack.BlackjackLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.blackjack.BlackjackMove
import com.lerchenflo.schneaggchatv3server.games.live.blackjack.BlackjackShoe
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Blackjack over the game socket (docs/live-blackjack-frames.md). The rules themselves are in BlackjackRulesTest. */
class LiveBlackjackTest {

    private val definition = BlackjackLiveDefinition()
    private val world = LiveWorld(definition).also { world -> definition.now = { world.time } }
    private val players = List(7) { world.player("player$it") }
    private val watcher = world.player("watcher")
    private val anna = players[0]
    private val ben = players[1]
    private val random = Random(3)

    private val state: JsonNode get() = watcher.games("state").last()
    private val phase: String get() = state.text("phase")
    private val round: Int get() = state.int("round")
    private fun JsonNode.int(name: String): Int = get(name).intValue()
    private fun JsonNode.text(name: String): String = get(name).stringValue()
    private fun JsonNode.isOn(name: String): Boolean = get(name).booleanValue()
    private fun JsonNode.seatOf(player: LivePlayer): JsonNode = get("seats").toList().single { it.text("userId") == player.hex }
    private val LivePlayer.seat: JsonNode get() = state.seatOf(this)

    private fun LivePlayer.bet(amount: Int, at: Int = round) = game("""{"t":"bet","round":$at,"amount":$amount}""")
    private fun LivePlayer.insure(isWanted: Boolean) = game("""{"t":"insure","round":$round,"isWanted":$isWanted}""")
    private fun LivePlayer.move(kind: String, hand: Int = seat.int("currentHand"), number: Int = seat.get("hands").get(hand).get("cards").size()) =
        game("""{"t":"move","round":$round,"hand":$hand,"number":$number,"kind":"$kind"}""")

    private fun startMatch(people: Int, settings: String = """"rounds":"5"""") {
        val playing = players.take(people).toTypedArray()
        val lobbyId = world.lobby("BLACKJACK_LIVE", *playing)
        assertNull(anna.send("""{"type":"setSettings","settings":{$settings}}"""))
        watcher.send("""{"type":"joinLobby","lobbyId":"$lobbyId","asSpectator":true}""")
        world.start(*playing)
        assertEquals("RUNNING", watcher.phase)
        assertEquals("BETTING", phase)
    }

    /** Everybody does something that is allowed, and time goes on. */
    private fun playOn(people: List<LivePlayer>, amount: (JsonNode) -> Int = { 100 }) {
        for (player in people) {
            val seat = player.seat
            if (seat.isOn("isOut")) continue
            when (phase) {
                "BETTING" -> if (!seat.isOn("hasBet")) assertNull(player.bet(minOf(amount(seat), seat.int("chips"))))
                "INSURANCE" -> if (seat.get("insurance").isNull && seat.get("hands").size() > 0) player.insure(random.nextBoolean())
                "PLAYING" -> seat.get("currentHand").takeUnless { it.isNull }?.let { hand ->
                    val possible = seat.get("hands").get(hand.intValue())
                    val moves = BlackjackMove.entries.filter { it == BlackjackMove.STAND || possible.isOn("can" + it.name.lowercase().replaceFirstChar(Char::uppercase)) }
                    assertNull(player.move(moves.random(random).name))
                }
            }
        }
        world.pass(200)
    }

    private fun playUntil(people: List<LivePlayer>, amount: (JsonNode) -> Int = { 100 }, isDone: () -> Boolean) {
        repeat(20_000) {
            if (isDone()) return
            playOn(people, amount)
        }
        error("never happened: $state")
    }

    private fun playToTheEnd(people: List<LivePlayer>, amount: (JsonNode) -> Int = { 100 }): JsonNode {
        playUntil(people, amount) { watcher.phase == "ENDED" }
        return watcher.games("matchEnd").single()
    }

    /** What nobody may know, in everything that anybody got. */
    private fun checkSecrets(people: List<LivePlayer>) {
        for (receiver in people + watcher) {
            val turnedAt = HashMap<Int, Int>()
            val frames = receiver.received.toList()
            frames.forEachIndexed { index, frame ->
                val payload = frame.get("payload")?.takeIf { it.get("t")?.stringValue() == "state" } ?: return@forEachIndexed
                val bank = payload.get("dealer")
                val cards = bank.get("cards").toList()
                if (cards.size >= 2) {
                    val isHidden = cards[1].isNull
                    assertEquals(payload.text("phase") in setOf("INSURANCE", "PLAYING"), isHidden, "$payload")
                    if (!isHidden) turnedAt.putIfAbsent(cards[1].int("id"), index)
                    if (isHidden) {
                        val open = cards[0].text("rank")
                        assertEquals(if (open == "A") 11 else open.toIntOrNull() ?: 10, bank.int("value"))
                        assertTrue(!bank.isOn("isBlackjack"))
                    }
                }
                if (payload.text("phase") == "BETTING") for (seat in payload.get("seats")) {
                    if (seat.text("userId") == receiver.hex) continue
                    assertTrue(seat.get("bet").isNull && !seat.isOn("isSittingOut"), "a bet of somebody else: $seat")
                }
            }
            val texts = frames.map { it.toString() }
            for ((card, turned) in turnedAt) assertTrue(texts.take(turned).none { "\"id\":$card," in it }, "card $card was seen before it was turned")
        }
    }

    @Test
    fun `whole matches with 1, 2 and 7 people - chips add up, places are right, nothing secret goes out`() {
        for (count in listOf(1, 2, 7)) {
            val people = players.take(count)
            (people + watcher).forEach { it.received.removeAll(it.all("game")) }
            startMatch(count)
            val end = playToTheEnd(people, amount = { listOf(10, 50, 200, 1_000).random(random) })
            for (done in watcher.games("state").filter { it.text("phase") == "ROUND_DONE" }.distinctBy { it.int("round") }) {
                val before = watcher.games("state").first { it.int("round") == done.int("round") }
                for (player in people) {
                    val gained = done.seatOf(player).get("gained").takeUnless { it.isNull }?.intValue() ?: 0
                    assertEquals(before.seatOf(player).int("chips") + gained, done.seatOf(player).int("chips"))
                }
            }
            val places = end.get("places").toList()
            assertEquals(count, places.size)
            assertEquals(places.sortedByDescending { it.int("chips") }, places)
            assertEquals(places.filter { it.int("place") == 1 }.map { it.text("userId") }, end.get("winnerIds").toList().map { it.stringValue() })
            assertTrue(places.all { it.int("best") >= 1_000 && it.int("best") >= it.int("chips") })
            checkSecrets(people)
            (people + watcher).forEach { it.send("""{"type":"leaveLobby"}""") }
        }
    }

    @Test
    fun `one person and six computer players`() {
        startMatch(1, """"rounds":"10","botCount":"6"""")
        val end = playToTheEnd(listOf(anna), amount = { 10 })
        assertEquals(7, end.get("places").size())
        val bets = watcher.games("state").filter { it.text("phase") == "ROUND_DONE" }.distinctBy { it.int("round") }
            .flatMap { it.get("seats").toList() }.filter { it.text("userId") != anna.hex && !it.get("bet").isNull }.map { it.int("bet") }
        println("BLACKJACK bets of the computer: ${bets.groupingBy { it }.eachCount().toSortedMap()}, chips ${end.get("places").toList().map { it.int("chips") }}")
        assertTrue(bets.all { it in 10..400 } && bets.toSet().size > 3)
        checkSecrets(listOf(anna))
    }

    /** The same cards and moves as in scripts/docker-test/stacked-cards/README.md. */
    @Test
    fun `four hands from splits, insurance with and without a blackjack of the bank, own blackjack and a double`() {
        definition.newShoe = { BlackjackShoe(it, stacked = "8 6 8 10 8 3 8 10 2 9 10 9 7 10 A 9 8 10 A 10 K A 5 K 10 6 5 5 10 10 10".split(' ')) }
        startMatch(1)
        fun result(moves: List<String>, insures: Boolean = false): Int {
            anna.bet(100)
            world.pass(100)
            if (insures) assertNull(anna.insure(true))
            world.pass(100)
            moves.forEach { assertNull(anna.move(it), it) }
            repeat(100) { if (state.text("phase") != "ROUND_DONE") world.pass(100) }
            return state.seatOf(anna).int("gained").also { world.pass(8_100) }
        }
        assertEquals(400, result(listOf("SPLIT", "SPLIT", "SPLIT", "HIT", "STAND", "STAND", "STAND", "HIT", "STAND")))
        assertEquals(-50, result(listOf("STAND"), insures = true))
        assertEquals(0, result(emptyList(), insures = true))
        assertEquals(150, result(emptyList()))
        assertEquals(200, result(listOf("DOUBLE")))
    }

    @Test
    fun `a bet can change until everybody has bet, and is hidden until then`() {
        startMatch(2)
        assertEquals("BAD_BET", anna.bet(15))
        assertEquals("BAD_BET", anna.bet(-10))
        assertEquals("BAD_BET", anna.bet(1_010))
        assertEquals("TOO_LATE", anna.bet(100, at = 2))
        assertNull(anna.bet(100))
        val toldBen = ben.games("state").size
        assertNull(anna.bet(0))
        assertEquals(0, anna.games("state").last().seatOf(anna).int("bet"))
        assertNull(anna.bet(300))
        assertEquals(300, anna.games("state").last().seatOf(anna).int("bet"))
        assertEquals(toldBen, ben.games("state").size)
        val seen = ben.games("state").last().seatOf(anna)
        assertTrue(seen.get("bet").isNull && seen.isOn("hasBet") && seen.int("chips") == 1_000)
        assertNull(ben.bet(50))
        world.pass(100)
        assertEquals(300, ben.games("state").last().seatOf(anna).int("bet"))
        assertEquals("TOO_LATE", anna.bet(10))
        assertEquals("NOT_PLAYER", watcher.bet(10))
    }

    @Test
    fun `whoever says nothing bets as before, and after two times the computer plays the smallest bet`() {
        startMatch(2, """"rounds":"10"""")
        assertNull(ben.bet(50))
        world.pass(31_100)
        assertEquals(50, anna.seat.int("bet"), "the first bet")
        playUntil(listOf(ben)) { anna.seat.isOn("isAway") }
        val from = round
        playUntil(listOf(ben)) { round == from + 1 && phase != "BETTING" }
        assertEquals(minOf(10, anna.seat.int("chips") + 10), anna.seat.int("bet"))
        assertNull(anna.game("""{"t":"back"}"""))
        assertTrue(!anna.seat.isOn("isAway"))
    }

    @Test
    fun `bets go in steps of a hundredth of the start chips`() {
        for ((chips, step) in listOf(100 to 1, 1_000 to 10, 10_000 to 100)) {
            startMatch(2, """"startChips":"$chips","moveSeconds":"15"""")
            assertEquals(listOf(chips, step), listOf(state.int("startChips"), state.int("betStep")))
            assertEquals(15_000, state.int("phaseMillis"))
            assertEquals(chips, anna.seat.int("chips"))
            if (step > 1) assertEquals("BAD_BET", anna.bet(step / 2))
            assertNull(anna.bet(step))
            world.pass(16_100)
            assertEquals(listOf(step, 5 * step), listOf(anna, ben).map { state.seatOf(it).int("bet") }, "ben said nothing")
            (players.take(2) + watcher).forEach { it.send("""{"type":"leaveLobby"}""") }
        }
    }

    @Test
    fun `the next round begins as soon as everybody who is there wants it`() {
        fun LivePlayer.next(at: Int = round) = game("""{"t":"next","round":$at}""")
        startMatch(3, """"rounds":"20","botCount":"2"""")
        val people = players.take(3)
        fun toResult() = playUntil(people, amount = { 10 }) { phase == "ROUND_DONE" }
        assertNull(anna.next(), "too early is no mistake")
        toResult()
        assertEquals(8_000, state.int("phaseMillis"))
        assertNull(anna.next(at = 7))
        assertTrue(state.get("seats").none { it.isOn("isReady") })
        assertNull(anna.next())
        val step = state.int("step")
        assertNull(anna.next())
        assertEquals(step, state.int("step"), "twice changes nothing")
        assertTrue(anna.seat.isOn("isReady") && !ben.seat.isOn("isReady"))
        assertEquals("NOT_PLAYER", watcher.next())
        ben.next()
        world.pass(500)
        assertEquals("ROUND_DONE", phase, "one is missing")
        players[2].disconnect()
        world.pass(200)
        assertEquals(listOf("BETTING", "2"), listOf(phase, round.toString()), "nobody waits for who is gone")
        assertTrue(state.get("seats").none { it.isOn("isReady") })
        assertNull(anna.next(at = 1), "too late is no mistake")

        players[2].connect()
        toResult()
        listOf(anna, ben).forEach { it.next() }
        world.pass(7_500)
        assertEquals("ROUND_DONE", phase)
        world.pass(600)
        assertEquals("BETTING", phase, "after its time by itself")
    }

    @Test
    fun `an option from an older app doesn't take the others with it`() {
        startMatch(1, """"rounds":"5","moveSeconds":"10","startChips":"500"""")
        assertEquals(listOf(500, 30_000), listOf(state.int("startChips"), state.int("phaseMillis")))
    }

    @Test
    fun `sitting out works once in a row`() {
        startMatch(2)
        assertNull(anna.bet(0))
        assertNull(ben.bet(10))
        world.pass(100)
        assertTrue(anna.seat.isOn("isSittingOut") && anna.seat.get("hands").size() == 0)
        playUntil(listOf(ben)) { round == 2 }
        assertEquals("BAD_BET", anna.bet(0))
        assertNull(anna.bet(10))
    }

    @Test
    fun `everybody out ends the match, whoever lasted longest wins`() {
        startMatch(2, """"rounds":"20"""")
        var annaStays = true
        playUntil(players.take(2), amount = { seat ->
            if (seat.text("userId") == anna.hex && annaStays) 10 else seat.int("chips")
        }) {
            if (ben.seat.isOn("isOut")) annaStays = false
            watcher.phase == "ENDED"
        }
        val end = watcher.games("matchEnd").single()
        println("BLACKJACK all in: $end after round $round")
        val places = end.get("places").toList()
        if (places.all { it.int("chips") == 0 }) {
            val out = players.take(2).associateWith { player -> watcher.games("state").first { it.seatOf(player).isOn("isOut") }.int("round") }
            val longest = out.filterValues { it == out.values.max() }.keys.map { it.hex }.toSet()
            assertEquals(longest, end.get("winnerIds").toList().map { it.stringValue() }.toSet())
        }
        assertTrue(places.sumOf { it.int("chips") } == 0 || round == 20)
    }

    @Test
    fun `coming back again and again gives no new time for a move`() {
        definition.newShoe = { BlackjackShoe(it, stacked = "5 9 6 8".split(' ')) }
        startMatch(1, """"rounds":"5","moveSeconds":"15"""")
        anna.bet(100)
        world.pass(200)
        assertEquals("PLAYING", phase)
        repeat(17) {
            anna.disconnect()
            world.pass(500)
            anna.connect()
            world.pass(500)
        }
        assertTrue(phase != "PLAYING", "the time for the hand is over")
    }

    @Test
    fun `somebody comes back in every phase and sees the table`() {
        startMatch(2, """"rounds":"20"""")
        val seen = HashSet<String>()
        playUntil(players.take(2), amount = { 10 }) {
            if (seen.add(phase)) {
                anna.disconnect()
                world.pass(300)
                assertTrue(!anna.seat.get("goneSince").isNull)
                anna.received.clear()
                anna.connect()
                val back = anna.games("state").last()
                assertEquals(state.get("dealer"), back.get("dealer"))
                assertTrue(back.seatOf(anna).get("goneSince").isNull)
            }
            seen.size == 5 || watcher.phase == "ENDED"
        }
        println("BLACKJACK came back in $seen")
        assertTrue(seen.containsAll(setOf("BETTING", "PLAYING", "DEALER", "ROUND_DONE")))
        checkSecrets(listOf(ben))
    }

    @Test
    fun `a double tap is no second move, and nobody plays for somebody else`() {
        startMatch(2)
        playUntil(players.take(2), amount = { 10 }) { phase == "PLAYING" && players.take(2).all { !it.seat.get("currentHand").isNull && it.seat.get("hands").get(0).int("value") <= 11 } || phase == "ROUND_DONE" && round == 5 }
        if (phase != "PLAYING") return
        val before = ben.seat
        assertNull(anna.move("HIT", hand = 0, number = 2))
        assertEquals("TOO_LATE", anna.move("HIT", hand = 0, number = 2))
        assertEquals("TOO_LATE", anna.move("STAND", hand = 3, number = 2))
        assertEquals("TOO_LATE", anna.move("STAND", hand = -1, number = 2))
        assertEquals("NOT_PLAYER", watcher.game("""{"t":"move","round":$round,"hand":0,"number":2,"kind":"HIT"}"""))
        assertEquals(before, ben.seat)
        assertEquals("TOO_LATE", anna.insure(true))
    }

    @Test
    fun `no frame of a client ends the match of the others`() {
        val rounds: Pair<String, (JsonNode) -> List<Any?>> = "round" to { listOf(it.get("round")) }
        world.surviveHostileInput(
            "BLACKJACK_LIVE", players.take(4), watcher, "state", settings = """{"rounds":"20"}""",
            HostileFrame("bet", rounds, "amount" to { listOf(0, 10, 500) }),
            HostileFrame("insure", rounds, "isWanted" to { listOf(true, false) }),
            HostileFrame("move", rounds, "hand" to { listOf(0, 1, 2) }, "number" to { listOf(2, 3, 4) }, "kind" to { BlackjackMove.entries.map { "\"${it.name}\"" } }),
            HostileFrame("next", rounds),
            HostileFrame("back"),
        )
    }
}
