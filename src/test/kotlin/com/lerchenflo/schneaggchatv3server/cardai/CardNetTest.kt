package com.lerchenflo.schneaggchatv3server.cardai

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNet
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNetShape
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardPosition
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CardNetTest {
    private val shape = CardNetShape(suitInputs = 20, roles = 2, tableInputs = 5, suitSize = 8, layers = listOf(12, 8))

    private fun position(random: Random) = CardPosition(
        suits = Array(4) { (0 until 20).filter { random.nextInt(3) == 0 }.toIntArray() },
        roles = intArrayOf(random.nextInt(-1, 4), random.nextInt(4)),
        table = FloatArray(5) { random.nextFloat() },
    )

    @Test
    fun `learning goes the way the guess really changes`() {
        val random = Random(3)
        val net = newCardNet(shape, random)
        val worker = LearningWorker(net)
        val position = position(random)
        worker.guess(position)
        worker.learn(position, 1f)
        net.weights.forEachIndexed { layer, rows ->
            repeat(40) {
                val row = random.nextInt(rows.size)
                val weights = rows[row]
                val index = random.nextInt(weights.size)
                val usual = weights[index]
                weights[index] = usual + 0.01f
                val above = worker.guess(position)
                weights[index] = usual - 0.01f
                val below = worker.guess(position)
                weights[index] = usual
                assertEquals((above - below) / 0.02f, worker.gradients[layer][row][index], 0.02f, "layer $layer, row $row, weight $index")
            }
        }
    }

    @Test
    fun `the short way for the moves of one position gives the same guesses`() {
        val random = Random(4)
        val worker = LearningWorker(newCardNet(shape, random))
        repeat(20) {
            val first = position(random)
            val moves = listOf(first) + List(5) { CardPosition(first.suits.copyOf().also { it[random.nextInt(4)] = intArrayOf(1, 5) }, first.roles, FloatArray(5) { random.nextFloat() }) }
            worker.guessAll(moves).forEachIndexed { index, guess -> assertTrue(abs(guess - worker.guess(moves[index])) < 1e-4) }
        }
    }

    @Test
    fun `a grown net guesses the same and everything in it can learn`() {
        val random = Random(6)
        val small = newCardNet(shape, random)
        listOf(listOf(12, 8), listOf(20, 16), listOf(20, 16, 8), listOf(16, 12, 12, 8)).forEach { layers ->
            val grown = small.grownTo(suitSize = 16, layers, random)
            val worker = LearningWorker(grown)
            repeat(20) {
                val position = position(random)
                assertEquals(small.Worker().guess(position), worker.guess(position), 1e-4f)
                worker.learn(position, 1f)
            }
            grown.weights.indices.forEach { layer -> assertTrue(worker.gradients[layer].any { row -> row.any { it != 0f } }, "layer $layer of $layers") }
        }
    }

    @Test
    fun `it learns a simple rule`() {
        val random = Random(5)
        val net = newCardNet(shape, random)
        val worker = LearningWorker(net)
        val teacher = CardNetTeacher(net)
        fun truth(position: CardPosition) = (if (3 in position.suits[position.roles[1]]) 0.5f else -0.5f) + position.table[0]
        var missed = 0.0
        repeat(600) { round ->
            missed = List(64) { position(random) }.sumOf { position ->
                val miss = worker.guess(position) - truth(position)
                worker.learn(position, miss)
                (miss * miss).toDouble()
            } / 64
            teacher.step(listOf(worker), 64, 0.005f).forEach { it() }
        }
        assertTrue(missed < 0.02, "still $missed")
    }
}
