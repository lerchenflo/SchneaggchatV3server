package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.jass.AnnouncedWeis
import com.lerchenflo.schneaggchatv3server.games.live.jass.JASS_DECK
import com.lerchenflo.schneaggchatv3server.games.live.jass.JASS_SEATS
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassBot
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassBotLevel
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassBrain
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassCall
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassCard
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassCustom
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassHabit
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassRound
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassRules
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassScore
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassSeatView
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassTactics
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassTrick
import com.lerchenflo.schneaggchatv3server.games.live.jass.Rank
import com.lerchenflo.schneaggchatv3server.games.live.jass.ScoreReason
import com.lerchenflo.schneaggchatv3server.games.live.jass.Suit
import com.lerchenflo.schneaggchatv3server.games.live.jass.WELI
import com.lerchenflo.schneaggchatv3server.games.live.jass.bestWeisSeat
import com.lerchenflo.schneaggchatv3server.games.live.jass.findWeis
import com.lerchenflo.schneaggchatv3server.games.live.jass.playableCards
import com.lerchenflo.schneaggchatv3server.games.live.jass.teamOf
import com.lerchenflo.schneaggchatv3server.games.live.jass.winningIndex
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rules of Kreuzjass, card by card. Cards are written like "H-U": suit E L H S, rank 6 7 8 9 10 U O K A (= Sau). */
class JassRulesTest {

    private val ranks = listOf("6", "7", "8", "9", "10", "U", "O", "K", "A")

    private fun card(text: String): JassCard {
        val (suit, rank) = text.split("-")
        return JassCard(Suit.entries.first { it.name.startsWith(suit) }, Rank.entries[ranks.indexOf(rank)])
    }

    private fun cards(text: String): List<JassCard> = if (text.isBlank()) emptyList() else text.split(" ").map(::card)

    private fun playable(call: JassCall, hand: String, table: String) = call.playableCards(cards(hand), cards(table)).toSet()

    private fun winner(call: JassCall, table: String, trickIndex: Int = 0) = cards(table)[call.winningIndex(cards(table), trickIndex)]

    // ── Points and order ──

    @Test
    fun `every call has 152 card points`() {
        JassCall.entries.forEach { call -> assertEquals(152, JASS_DECK.sumOf { call.pointsOf(it) }, call.name) }
    }

    @Test
    fun `Buur beats Nell beats Sau of trump, any trump beats the led suit`() {
        assertEquals(card("H-U"), winner(JassCall.HERZ, "H-A H-9 H-U H-K"))
        assertEquals(card("H-9"), winner(JassCall.HERZ, "H-A H-9 H-10 H-K"))
        assertEquals(card("H-6"), winner(JassCall.HERZ, "E-A H-6 E-K E-10"))
        assertEquals(card("E-7"), winner(JassCall.HERZ, "E-7 L-A S-A E-6"))
    }

    @Test
    fun `Bock high wins, Geiss low wins, Slalom changes every trick`() {
        assertEquals(card("E-A"), winner(JassCall.BOCK, "E-10 E-A L-A E-6"))
        assertEquals(card("E-6"), winner(JassCall.GEISS, "E-10 E-A L-6 E-6"))
        assertEquals(card("E-A"), winner(JassCall.SLALOM_BOCK, "E-10 E-A E-6", trickIndex = 0))
        assertEquals(card("E-6"), winner(JassCall.SLALOM_BOCK, "E-10 E-A E-6", trickIndex = 1))
        assertEquals(card("E-6"), winner(JassCall.SLALOM_GEISS, "E-10 E-A E-6", trickIndex = 0))
    }

    // ── What may be played ──

    @Test
    fun `follow suit or trump, other suits only without the led one`() {
        assertEquals(cards("E-6 E-K H-7").toSet(), playable(JassCall.HERZ, "E-6 E-K H-7 L-A", "E-10"))
        assertEquals(cards("H-7 L-A S-6").toSet(), playable(JassCall.HERZ, "H-7 L-A S-6", "E-10"))
        assertEquals(cards("E-6 E-K").toSet(), playable(JassCall.BOCK, "E-6 E-K H-7 L-A", "E-10"))
    }

