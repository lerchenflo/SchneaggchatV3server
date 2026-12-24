package com.lerchenflo.schneaggchatv3server.cardai

import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockContract
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockNetKind
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TarockLearningTest {

    @Test
    fun `every game is practised, and every opponent only does what is allowed`() {
        val random = Random(4)
        val contracts = mutableMapOf<TarockContract, Int>()
        repeat(3_000) { number ->
            val stranger = TarockLearning.strangers.let { if (number % 50 == 0) it.last() else it.dropLast(1).random(random) }
            var state = TarockLearning.deal(random)
            while (!TarockLearning.isOver(state)) {
                val move = stranger(state, random)
                assertTrue(move in TarockLearning.moves(state), "$move of ${state.moves}")
                state = TarockLearning.play(state, move)
            }
            contracts.merge(checkNotNull(state.round.contract), 1, Int::plus)
            // Somebody wins what the others lose, and it is the same for every kind of decision. While cards are played the points of a trick count a little too
            val gains = (TarockNetKind.entries - TarockNetKind.PLAY - TarockNetKind.PLAY_COLOR).map { kind -> TarockLearning.gains(state, kind.ordinal).mapIndexed { seat, gained -> gained * TarockLearning.worth(state, kind.ordinal, seat) } }
            assertEquals(0f, gains[0].sum(), 0.1f)
            gains.forEach { other -> gains[0].zip(other).forEach { (a, b) -> assertEquals(a, b, 0.1f) } }
        }
        assertTrue(TarockContract.entries.all { contracts.getOrDefault(it, 0) > 30 }, "$contracts")
    }

    @Test
    fun `every input fits into the nets`() {
        val random = Random(9)
        val agent = CardAgent(TarockLearning, TarockLearning.shapes.map { newCardNet(it, random) })
        repeat(200) {
            var state = TarockLearning.deal(random)
            while (!TarockLearning.isOver(state)) state = TarockLearning.play(state, agent.choose(state))
        }
    }
}
