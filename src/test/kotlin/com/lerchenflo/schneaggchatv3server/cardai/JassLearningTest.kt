package com.lerchenflo.schneaggchatv3server.cardai

import com.lerchenflo.schneaggchatv3server.games.live.jass.JassSeatView
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

class JassLearningTest {

    /** The hidden cards are dealt again as they could be too: the agent must see exactly the same. */
    @Test
    fun `the learning player never sees hidden cards`() {
        val random = Random(8)
        var compared = 0
        var moved = 0
        repeat(400) {
            var round = JassLearning.deal(random)
            while (!round.isOver) {
                val moves = JassLearning.moves(round)
                val other = JassSeatView(round).imagine(random)
                if (other.hands != round.hands) moved++
                assertContentEquals(moves, JassLearning.moves(other))
                JassLearning.look(round, moves).zip(JassLearning.look(other, moves)).forEach { (real, imagined) ->
                    real.suits.zip(imagined.suits).forEach { (a, b) -> assertContentEquals(a, b) }
                    assertContentEquals(real.roles, imagined.roles)
                    assertContentEquals(real.table, imagined.table)
                    compared++
                }
                round = JassLearning.play(round, moves.random(random))
            }
        }
        assertTrue(compared > 10_000 && moved > 5_000, "$compared compared, $moved with other hidden cards")
    }

    @Test
    fun `every input fits into the net`() {
        val random = Random(9)
        val agent = CardAgent(JassLearning, JassLearning.shapes.map { newCardNet(it, random) })
        repeat(100) {
            var round = JassLearning.deal(random)
            while (!round.isOver) round = JassLearning.play(round, agent.choose(round))
        }
    }
}