    @Test
    fun `no lower trump on a trump, unless there are only trumps in the hand`() {
        assertEquals(cards("E-6 H-A").toSet(), playable(JassCall.HERZ, "E-6 H-7 H-A L-A", "E-10 H-K"))
        assertEquals(cards("L-A").toSet(), playable(JassCall.HERZ, "H-7 L-A", "E-10 H-K"))
        assertEquals(cards("H-7 H-8").toSet(), playable(JassCall.HERZ, "H-7 H-8", "E-10 H-K"))
        // Nell and Buur are higher than the Sau
        assertEquals(cards("L-6 H-9 H-U").toSet(), playable(JassCall.HERZ, "L-6 H-9 H-U H-10", "E-10 H-A"))
    }

    @Test
    fun `trump led has to be followed with any trump, but the Buur never has to be played`() {
        assertEquals(cards("H-6 H-U").toSet(), playable(JassCall.HERZ, "H-6 H-U E-A", "H-A"))
        assertEquals(cards("H-U E-A L-7").toSet(), playable(JassCall.HERZ, "H-U E-A L-7", "H-A"))
        // In Bock there is no Buur
        assertEquals(cards("H-U").toSet(), playable(JassCall.BOCK, "H-U E-A L-7", "H-A"))
    }

    // ── Weis ──

    private fun weisPoints(hand: String) = findWeis(cards(hand)).map { it.points }.sorted()

    @Test
    fun `runs and four of a kind`() {
        assertEquals(listOf(20), weisPoints("E-6 E-7 E-8 L-10 L-O H-6 H-9 S-7 S-A"))
        assertEquals(listOf(20, 50), weisPoints("E-6 E-7 E-8 L-9 L-10 L-U L-O S-7 S-A"))
        assertEquals(listOf(100), weisPoints("E-6 E-7 E-8 E-9 E-10 L-O H-6 S-7 S-A"))
        assertEquals(listOf(180), weisPoints("E-6 E-7 E-8 E-9 E-10 E-U E-O E-K E-A"))
        assertEquals(listOf(150), weisPoints("E-9 L-9 H-9 S-9 E-6 L-7 H-U S-K S-A"))
        assertEquals(listOf(200), weisPoints("E-U L-U H-U S-U E-6 L-7 H-9 S-K S-A"))
        assertEquals(emptyList(), weisPoints("E-8 L-8 H-8 S-8 E-6 L-10 H-U S-K S-A"))
    }

    @Test
    fun `a card counts in one Weis only`() {
        // Four Könige and Unter Ober König: the König is taken, two cards are no run
        assertEquals(listOf(100), weisPoints("E-K L-K H-K S-K E-U E-O L-6 H-8 S-10"))
        // Four Zehner take the lowest card of the run of five, four cards are left
        assertEquals(listOf(50, 100), weisPoints("E-10 L-10 H-10 S-10 E-U E-O E-K E-A E-6"))
    }

    private fun best(call: JassCall, vararg hands: Pair<Int, String>) = bestWeisSeat(hands.map { (seat, hand) -> AnnouncedWeis(seat, findWeis(cards(hand))) }, call)

    @Test
    fun `best Weis - points, length, height, trump, first`() {
        assertEquals(1, best(JassCall.HERZ, 0 to "E-6 E-7 E-8", 1 to "L-6 L-7 L-8 L-9"))
        assertEquals(1, best(JassCall.HERZ, 0 to "E-K L-K H-K S-K", 1 to "L-6 L-7 L-8 L-9 L-10"))
        assertEquals(1, best(JassCall.HERZ, 0 to "E-6 E-7 E-8", 1 to "L-7 L-8 L-9"))
        assertEquals(0, best(JassCall.GEISS, 0 to "E-6 E-7 E-8", 1 to "L-7 L-8 L-9"))
        assertEquals(1, best(JassCall.HERZ, 0 to "E-6 E-7 E-8", 1 to "H-6 H-7 H-8"))
        assertEquals(3, best(JassCall.HERZ, 3 to "E-6 E-7 E-8", 0 to "L-6 L-7 L-8"))
        assertNull(best(JassCall.HERZ, 0 to "E-6 E-7"))
    }

    // ── A round ──

    /** Every seat holds one suit, Schellen (with the Weli) sits on seat 0. */
    private fun suitHands() = listOf(Suit.SCHELLEN, Suit.EICHEL, Suit.LAUB, Suit.HERZ).map { suit -> JASS_DECK.filter { it.suit == suit } }

