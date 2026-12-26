package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.blackjack.BlackjackCard
import com.lerchenflo.schneaggchatv3server.games.live.blackjack.BlackjackHand
import com.lerchenflo.schneaggchatv3server.games.live.blackjack.BlackjackHandState
import com.lerchenflo.schneaggchatv3server.games.live.blackjack.BlackjackMove
import com.lerchenflo.schneaggchatv3server.games.live.blackjack.BlackjackSeat
import com.lerchenflo.schneaggchatv3server.games.live.blackjack.BlackjackShoe
import com.lerchenflo.schneaggchatv3server.games.live.blackjack.BlackjackStrategy
import com.lerchenflo.schneaggchatv3server.games.live.blackjack.BlackjackSuit
import com.lerchenflo.schneaggchatv3server.games.live.blackjack.HandValue
import com.lerchenflo.schneaggchatv3server.games.live.blackjack.handValue
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BlackjackRulesTest {

    private var id = 0
    private fun card(rank: String) = BlackjackCard(++id, BlackjackSuit.SPADES, rank)
    private fun cards(ranks: String) = ranks.split(" ").map(::card)
    private fun value(ranks: String) = cards(ranks).handValue()

    /** Somebody with this bet and these two cards. */
    private fun seat(ranks: String, bet: Int = 100) = BlackjackSeat(0, ObjectId.get(), startChips = 1_000, betStep = 10).also { seat ->
        seat.bet(bet)
        cards(ranks).let { (first, second) -> seat.deal(first, second) }
    }

    private fun BlackjackSeat.play(kind: BlackjackMove, vararg next: String): Boolean {
        val waiting = next.toMutableList()
        return move(kind) { card(waiting.removeFirst()) }
    }

    private fun BlackjackSeat.chipsAgainst(bank: String): Int = also { it.settle(cards(bank), round = 1) }.chips

    @Test
    fun `an ace counts eleven as long as it fits`() {
        assertEquals(HandValue(21, true), value("A K"))
        assertEquals(HandValue(18, true), value("A 7"))
        assertEquals(HandValue(18, false), value("A 7 10"))
        assertEquals(HandValue(12, true), value("A A"))
        assertEquals(HandValue(13, false), value("A A A 10"))
        assertEquals(HandValue(26, false), value("K Q 6"))
    }

    @Test
    fun `payouts`() {
        assertEquals(1_100, seat("K 9").also { it.play(BlackjackMove.STAND) }.chipsAgainst("K 8"))
        assertEquals(1_000, seat("K 8").also { it.play(BlackjackMove.STAND) }.chipsAgainst("K 8"))
        assertEquals(900, seat("K 7").also { it.play(BlackjackMove.STAND) }.chipsAgainst("K 8"))
        assertEquals(1_100, seat("K 2").also { it.play(BlackjackMove.STAND) }.chipsAgainst("K 6 9"), "the bank is bust")
        assertEquals(900, seat("K 6").also { it.play(BlackjackMove.HIT, "9") }.chipsAgainst("K 6 9"), "bust loses even when the bank is bust too")
        assertEquals(1_150, seat("A K").chipsAgainst("K 8"))
        assertEquals(1_023, seat("A K", bet = 15).chipsAgainst("K 8"), "3:2 is rounded up")
        assertEquals(1_000, seat("A K").chipsAgainst("A Q"))
        assertEquals(1_150, seat("A K").chipsAgainst("7 7 7"), "a blackjack beats 21 of three cards")
        assertEquals(900, seat("7 7").also { it.play(BlackjackMove.HIT, "7") }.chipsAgainst("A K"), "21 of three cards loses against a blackjack")
    }

    @Test
    fun `double gives exactly one card for twice the bet`() {
        val seat = seat("6 5")
        assertTrue(seat.play(BlackjackMove.DOUBLE, "2"))
        assertEquals(800, seat.chips)
        assertEquals(null, seat.currentHand)
        assertEquals(1_200, seat.chipsAgainst("K 6 K"))
        assertFalse(seat("6 5", bet = 600).play(BlackjackMove.DOUBLE, "2"), "too few chips")
        val three = seat("2 3").also { it.play(BlackjackMove.HIT, "4") }
        assertFalse(three.play(BlackjackMove.DOUBLE, "2"), "only with two cards")
    }

    @Test
    fun `split hands play one after the other, up to four`() {
        val seat = seat("8 8")
        assertTrue(seat.play(BlackjackMove.SPLIT, "8", "3"))
        assertEquals(listOf("8 8", "8 3"), seat.hands.map { hand -> hand.cards.joinToString(" ") { it.rank } })
        assertTrue(seat.play(BlackjackMove.SPLIT, "8", "K"))
        assertTrue(seat.play(BlackjackMove.SPLIT, "8", "K"))
        assertEquals(4, seat.hands.size)
        assertFalse(seat.play(BlackjackMove.SPLIT, "2", "2"), "a fifth hand")
        assertEquals(600, seat.chips)
        assertTrue(seat.play(BlackjackMove.STAND))
        assertEquals(1, seat.currentHand)
        assertTrue(seat("K J").canSplit(0), "same value")
        assertFalse(seat("9 J").canSplit(0))
        assertFalse(seat("8 8", bet = 600).canSplit(0), "too few chips")
    }

    @Test
    fun `split aces get one card each, and 21 after a split is no blackjack`() {
        val seat = seat("A A")
        assertTrue(seat.play(BlackjackMove.SPLIT, "K", "5"))
        assertEquals(null, seat.currentHand)
        assertEquals(listOf(BlackjackHandState.STANDING, BlackjackHandState.STANDING), seat.hands.map { it.state })
        assertEquals(0, seat.blackjacks)
        assertEquals(1_000, seat.chipsAgainst("K 7"), "one hand wins 1 to 1, the other one loses")
    }

    @Test
    fun `insurance costs half and pays two to one`() {
        assertEquals(1_000, seat("K 9").also { it.insure(true) }.chipsAgainst("A K"))
        assertEquals(850, seat("K 7").also { it.insure(true) }.also { it.play(BlackjackMove.STAND) }.chipsAgainst("A 9"))
        assertEquals(900, seat("K 9").also { it.insure(false) }.chipsAgainst("A K"))
        assertFalse(seat("K 9", bet = 700).canInsure, "too few chips")
    }

    @Test
    fun `bets go in tens or everything, and nobody sits out twice`() {
        val seat = BlackjackSeat(0, ObjectId.get(), startChips = 1_000, betStep = 10)
        assertEquals(listOf(true, true, true, false, false, false), listOf(0, 10, 1_000, 5, 15, 1_010).map(seat::mayBet))
        assertFalse(seat.mayBet(-10))
        seat.bet(0)
        seat.beginRound()
        assertFalse(seat.mayBet(0))
        seat.bet(100)
        seat.beginRound()
        assertTrue(seat.mayBet(0))
        val odd = seat("A K", bet = 10).also { it.settle(cards("9 9"), 1) }
        assertEquals(1_015, odd.chips)
        assertTrue(odd.mayBet(1_015), "all in also with an odd rest")
        assertFalse(odd.mayBet(1_005))
    }

    @Test
    fun `the shoe holds six decks and is shuffled below a quarter`() {
        val shoe = BlackjackShoe(Random(1))
        val all = List(312) { shoe.draw() }
        assertTrue(all.groupBy { it.suit to it.rank }.values.all { it.size == 6 })
        assertEquals((1..312).toList(), all.map { it.id })
        val other = BlackjackShoe(Random(2))
        repeat(234) { other.draw() }
        assertFalse(other.shuffleWhenLow())
        other.draw()
        assertTrue(other.shuffleWhenLow())
        assertEquals(1.0, other.share)
    }

    /** The known edge of the bank with these rules is about half a percent of the bet. */
    @Test
    fun `the computer plays the basic strategy`() {
        val shoe = BlackjackShoe(Random(5))
        val rounds = 400_000
        var gained = 0L
        repeat(rounds) {
            shoe.shuffleWhenLow()
            val seat = seat("2 3").also { it.beginRound() }
            seat.bet(10)
            seat.deal(shoe.draw(), shoe.draw())
            val bank = mutableListOf(shoe.draw(), shoe.draw())
            val isOver = bank.handValue().value == 21
            while (!isOver) {
                val hand = seat.currentHand ?: break
                val move = BlackjackStrategy.decide(seat.hands[hand], bank.first(), seat.canDouble(hand), seat.canSplit(hand))
                assertTrue(seat.move(move, shoe::draw))
            }
            if (!isOver) while (bank.handValue().value < 17) bank += shoe.draw()
            seat.settle(bank, 1)
            gained += checkNotNull(seat.gained)
        }
        val share = gained / (rounds * 10.0)
        println("BLACKJACK the computer gains ${share * 100} % of its bets")
        assertTrue(share in -0.012..0.003, "$share")
    }
}
