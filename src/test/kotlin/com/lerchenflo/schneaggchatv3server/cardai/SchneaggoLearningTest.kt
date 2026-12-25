package com.lerchenflo.schneaggchatv3server.cardai

import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoDecision
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoKind
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SchneaggoLearningTest {

    @Test
    fun `every opponent only does what is allowed, and rounds come to an end`() {
        val random = Random(4)
        val seatCounts = mutableSetOf<Int>()
        val kinds = mutableSetOf<SchneaggoKind>()
        var unfinished = 0
        repeat(2_000) {
            val stranger = SchneaggoLearning.strangers.random(random)
            var state = SchneaggoLearning.deal(random)
            while (!SchneaggoLearning.isOver(state)) {
                val move = stranger(state, random)
                assertTrue(move in state.moves, "$move of ${state.moves}")
                if (move is SchneaggoDecision.Play) kinds += move.card.kind
                state = SchneaggoLearning.play(state, move)
            }
            seatCounts += state.table.seatCount
            val gains = SchneaggoLearning.gains(state, 0)
            if (state.table.round.winner == null) {
                unfinished++
                assertTrue(gains.all { it < 0 })
            } else assertEquals(0f, gains.sum(), 0.001f)
        }
        assertEquals((2..SchneaggoLearning.mostSeats).toSet(), seatCounts)
        assertEquals(SchneaggoKind.entries.toSet(), kinds)
        assertTrue(unfinished < 100, "$unfinished rounds without a winner")
    }

    @Test
    fun `every input fits into the net, also at the biggest table`() {
        val random = Random(9)
        val agent = CardAgent(SchneaggoLearning, SchneaggoLearning.shapes.map { newCardNet(it, random) })
        (List(100) { SchneaggoLearning.deal(random) } + SchneaggoLearning.deal(random, seatCount = 50)).forEach { start ->
            var state = start
            repeat(300) { if (!SchneaggoLearning.isOver(state)) state = SchneaggoLearning.play(state, agent.choose(state)) }
        }
    }

    @Test
    fun `the net only sees what its player may know`() {
        val random = Random(11)
        repeat(300) {
            var state = SchneaggoLearning.deal(random)
            while (!SchneaggoLearning.isOver(state)) {
                val round = state.table.round
                // Nobody knows a card of somebody else before hands were passed on
                if (state.table.withSchneaggCards.not()) round.hands.forEachIndexed { seat, hand -> if (seat != state.seat) assertTrue(hand.none { round.memory.knows(state.seat, it) }) }
                state = SchneaggoLearning.play(state, SchneaggoLearning.byRules(state, random))
            }
        }
    }
}