    private fun JassRound.scoresToTheEnd(announcesWeis: Boolean = true): List<JassScore> {
        var round = this
        val scores = mutableListOf<JassScore>()
        while (!round.isOver) {
            round = checkNotNull(round.play(round.playableCards.last(), announcesWeis))
            scores += round.scores
        }
        return scores
    }

    @Test
    fun `Matsch - 257, own Weis and Stöck, the others lose their Weis`() {
        val round = checkNotNull(JassRound(suitHands(), starter = 0).name(JassCall.SCHELLEN))
        val scores = round.scoresToTheEnd()
        assertEquals(257, scores.filter { it.reason == ScoreReason.TRICK || it.reason == ScoreReason.MATSCH }.sumOf { it.points })
        assertEquals(listOf(JassScore(0, 20, ScoreReason.STOECK)), scores.filter { it.reason == ScoreReason.STOECK })
        // Nine cards of trump and nine of Laub
        assertEquals(360, scores.single { it.reason == ScoreReason.WEIS }.points)
        assertEquals(0, scores.filter { it.team == 1 }.sumOf { it.points })
    }

    @Test
    fun `a team without a trick loses the Weis it had written`() {
        // Team 1 has the better Weis, team 0 takes every trick
        val hands = listOf(
            "S-6 S-7 S-9 S-10 S-U S-K S-A E-A L-A", "E-6 E-7 E-8 E-9 E-10 E-U L-6 L-7 H-6",
            "S-8 S-O H-A H-K H-O H-10 H-8 E-K E-O", "L-8 L-9 L-10 L-U L-O L-K H-7 H-9 H-U",
        ).map(::cards)
        val round = checkNotNull(JassRound(hands, starter = 0).name(JassCall.SCHELLEN))
        var current = round
        val scores = mutableListOf<JassScore>()
        val leads = ArrayDeque(cards("S-U S-9 S-A S-K S-10 S-7 S-6 E-A L-A"))
        while (!current.isOver) {
            val card = if (current.currentSeat == 0) leads.removeFirst() else current.playableCards.first()
            current = checkNotNull(current.play(card))
            scores += current.scores
        }
        assertEquals(240, scores.single { it.reason == ScoreReason.WEIS }.points)
        assertEquals(JassScore(1, -240, ScoreReason.WEIS_LOST), scores.last())
        assertEquals(257, scores.filter { it.team == 0 }.sumOf { it.points })
    }

    @Test
    fun `Stöck count when the second card is played`() {
        val round = checkNotNull(JassRound(suitHands(), starter = 0).name(JassCall.SCHELLEN))
        val afterKoenig = checkNotNull(round.play(card("S-K")))
        assertTrue(afterKoenig.scores.isEmpty())
        var current = afterKoenig
        repeat(3) { current = checkNotNull(current.play(current.playableCards.first())) }
        assertEquals(listOf(JassScore(0, 20, ScoreReason.STOECK)), checkNotNull(current.play(card("S-O"))).scores)
    }

    @Test
    fun `the first round only allows a suit, unless the lobby wants it otherwise`() {
        fun rules(noTrump: Boolean, firstRoundTrumpOnly: Boolean) =
            JassRules(target = 1000, noTrump, moveMillis = 30_000, minBid = null, isFirstRoundTrumpOnly = firstRoundTrumpOnly)
        assertEquals(listOf(false, true), listOf(1, 2).map(rules(noTrump = true, firstRoundTrumpOnly = true)::isNoTrumpAllowedIn))
        assertEquals(listOf(true, true), listOf(1, 2).map(rules(noTrump = true, firstRoundTrumpOnly = false)::isNoTrumpAllowedIn))
        assertEquals(listOf(false, false), listOf(1, 2).map(rules(noTrump = false, firstRoundTrumpOnly = false)::isNoTrumpAllowedIn))
    }

    @Test
    fun `first round - the Weli names a suit, no pushing, no Bock`() {
        val round = JassRound.deal(Random(1), previousStarter = null, isNoTrumpAllowed = false)
        assertTrue(WELI in round.hands[round.starter])
        assertNull(round.push())
        assertNull(round.name(JassCall.BOCK))
        assertNotNull(round.name(JassCall.LAUB))
    }

