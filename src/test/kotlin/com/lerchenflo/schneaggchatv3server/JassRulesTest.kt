package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.jass.AnnouncedWeis
import com.lerchenflo.schneaggchatv3server.games.live.jass.JASS_DECK
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassBot
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassCall
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassCard
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassRound
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassScore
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
        val round = checkNotNull(JassRound(suitHands(), starter = 0, isFirst = true).name(JassCall.SCHELLEN))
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
        val round = checkNotNull(JassRound(hands, starter = 0, isFirst = true).name(JassCall.SCHELLEN))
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
        val round = checkNotNull(JassRound(suitHands(), starter = 0, isFirst = true).name(JassCall.SCHELLEN))
        val afterKoenig = checkNotNull(round.play(card("S-K")))
        assertTrue(afterKoenig.scores.isEmpty())
        var current = afterKoenig
        repeat(3) { current = checkNotNull(current.play(current.playableCards.first())) }
        assertEquals(listOf(JassScore(0, 20, ScoreReason.STOECK)), checkNotNull(current.play(card("S-O"))).scores)
    }

    @Test
    fun `first round - the Weli names a suit, no pushing, no Bock`() {
        val round = JassRound.deal(Random(1), previousStarter = null, isNoTrumpAllowed = true)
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
        val round = JassRound(suitHands(), starter = 0, isFirst = true)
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
}
