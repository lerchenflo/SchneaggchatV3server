package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SCHNEAGGO_DECK
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoAgent
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoBotLevel
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoCard
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoColor
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoColor.ORANGE
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoColor.PINK
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoColor.TEAL
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoDecision
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoKind
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoKind.ALL_DRAW
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoKind.DRAW_FOUR
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoKind.DRAW_TWO
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoKind.HUNT
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoKind.JUMP
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoKind.NUMBER
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoKind.PASS_ON
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoKind.REVERSE
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoKind.SKIP
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoKind.WISH
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoMoveKind
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoRound
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoRules
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoSupply
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.make
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.moves
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.points
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SchneaggoRulesTest {

    private var lastId = 0
    private fun card(kind: SchneaggoKind, color: SchneaggoColor? = null, number: Int? = null) = SchneaggoCard(++lastId, color, kind, number)
    private fun number(color: SchneaggoColor, number: Int) = card(NUMBER, color, number)
    private fun filler(count: Int) = List(count) { number(PINK, 1) }

    private val rules = SchneaggoRules(stacking = true, throwIn = true, penaltyCards = 2)

    /** The first open card is an orange 5, seat 0 begins, every drawn card is a pink 1 unless [drawn] says otherwise. */
    private fun round(vararg hands: List<SchneaggoCard>, rules: SchneaggoRules = this.rules, drawn: () -> SchneaggoCard = { number(PINK, 1) }) =
        SchneaggoRound(hands.toList(), number(ORANGE, 5), starter = 0, rules, drawn)

    private fun SchneaggoRound.sizes() = hands.map { it.size }

    @Test
    fun `a deck has 112 cards, 108 without the Schneagg cards`() {
        assertEquals(112, SCHNEAGGO_DECK.size)
        assertEquals(108, SCHNEAGGO_DECK.count { !it.kind.isSchneaggCard })
    }

    @Test
    fun `the supply leaves the Schneagg cards out and never repeats an id`() {
        val supply = SchneaggoSupply(Random(1), withSchneaggCards = false)
        val cards = List(5_000) { supply.next() }
        assertTrue(cards.none { it.kind.isSchneaggCard })
        assertEquals(cards.size, cards.map { it.id }.toSet().size)
        assertEquals(NUMBER, supply.nextNumber().kind)
    }

    @Test
    fun `points are the number, 20 for colored special cards and 50 for black ones`() {
        assertEquals(listOf(0, 9, 20, 50, 50), listOf(number(PINK, 0), number(PINK, 9), card(SKIP, PINK), card(WISH), card(HUNT)).map { it.points })
    }

    @Test
    fun `color, sign and black cards fit, nothing else`() {
        val sameColor = number(ORANGE, 1)
        val sameNumber = number(TEAL, 5)
        val black = card(WISH)
        val round = round(listOf(sameColor, sameNumber, black, number(TEAL, 6), card(SKIP, TEAL)), filler(3))
        assertEquals(listOf(sameColor, sameNumber, black), round.playable(0))
        assertTrue(round.playable(1).isEmpty(), "not the turn of seat 1")
    }

    @Test
    fun `a refused move changes nothing`() {
        val wrong = number(TEAL, 6)
        val round = round(listOf(wrong, card(WISH), card(JUMP)), filler(3))
        assertFalse(round.play(0, wrong.id))
        assertFalse(round.play(0, cardId = 9_999))
        assertFalse(round.play(0, round.hands[0][1].id), "a black card needs a color")
        assertFalse(round.play(0, round.hands[0][2].id, TEAL, targetSeat = 0), "no jump to oneself")
        assertFalse(round.play(0, round.hands[0][2].id, TEAL, targetSeat = 2), "no such seat")
        assertFalse(round.draw(1))
        assertFalse(round.pass(0), "passing needs a drawn card")
        assertEquals(listOf(3, 3), round.sizes())
        assertNull(round.lastMove)
    }

    @Test
    fun `skip and reverse, with two players both give another turn`() {
        val skip = card(SKIP, ORANGE)
        val reverse = card(REVERSE, ORANGE)
        fun three(first: SchneaggoCard) = round(listOf(first) + filler(3), filler(3), filler(3)).also { assertTrue(it.play(0, first.id)) }
        fun two(first: SchneaggoCard) = round(listOf(first) + filler(3), filler(3)).also { assertTrue(it.play(0, first.id)) }
        assertEquals(2, three(skip).currentSeat)
        assertEquals(2, three(reverse).currentSeat)
        assertFalse(three(reverse).isClockwise)
        assertEquals(0, two(skip).currentSeat)
        assertEquals(0, two(reverse).currentSeat)
    }

    @Test
    fun `stacking - plus 2 on plus 2, plus 4 on both, never plus 2 on plus 4`() {
        val first = card(DRAW_TWO, ORANGE)
        val second = card(DRAW_TWO, TEAL)
        val four = card(DRAW_FOUR)
        val tooLate = card(DRAW_TWO, PINK)
        val round = round(listOf(first) + filler(3), listOf(second, card(WISH)) + filler(3), listOf(four) + filler(3), listOf(tooLate) + filler(3))
        assertTrue(round.play(0, first.id))
        assertEquals(listOf(second), round.playable(1), "no other card on a running sum")
        assertTrue(round.play(1, second.id))
        assertTrue(round.play(2, four.id, PINK))
        assertEquals(8, round.drawSum)
        assertTrue(round.playable(3).isEmpty())
        assertTrue(round.draw(3))
        assertEquals(12, round.hands[3].size)
        assertEquals(8, round.lastMove?.drawnCount)
        assertEquals(0, round.drawSum)
        assertEquals(0, round.currentSeat, "drawing the sum costs the turn")
        assertFalse(round.canPass)
    }

    @Test
    fun `without stacking the sum has to be drawn`() {
        val two = card(DRAW_TWO, ORANGE)
        val round = round(listOf(two) + filler(3), listOf(card(DRAW_TWO, TEAL), card(DRAW_FOUR)), rules = rules.copy(stacking = false))
        assertTrue(round.play(0, two.id))
        assertTrue(round.playable(1).isEmpty())
        assertTrue(round.draw(1))
        assertEquals(4, round.hands[1].size)
    }

    @Test
    fun `a drawn card that fits may be played or kept, else the next one goes`() {
        val fitting = number(ORANGE, 9)
        val kept = round(listOf(number(ORANGE, 1)) + filler(2), filler(3), drawn = { fitting })
        assertTrue(kept.draw(0))
        assertEquals(0, kept.currentSeat)
        assertEquals(listOf(fitting), kept.playable(0), "only the drawn card")
        assertFalse(kept.draw(0), "only one card")
        assertTrue(kept.pass(0))
        assertEquals(1, kept.currentSeat)

        val useless = round(filler(3), filler(3))
        assertTrue(useless.draw(0))
        assertEquals(1, useless.currentSeat)
        assertFalse(useless.canPass)
    }

    @Test
    fun `throwing in - exactly the same card, play goes on after the thrower`() {
        val seven = number(ORANGE, 7)
        val same = number(ORANGE, 7)
        val otherColor = number(TEAL, 7)
        val round = round(listOf(seven) + filler(3), filler(3), listOf(same, otherColor) + filler(2), filler(3))
        assertTrue(round.play(0, seven.id))
        assertFalse(round.throwIn(2, otherColor.id))
        assertEquals(listOf(same), round.throwable(2))
        assertTrue(round.throwIn(2, same.id))
        assertEquals(3, round.currentSeat)
        assertEquals(SchneaggoMoveKind.THROWN_IN, round.lastMove?.kind)
    }

    @Test
    fun `throwing in is over after the next move, off by setting and never on the first card`() {
        val seven = number(ORANGE, 7)
        val same = number(ORANGE, 7)
        val late = round(listOf(seven) + filler(3), filler(3), listOf(same) + filler(3))
        assertTrue(late.play(0, seven.id))
        assertTrue(late.draw(1))
        assertFalse(late.throwIn(2, same.id))

        val off = round(listOf(seven) + filler(3), listOf(same) + filler(3), rules = rules.copy(throwIn = false))
        assertTrue(off.play(0, seven.id))
        assertFalse(off.throwIn(1, same.id))

        val firstCard = number(ORANGE, 5)
        assertFalse(round(filler(3), listOf(firstCard) + filler(2)).throwIn(1, firstCard.id))
    }

    @Test
    fun `a thrown-in plus 2 adds to the sum, also without stacking, black cards can't be thrown in`() {
        val two = card(DRAW_TWO, ORANGE)
        val same = card(DRAW_TWO, ORANGE)
        val round = round(listOf(two) + filler(3), filler(3), listOf(same) + filler(3), rules = rules.copy(stacking = false))
        assertTrue(round.play(0, two.id))
        assertTrue(round.throwIn(2, same.id))
        assertEquals(4, round.drawSum)
        assertEquals(0, round.currentSeat)

        val wish = card(WISH)
        val secondWish = card(WISH)
        val black = round(listOf(wish) + filler(3), listOf(secondWish) + filler(3))
        assertTrue(black.play(0, wish.id, TEAL))
        assertFalse(black.throwIn(1, secondWish.id))
    }

    @Test
    fun `whoever forgets to call can be caught until the next move`() {
        val card = number(ORANGE, 1)
        fun played() = round(listOf(card) + filler(1), filler(3), filler(3)).also { assertTrue(it.play(0, card.id)) }

        val caught = played()
        assertEquals(0, caught.catchableSeat)
        assertFalse(caught.catch(seat = 0, target = 0))
        assertFalse(caught.catch(seat = 2, target = 1))
        assertTrue(caught.catch(seat = 2, target = 0))
        assertEquals(3, caught.hands[0].size)
        assertEquals(1, caught.currentSeat, "catching does not take the turn")
        assertFalse(caught.catch(seat = 1, target = 0), "only once")

        val tooLate = played()
        assertTrue(tooLate.draw(1))
        assertFalse(tooLate.catch(seat = 2, target = 0))

        val calledAfter = played()
        assertTrue(calledAfter.call(0))
        assertTrue(calledAfter.hasCalled(0))
        assertFalse(calledAfter.catch(seat = 2, target = 0))
    }

    @Test
    fun `calling before the card counts, but not when drawing instead`() {
        val card = number(ORANGE, 1)
        val before = round(listOf(card) + filler(1), filler(3))
        assertFalse(before.call(1), "not the turn of seat 1")
        assertTrue(before.call(0))
        assertFalse(before.canCall(0), "once is enough")
        assertTrue(before.play(0, card.id))
        assertNull(before.catchableSeat)
        assertTrue(before.hasCalled(0))

        val drew = round(listOf(card) + filler(1), filler(3))
        assertTrue(drew.call(0))
        assertTrue(drew.draw(0))
        assertFalse(drew.hasCalled(0))
    }

    @Test
    fun `without a penalty nobody calls and nobody is caught`() {
        val card = number(ORANGE, 1)
        val round = round(listOf(card) + filler(1), filler(3), rules = rules.copy(penaltyCards = 0))
        assertFalse(round.canCall(0))
        assertTrue(round.play(0, card.id))
        assertNull(round.catchableSeat)
    }

    @Test
    fun `everybody draws, only the player does not`() {
        val card = card(ALL_DRAW)
        val round = round(listOf(card) + filler(3), filler(3), filler(3))
        assertTrue(round.play(0, card.id, TEAL))
        assertEquals(listOf(3, 4, 4), round.sizes())
        assertEquals(TEAL, round.color)
        assertEquals(1, round.currentSeat)
    }

    @Test
    fun `hands go to the left in both directions, and nobody has to call for one`() {
        val reverse = card(REVERSE, ORANGE)
        val passOn = card(PASS_ON)
        val round = round(listOf(reverse) + filler(5), filler(4), listOf(passOn) + filler(1))
        assertTrue(round.play(0, reverse.id))
        assertTrue(round.play(2, passOn.id, TEAL))
        assertEquals(listOf(1, 5, 4), round.sizes())
        assertNull(round.catchableSeat)
        assertEquals(1, round.currentSeat)
    }

    @Test
    fun `jump goes to the picked seat and keeps the direction`() {
        val jump = card(JUMP)
        val round = round(listOf(jump) + filler(3), filler(3), filler(3), filler(3))
        assertTrue(round.play(0, jump.id, TEAL, targetSeat = 2))
        assertEquals(2, round.currentSeat)
        assertEquals(2, round.lastMove?.targetSeat)
        assertTrue(round.isClockwise)
    }

    @Test
    fun `the hunted one draws until the color comes, 10 cards at most, and loses the turn`() {
        val hunt = card(HUNT)
        val drawn = ArrayDeque(listOf(number(PINK, 1), card(WISH), number(TEAL, 3)))
        val found = round(listOf(hunt) + filler(3), filler(3), filler(3), drawn = { drawn.removeFirst() })
        assertTrue(found.play(0, hunt.id, TEAL))
        assertEquals(listOf(3, 6, 3), found.sizes())
        assertEquals(3, found.lastMove?.drawnCount)
        assertEquals(1, found.lastMove?.targetSeat)
        assertEquals(2, found.currentSeat)

        val never = round(listOf(hunt) + filler(3), filler(3), filler(3))
        assertTrue(never.play(0, hunt.id, TEAL))
        assertEquals(13, never.hands[1].size)
    }

    @Test
    fun `the last card wins, its effect still counts for the points`() {
        fun winWith(last: SchneaggoCard, others: Int = 1) = round(listOf(last), *Array(others) { filler(1) })
            .also { assertTrue(it.play(0, last.id, TEAL, targetSeat = 1)) }
            .also { assertEquals(0, it.winner) }

        assertEquals(1, winWith(number(ORANGE, 1)).pointsOfWinner())
        assertEquals(3, winWith(card(DRAW_TWO, ORANGE)).pointsOfWinner())
        assertEquals(5, winWith(card(DRAW_FOUR)).pointsOfWinner())
        assertEquals(4, winWith(card(ALL_DRAW), others = 2).pointsOfWinner())
        assertEquals(11, winWith(card(HUNT)).pointsOfWinner())
        assertEquals(1, winWith(card(PASS_ON)).pointsOfWinner())
    }

    @Test
    fun `nothing is allowed after the round is won`() {
        val last = number(ORANGE, 7)
        val same = number(ORANGE, 7)
        val round = round(listOf(last), listOf(same))
        assertTrue(round.play(0, last.id))
        assertTrue(round.playable(1).isEmpty())
        assertFalse(round.throwIn(1, same.id))
        assertFalse(round.draw(1))
    }

    @Test
    fun `random rounds of 2 to 50 players come to an end`() {
        for (seatCount in listOf(2, 3, 8, 50)) repeat(20) { seed ->
            val random = Random(seed)
            val round = SchneaggoRound.deal(seatCount, starter = 0, rules, SchneaggoSupply(random, withSchneaggCards = true))
            var moves = 0
            while (round.winner == null && moves++ < 50_000) {
                val seat = round.currentSeat
                val card = round.playable(seat).randomOrNull(random)
                val target = (seat + 1) % seatCount
                assertTrue(if (card != null) round.play(seat, card.id, SchneaggoColor.entries.random(random), target) else if (round.canDraw) round.draw(seat) else round.pass(seat))
                assertTrue(round.hands.withIndex().all { (index, hand) -> hand.isNotEmpty() || index == round.winner })
            }
            assertNotNull(round.winner, "$seatCount players, seed $seed")
        }
    }

    // ── What can be remembered ──

    @Test
    fun `who draws doesn't have the color, until several cards come in`() {
        val round = round(filler(3), listOf(card(DRAW_TWO, ORANGE), number(ORANGE, 2), number(PINK, 2)), rules = rules.copy(stacking = false))
        assertTrue(round.draw(0))
        assertEquals(setOf(ORANGE), round.memory.missing(0))
        assertTrue(round.play(1, round.hands[1].first().id))
        assertEquals(setOf(ORANGE), round.memory.missing(0))
        assertTrue(round.draw(0))
        assertTrue(round.memory.missing(0).isEmpty(), "two new cards")
    }

    @Test
    fun `everybody knows only the hand they gave away, and what was seen goes with it`() {
        val passOn = card(PASS_ON)
        val hands = listOf(filler(3), filler(3) + passOn, filler(3))
        val round = round(*hands.toTypedArray())
        assertTrue(round.draw(0))
        assertTrue(round.play(1, passOn.id, TEAL))
        for (seat in 0..2) for (hand in 0..2) assertEquals(hand == (seat + 1) % 3, round.hands[hand].all { round.memory.knows(seat, it) }, "$seat about $hand")
        assertEquals(listOf(emptySet(), setOf(ORANGE), emptySet()), (0..2).map(round.memory::missing))
        assertTrue((0..2).all { round.memory.wished(it) == null }, "the hand of the wish is gone")
    }

    // ── Computer players ──

    private fun winner(levels: List<SchneaggoBotLevel>, random: Random): SchneaggoBotLevel? {
        val rules = SchneaggoRules(stacking = random.nextBoolean(), throwIn = false, penaltyCards = 0)
        val round = SchneaggoRound.deal(levels.size, starter = random.nextInt(levels.size), rules, SchneaggoSupply(random, withSchneaggCards = true))
        val players = levels.map { SchneaggoAgent(it.misjudged, withSchneaggCards = true, random) }
        repeat(1_000) {
            assertTrue(round.make(players[round.currentSeat].decide(round)))
            round.winner?.let { return levels[it] }
        }
        return null
    }

    @Test
    fun `the higher level wins`() {
        SchneaggoBotLevel.entries.zipWithNext().forEach { (weak, strong) ->
            val wins = (1..8_000).toList().parallelStream().map { seed -> winner(List(4) { if (it % 2 == seed % 2) strong else weak }, Random(seed)) }.toList()
            val share = wins.count { it == strong }.toDouble() / wins.count { it != null }
            println("schneaggo bots: $strong wins $share of the rounds against $weak")
            assertTrue(share > 0.52, "$strong against $weak: $share")
        }
    }

    @Test
    fun `computer players don't look at hidden cards`() {
        repeat(300) { seed ->
            val random = Random(seed)
            val mine = List(6) { SCHNEAGGO_DECK.random(random).copy(id = 100 + it) }
            // The same table, only the cards of the others are different
            val choices = (1..5).map { other ->
                val supply = SchneaggoSupply(Random(seed * 10 + other), withSchneaggCards = true)
                val round = SchneaggoRound(listOf(mine, List(3) { supply.next() }, List(5) { supply.next() }), number(ORANGE, 5).copy(id = 99), starter = 0, rules, supply::next)
                SchneaggoAgent(SchneaggoBotLevel.HARD.misjudged, withSchneaggCards = true, random).decide(round)
            }
            assertEquals(1, choices.toSet().size, "$choices")
        }
    }

    @Test
    fun `weaker computer players never draw with a fitting card`() {
        val random = Random(5)
        repeat(100) {
            val round = SchneaggoRound.deal(3, starter = 0, rules, SchneaggoSupply(random, withSchneaggCards = true))
            for (level in listOf(SchneaggoBotLevel.EASY, SchneaggoBotLevel.MEDIUM)) {
                val decision = SchneaggoAgent(level.misjudged, withSchneaggCards = true, random).decide(round)
                assertTrue(decision in round.moves())
                assertEquals(round.playable(0).isEmpty(), decision == SchneaggoDecision.Draw)
            }
        }
    }
}