    @Test
    fun `later rounds - push once, the partner names, the starter leads`() {
        val round = JassRound.deal(Random(1), previousStarter = 3, isNoTrumpAllowed = true)
        assertEquals(0, round.starter)
        val pushed = checkNotNull(round.push())
        assertEquals(2, pushed.currentSeat)
        assertNull(pushed.push())
        assertEquals(0, checkNotNull(pushed.name(JassCall.GEISS)).currentSeat)
        assertNull(JassRound.deal(Random(1), previousStarter = 3, isNoTrumpAllowed = false).name(JassCall.GEISS))
    }

    @Test
    fun `nothing against the rules`() {
        val round = JassRound(suitHands(), starter = 0)
        assertNull(round.play(card("S-6")))
        val named = checkNotNull(round.name(JassCall.SCHELLEN))
        assertNull(named.name(JassCall.HERZ))
        assertNull(named.play(card("E-6")))
    }

    /** Random hands and calls: 157 points in every round, 257 with a Matsch, and never more than one Weis entry. */
    @Test
    fun `thousands of random rounds add up`() {
        val random = Random(42)
        repeat(4000) { number ->
            var round = JassRound.deal(random, previousStarter = if (number % 3 == 0) null else random.nextInt(4), isNoTrumpAllowed = true)
            if (round.canPush && random.nextBoolean()) round = checkNotNull(round.push())
            round = checkNotNull(round.name(round.possibleCalls.random(random)))
            val scores = mutableListOf<JassScore>()
            while (!round.isOver) {
                assertTrue(round.playableCards.isNotEmpty())
                round = checkNotNull(round.play(round.playableCards.random(random), announcesWeis = random.nextInt(4) != 0))
                scores += round.scores
            }
            val isMatsch = scores.any { it.reason == ScoreReason.MATSCH }
            assertEquals(157, scores.filter { it.reason == ScoreReason.TRICK }.sumOf { it.points })
            assertEquals(isMatsch, round.tricks.map { teamOf(it.winner) }.distinct().size == 1)
            assertTrue(scores.count { it.reason == ScoreReason.WEIS } <= 1 && scores.count { it.reason == ScoreReason.STOECK } <= 1)
            assertTrue(scores.groupBy { it.team }.values.all { team -> team.sumOf { it.points } >= 0 })
        }
    }

    @Test
    fun `the bot plays by the rules and better than chance`() {
        val random = Random(7)
        val points = IntArray(2)
        repeat(2000) {
            var round = JassRound.deal(random, previousStarter = random.nextInt(4), isNoTrumpAllowed = false)
            while (!round.isOver) {
                val isBot = teamOf(round.currentSeat) == 0
                round = checkNotNull(
                    when {
                        round.call == null -> if (isBot) JassBot.chooseCall(round)?.let(round::name) ?: round.push() else round.name(round.possibleCalls.random(random))
                        else -> round.play(if (isBot) JassBot.chooseCard(round) else round.playableCards.random(random))
                    },
                )
                round.scores.forEach { points[it.team] += it.points }
            }
        }
        println("Bot against chance: ${points[0]} to ${points[1]}")
        assertTrue(points[0] > points[1] * 1.3, "bot ${points[0]}, chance ${points[1]}")
    }

    /** Average points per round of the team that [first] plays for, and of the other one. */
    private fun duel(first: JassBotLevel, second: JassBotLevel, rounds: Int): List<Int> {
        val points = (1..rounds).toList().parallelStream().map { seed ->
            val random = Random(seed)
            val brains = listOf(first, second).map { JassBrain(it, random) }
            var round = JassRound.deal(random, previousStarter = seed % 4, isNoTrumpAllowed = true)
            val scores = IntArray(2)
            while (!round.isOver) {
                val brain = brains[teamOf(round.currentSeat)]
                round = checkNotNull(if (round.call == null) brain.chooseCall(round)?.let(round::name) ?: round.push() else round.play(brain.chooseCard(round)))
                round.scores.forEach { scores[it.team] += it.points }
            }
            scores.toList()
        }.toList()
        return (0..1).map { team -> points.sumOf { it[team] } / rounds }
    }

