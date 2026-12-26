package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockBonus
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockContract
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockDecision
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockMove
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockNetInputs
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockNetKind
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockRound
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockSeatView
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TarockNetInputsTest {

    /** Random choices all the way, mostly in a game somebody has to play. */
    private fun everyDecision(rounds: Int, random: Random, look: (TarockDecision) -> Unit) = repeat(rounds) { number ->
        val dealt = TarockRound.deal(random, forehand = number % 4)
        val contract = TarockContract.entries[number % TarockContract.entries.size]
        val isFitting = contract.bird?.birdCard.let { it == null || it in dealt.hands[1] }
        var decision = TarockDecision(if (number % 5 == 0 || !isFitting) dealt else dealt.withContract(contract, seat = 1))
        while (!decision.round.isOver) {
            look(decision)
            decision = decision.after(decision.moves.random(random))
        }
    }

    /** The hidden cards are dealt again as they could be too: the computer player must see exactly the same. */
    @Test
    fun `the inputs of the nets never show hidden cards`() {
        val random = Random(8)
        val moved = mutableMapOf<TarockNetKind, Int>()
        var impossible = 0
        everyDecision(1_600, random) { decision ->
            val round = decision.round
            val other = TarockSeatView(round).imagine(random)
            // Without a fitting deal it makes an impossible one, with cards laid away that everybody would have seen
            if (other.laidAwayOpen != round.laidAwayOpen) {
                impossible++
                return@everyDecision
            }
            val moves = decision.moves
            assertEquals(moves, decision.copy(round = other).moves)
            if (other.hands != round.hands) moved.merge(TarockNetKind.of(round), 1, Int::plus)
            TarockNetInputs.of(decision, moves).zip(TarockNetInputs.of(decision.copy(round = other), moves)).forEach { (real, imagined) ->
                real.suits.zip(imagined.suits).forEach { (a, b) -> assertContentEquals(a, b) }
                assertContentEquals(real.roles, imagined.roles)
                assertContentEquals(real.table, imagined.table)
            }
        }
        assertTrue(TarockNetKind.entries.all { moved.getOrDefault(it, 0) > 200 }, "$moved with other hidden cards")
        assertTrue(impossible < moved.values.sum() / 50, "$impossible impossible deals")
        println("tarock inputs: $moved, impossible $impossible")
    }

    /** What the frames keep secret: which king the fourth one is. */
    @Test
    fun `the fourth king stays a secret of the declarer and the partner`() {
        val random = Random(9)
        var compared = 0
        everyDecision(20_000, random) { decision ->
            val round = decision.round
            val seat = round.currentSeat
            if (!round.isFourthKing || TarockSeatView(round).knowsCalledCard || round.tricks.size > 2) return@everyDecision
            // The same table, but another king is the one that is missing
            val called = checkNotNull(round.calledCard)
            val swapped = round.hands[checkNotNull(round.declarer)].firstOrNull { it.isKing } ?: return@everyDecision
            if ((round.table + round.tricks.flatMap { it.cards } + round.laidAway).any { it.isKing }) return@everyDecision
            val other = round.copy(calledCard = swapped, hands = round.hands.map { hand -> hand.map { if (it == called) swapped else if (it == swapped) called else it } })
            compared++
            assertEquals(round.hands[seat], other.hands[seat])
            TarockNetInputs.of(decision, decision.moves).zip(TarockNetInputs.of(decision.copy(round = other), decision.moves)).forEach { (real, changed) ->
                real.suits.zip(changed.suits).forEach { (a, b) -> assertContentEquals(a.sortedArray(), b.sortedArray()) }
                assertContentEquals(real.roles, changed.roles)
                assertContentEquals(real.table, changed.table)
            }
        }
        assertTrue(compared > 50, "$compared compared")
    }

    @Test
    fun `every move looks different, and all fit into the nets`() {
        val random = Random(10)
        val shape = TarockNetInputs.shapes.first()
        everyDecision(800, random) { decision ->
            val positions = TarockNetInputs.of(decision, decision.moves)
            assertEquals(decision.moves.size, positions.map { it.suits.map { suit -> suit.toList().sorted() } to (it.roles.toList() to it.table.toList()) }.distinct().size, "${decision.moves}")
            positions.forEach { position ->
                assertEquals(shape.tableInputs, position.table.size)
                assertTrue(position.table.all { it in 0f..2f }, "${position.table.toList()}")
                position.suits.forEach { on ->
                    assertTrue(on.all { it in 0 until shape.suitInputs })
                    assertEquals(on.size, on.distinct().size, "an input twice")
                }
            }
        }
    }

    @Test
    fun `several small choices make one move of the round`() {
        val random = Random(11)
        var away = 0
        var said = 0
        everyDecision(800, random) { decision ->
            if (decision.away.size == 5) away++
            if (decision.bonuses.size + decision.doubles.size >= 2) said++
            assertTrue(TarockBonus.VALAT !in decision.bonuses || decision.bonuses.none { it in TarockBonus.PART_OF_VALAT })
            if (decision.away.isEmpty() && decision.round.layAwayCount > 0) assertTrue(decision.moves.all { it is TarockMove.LayAway })
        }
        assertTrue(away > 20 && said > 100, "$away and $said")
    }
}