    @Test
    fun `every level plays better than the one below`() {
        val medium = duel(JassBotLevel.MEDIUM, JassBotLevel.EASY, rounds = 1_000)
        val hard = duel(JassBotLevel.HARD, JassBotLevel.MEDIUM, rounds = 150)
        println("jass bots: medium against easy $medium, hard against medium $hard")
        assertTrue(medium[0] > medium[1] * 1.15, "medium against easy $medium")
        assertTrue(hard[0] > hard[1] * 1.1, "hard against medium $hard")
    }

    /** Seat 0 with [hand] is next, its partner is seat 2. Without a [table] it leads, else the others hold what is left. */
    private fun choice(call: JassCall, hand: String, tricks: List<JassTrick> = emptyList(), table: String = "", without: JassHabit? = null): JassCard =
        JassTactics(JassHabit.entries.toSet() - setOfNotNull(without)).chooseCard(moment(call, hand, tricks, table))

    /** The card when the trained player likes [favorite] best, by [points]. */
    private fun custom(favorite: String, points: Float, hand: String, tricks: List<JassTrick> = emptyList(), table: String = "", call: JassCall = JassCall.HERZ): JassCard {
        val round = moment(call, hand, tricks, table)
        val cards = round.playableCards
        assertTrue(card(favorite) in cards, "$favorite may be played")
        return JassCustom.choose(round, cards, FloatArray(cards.size) { if (cards[it] == card(favorite)) points else 0f })
    }

    private fun moment(call: JassCall, hand: String, tricks: List<JassTrick>, table: String): JassRound {
        val own = cards(hand)
        val onTable = cards(table)
        val rest = JASS_DECK - own.toSet() - onTable.toSet() - tricks.flatMap { it.cards }.toSet()
        val leader = (JASS_SEATS - onTable.size) % JASS_SEATS
        var next = 0
        val hands = List(JASS_SEATS) { seat ->
            if (seat == 0) own else (own.size - if (seat >= leader && onTable.isNotEmpty()) 1 else 0).let { size -> rest.subList(next, next + size).also { next += size } }
        }
        assertEquals(rest.size, next, "every card is somewhere")
        return JassRound(hands, starter = 0, call = call, leader = leader, table = onTable, tricks = tricks)
    }

    @Test
    fun `the Sau is never wasted, whatever the trained player thinks`() {
        assertEquals(card("E-7"), custom("E-A", 50f, "E-A E-7 L-7 L-8 S-7 S-8 S-9 L-9 L-U", table = "E-8 E-9 H-6"), "the opponents trumped, the trick is lost")
        val nextHasNone = listOf(JassTrick(leader = 0, cards("E-6 L-6 E-7 E-9"), winner = 3))
        assertEquals(card("E-8"), custom("E-A", 50f, "E-A E-8 L-7 L-8 L-9 S-7 S-8 S-9", nextHasNone, table = "E-U"), "the one after it trumps")
    }

    @Test
    fun `a trick the partner has for sure gets the 10, no Sau and no trump`() {
        val partnerWins = "L-7 L-A L-8"
        assertEquals(card("E-10"), custom("H-7", 50f, "H-7 E-10 E-K S-A S-7 S-8 S-9 E-6 E-7", table = partnerWins))
        assertEquals(card("E-10"), custom("S-A", 50f, "H-7 E-10 E-K S-A S-7 S-8 S-9 E-6 E-7", table = partnerWins), "Schmürba")
        assertEquals(card("E-K"), custom("E-K", 50f, "H-7 E-10 E-K S-A S-7 S-8 S-9 E-6 E-7", table = partnerWins), "only when it costs next to nothing")
        assertEquals(card("E-10"), custom("E-K", 2f, "H-7 E-10 E-K S-A S-7 S-8 S-9 E-6 E-7", table = partnerWins))
    }

    @Test
    fun `the last one brings the Sau home, but a 10 that wins goes first`() {
        assertEquals(card("E-A"), custom("E-K", 2f, "E-A E-K E-6 L-7 L-8 S-7 S-8 S-9 L-9", table = "E-8 E-7 E-U"))
        assertEquals(card("E-10"), custom("E-A", 2f, "E-A E-10 E-6 L-7 L-8 S-7 S-8 S-U L-U", table = "E-8 E-7 E-9"))
        assertEquals(card("E-A"), custom("E-6", 2f, "E-A E-10 E-6 L-7 L-8 S-7 S-8 S-U L-U", table = "E-8 E-7 E-O"), "the 10 is not enough")
    }

    @Test
    fun `the Buur stays in the hand while another trump is enough`() {
        assertEquals(card("H-9"), custom("H-U", 50f, "H-U H-9 H-7 E-7 E-8 E-9 L-7 L-8 S-7", table = "H-K E-6"), "the Nell has to be played when a trump is led, the Buur never")
        assertEquals(card("H-9"), custom("H-U", 50f, "H-U H-9 H-7 E-A E-8 E-9 L-7 L-8 S-7"), "also when leading")
        assertEquals(card("H-A"), custom("H-U", 50f, "H-U H-A E-7 E-8 E-9 L-7 L-8 S-7 S-8", table = "H-6 H-10 H-K"), "nobody plays after it")
        assertEquals(card("H-7"), custom("H-U", 7f, "H-U H-7 E-7 E-8 E-9 L-7 L-8 S-7 S-8", table = "H-A H-6"), "the partner is winning")
        assertEquals(card("H-U"), custom("H-U", 7f, "H-U H-7 E-7 E-8 E-9 L-7 L-8 S-7 S-8", table = "E-6 H-6 H-A"), "only the Buur wins")
    }

    @Test
    fun `no trump on the partner's Sau, unless there is nothing else`() {
        assertTrue(custom("H-U", 50f, "L-O H-9 H-U H-A S-7 S-8 S-9 E-7 E-8", table = "L-A L-10").let { it.suit == Suit.LAUB }, "the partner's Sau wins")
        assertTrue(custom("H-7", 50f, "H-7 E-7 E-8 E-9 E-U S-7 S-8 S-9 S-U", table = "L-A L-10").suit != Suit.HERZ)
        assertEquals(Suit.HERZ, custom("H-7", 50f, "H-7 H-8 H-10", tricksWithoutTrumps(), table = "L-A L-10").suit, "only trumps left")
    }

    /** Six tricks of the other suits. */
    private fun tricksWithoutTrumps() = cards("E-6 E-7 E-8 E-9 E-10 E-U E-O E-K E-A S-6 S-7 S-8 S-9 S-10 S-U S-O S-K S-A L-6 L-7 L-8 L-9 L-U L-O").chunked(4).map { JassTrick(leader = 0, it, winner = 2) }

    @Test
    fun `in Slalom the Sau is not wasted, the middle goes first`() {
        assertEquals(card("E-9"), custom("E-A", 9f, "E-A E-9 L-7 L-8 L-9 S-7 S-8 S-9 H-9", table = "E-6", call = JassCall.SLALOM_GEISS), "the 6 wins, the Sau would be gone")
        assertTrue(custom("S-A", 7f, "S-A L-7 L-8 L-9 L-U H-7 H-8 H-9 S-9", table = "E-7 E-6 E-8", call = JassCall.SLALOM_GEISS).rank != Rank.SAU, "not to the partner either")
        assertEquals(card("E-9"), custom("E-6", 2f, "E-6 E-9 L-7 L-8 L-9 S-7 S-8 S-9 H-9", table = "E-A", call = JassCall.SLALOM_BOCK), "the 6 wins the next trick")
        assertEquals(card("E-A"), custom("E-A", 2f, "E-A E-9 L-7 L-8 L-9 S-7 S-8 S-9 H-9", table = "E-K", call = JassCall.SLALOM_BOCK), "here it wins")
    }

    @Test
    fun `trumps are kept while they are worth something`() {
        assertTrue(custom("H-7", 2f, "H-7 E-7 E-8 E-9 L-7 L-8 L-9 S-7 S-8").suit != Suit.HERZ, "a single trump is not led")
        assertTrue(custom("H-7", 2f, "H-7 E-7 E-8 E-9 L-7 L-8 L-9 E-U L-U", table = "S-7 S-8 S-9").suit != Suit.HERZ, "not for a trick without points")
        assertTrue(custom("H-U", 2f, "H-U H-9 H-7 E-7 E-8 E-9 L-7 L-8 L-9").suit != Suit.HERZ, "no strong cards to play afterwards")
        assertEquals(card("H-9"), custom("H-9", 2f, "H-U H-9 H-7 E-A E-8 E-9 L-7 L-8 L-9"))
        assertEquals(card("E-7"), custom("E-7", 2f, "E-A E-7 E-8 L-7 L-8 L-9 S-7 S-8 S-9", call = JassCall.BOCK), "without a trump only the trained player counts")
    }

    private val eightTrumps = "H-7 H-8 H-9 H-10 H-U H-O H-K H-A"

    /** Seat 0 led them all, [winner] won them all. */
    private fun tricksOf(played: String, winner: Int = 1) = cards(played).chunked(4).map { JassTrick(leader = 0, it, winner) }

    @Test
    fun `the last trump of all is not led, whatever the trained player thinks, except for a Matsch`() {
        val played = "$eightTrumps S-6 S-7 S-8 S-9 S-10 S-U S-O S-K S-A L-6 L-7 L-8 L-9 L-U L-O L-K"
        assertEquals(Suit.EICHEL, custom("H-6", 50f, "H-6 E-7 E-8", tricksOf(played)).suit)
        assertEquals(card("H-6"), custom("H-6", 50f, "H-6 E-7 E-8", tricksOf(played, winner = 2)), "it can bring a Matsch")
        assertEquals(card("H-6"), custom("H-6", 50f, "H-6 L-10 L-A", tricksWithoutTrumps()), "the others still have trumps")
        val allButOne = tricksOf((JASS_DECK - cards("H-6 E-7 E-8 E-9").toSet()).joinToString(" ") { "${it.suit.name.first()}-${ranks[it.rank.ordinal]}" })
        assertEquals(card("H-6"), custom("H-6", 50f, "H-6", allButOne), "no other card left")
    }

    @Test
    fun `a trump that was laid away counts as gone as soon as nobody can follow a trump`() {
        val played = "S-6 S-7 S-8 S-9 S-10 S-U S-O S-K S-A L-6 L-7 L-8 H-U H-9 H-10 H-O"
        assertEquals(Suit.EICHEL, custom("H-6", 50f, "H-6 E-7 E-8", tricksOf("$played H-K H-A L-9 L-U H-7 L-O L-K L-10")).suit, "nobody followed, the 8 was laid away")
        assertEquals(card("H-6"), custom("H-6", 50f, "H-6 E-7 E-8", tricksOf("$played H-K H-A L-9 L-U L-A L-O L-K L-10")), "the one after it may have the 7 or the 8")
    }

    @Test
    fun `medium doesn't lead the last trump of all either`() {
        val trumpsGone = tricksOf("$eightTrumps S-6 S-7 S-8 S-9 S-10 S-U S-O S-K S-A L-6 L-7 L-8 L-9 E-6 E-7 E-8")
        assertTrue(choice(JassCall.HERZ, "H-6 E-10 L-10", trumpsGone).suit != Suit.HERZ)
    }

    @Test
    fun `computer players lead the partner's suit back, not the one of an opponent`() {
        val sauFell = listOf(JassTrick(leader = 2, cards("E-7 E-8 E-A E-6"), winner = 0))
        val hand = "E-U L-7 L-O S-7 S-K H-O H-U H-7"
        assertEquals(card("E-U"), choice(JassCall.BOCK, hand, sauFell))
        assertEquals(card("L-7"), choice(JassCall.BOCK, hand, sauFell, without = JassHabit.LEADS_BACK))
        assertEquals(card("L-7"), choice(JassCall.SLALOM_BOCK, hand, sauFell), "low cards win the next trick, so the sign means nothing")

        val sixFell = listOf(JassTrick(leader = 2, cards("E-K E-O E-6 E-A"), winner = 0))
        assertEquals(card("E-U"), choice(JassCall.GEISS, "E-U L-9 L-K S-9 S-A H-O H-K H-9", sixFell), "mirrored")

        val byOpponent = listOf(JassTrick(leader = 3, cards("E-7 E-A E-6 E-8"), winner = 0))
        val low = "E-9 L-7 L-O S-7 S-K H-O H-U H-7"
        assertEquals(card("L-7"), choice(JassCall.BOCK, low, byOpponent))
        assertEquals(card("E-9"), choice(JassCall.BOCK, low, byOpponent, without = JassHabit.AVOIDS_OPPONENTS_SUIT))
    }

    @Test
    fun `computer players leave the partner's trumps alone`() {
        val onlyPartnerFollowed = listOf(JassTrick(leader = 0, cards("H-O E-6 H-7 E-8"), winner = 0))
        val hand = "H-A H-K H-9 H-10 E-7 E-O L-7 S-7"
        assertEquals(Suit.HERZ, choice(JassCall.HERZ, hand, onlyPartnerFollowed, without = JassHabit.LEAVES_PARTNERS_TRUMPS).suit)
        assertTrue(choice(JassCall.HERZ, hand, onlyPartnerFollowed).suit != Suit.HERZ)
    }

    @Test
    fun `computer players give the partner points, but keep the high cards`() {
        val partnerWins = "E-7 E-A E-8"
        assertEquals(card("L-10"), choice(JassCall.BOCK, "S-A H-K L-O L-10 L-7 S-7 S-8 H-7 H-8", table = partnerWins), "the 10 first")
        assertEquals(card("L-O"), choice(JassCall.BOCK, "S-A H-K L-O L-9 L-7 S-7 S-6 H-7 H-6", table = partnerWins))
        assertEquals(card("S-A"), choice(JassCall.BOCK, "S-A H-K L-O L-9 L-7 S-7 S-6 H-7 H-6", table = partnerWins, without = JassHabit.KEEPS_HIGH_CARDS))
        assertEquals(card("L-10"), choice(JassCall.BOCK, "S-A H-K L-O L-10 L-7 S-7 S-8 H-7 H-8", table = "E-A E-8"), "the last one can't beat the Sau")
        assertEquals(card("S-A"), choice(JassCall.GEISS, "S-A H-K L-O L-9 L-7 S-7 S-8 H-7 H-8", table = "E-7 E-6 E-8"), "worth nothing but points when low cards win")
    }

    @Test
    fun `in Slalom computer players keep what wins the next trick`() {
        val opponentWins = "E-A E-7 E-8"
        val hand = "L-6 L-9 S-7 S-9 S-O H-7 H-9 H-O H-U"
        assertEquals(card("L-9"), choice(JassCall.SLALOM_BOCK, hand, table = opponentWins))
        assertEquals(card("L-6"), choice(JassCall.SLALOM_BOCK, hand, table = opponentWins, without = JassHabit.LOOKS_AT_NEXT_DIRECTION))
    }

    @Test
    fun `no level looks at hidden cards, and none thinks too long`() {
        val random = Random(5)
        val slowest = LongArray(3)
        repeat(30) { number ->
            var round = JassRound.deal(random, previousStarter = number % 4, isNoTrumpAllowed = true)
            while (!round.isOver) {
                val other = JassSeatView(round).imagine(random)
                val seat = round.currentSeat
                assertEquals(round.hands[seat], other.hands[seat])
                assertEquals(round.hands.map { it.size }, other.hands.map { it.size })
                val seed = random.nextInt()
                val choices = JassBotLevel.entries.map { level ->
                    fun choose(at: JassRound): Any? = JassBrain(level, Random(seed)).let { if (at.call == null) it.chooseCall(at) else it.chooseCard(at) }
                    val before = System.nanoTime()
                    val choice = choose(round)
                    slowest[level.ordinal] = maxOf(slowest[level.ordinal], (System.nanoTime() - before) / 1_000_000)
                    assertEquals(choice, choose(other), "$level")
                    choice
                }
                round = checkNotNull(if (round.call == null) (choices.random(random) as JassCall?)?.let(round::name) ?: round.push() else round.play(choices.random(random) as JassCard))
            }
        }
        println("jass bots: slowest decision per level in ms ${slowest.toList()}")
        assertTrue(slowest.max() < 3_000, "${slowest.toList()}")
    }

    @Test
    fun `what somebody could not follow is remembered`() {
        val random = Random(9)
        repeat(200) {
            var round = JassRound.deal(random, previousStarter = 0, isNoTrumpAllowed = false)
            round = checkNotNull(round.name(JassCall.WITH_TRUMP.random(random)))
            while (!round.isOver) {
                val view = JassSeatView(round)
                for (seat in 0..3) if (seat != view.seat) round.hands[seat].forEach { assertTrue(view.canHold(seat, it), "$it is really there") }
                round = checkNotNull(round.play(round.playableCards.random(random)))
            }
        }
    }
}
