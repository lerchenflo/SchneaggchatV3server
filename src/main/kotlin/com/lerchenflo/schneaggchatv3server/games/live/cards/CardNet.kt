package com.lerchenflo.schneaggchatv3server.games.live.cards

import java.io.DataInputStream
import java.io.InputStream

/**
 * What a player sees and one move it could make, as numbers.
 * [suits]: for every suit the inputs that are on. The suits are looked at by the same layer, so what is learned about one counts for all.
 * [roles]: which suit is trump, led, ... (-1: none). The net gets these in fixed places.
 * [table]: everything that belongs to no suit.
 */
class CardPosition(val suits: Array<IntArray>, val roles: IntArray, val table: FloatArray)

/** [layers]: sizes of the layers after the suits were put together, each a multiple of 4. */
class CardNetShape(val suitInputs: Int, val roles: Int, val tableInputs: Int, val suitSize: Int, val layers: List<Int>) {
    /** The suits in their roles, all suits together, the table. */
    val joined = (roles + 1) * suitSize + tableInputs
    val sizes = listOf(joined) + layers + 1

    /** How many numbers every part of [CardNet.weights] has. */
    val weightSizes: List<Int> = listOf(suitInputs * suitSize, suitSize) + sizes.zipWithNext().flatMap { (inputs, outputs) -> listOf(inputs * outputs, outputs) }

    /** Same inputs, other size. */
    fun sized(suitSize: Int, layers: List<Int>) = CardNetShape(suitInputs, roles, tableInputs, suitSize, layers)
}

/**
 * A small trained net that guesses how many points a move brings until the end of the round:
 * one layer for each suit (shared) -> suits by role + sum of all suits + table -> more layers -> one number.
 * Works for every game with suits; in Tarock the tarocks are one more suit. It never changes while playing, so all matches
 * share it; the training is in the test folder.
 *
 * [weights]: suit weights, suit bias, then weights and bias of every layer. A row for each input, so an input that is off costs nothing.
 */
class CardNet(val shape: CardNetShape, val weights: List<FloatArray>) {
    init {
        require(weights.map { it.size } == shape.weightSizes) { "Weights of another net" }
    }

    /** Memory of one thread. */
    inner class Worker {
        private val size = shape.suitSize
        private val suits = Array(MOST_SUITS) { FloatArray(size) }

        /** Joined suits first, then what every layer gives on. */
        private val values = shape.sizes.map(::FloatArray)

        // For the moves of one position: the last one, and its first layer before the cut
        private val before = FloatArray(shape.joined)
        private val sums = FloatArray(shape.sizes[1])
        private val lastSuits = arrayOfNulls<IntArray>(MOST_SUITS)

        fun guess(position: CardPosition): Float = guess(position, isFirst = true)

        /** The moves of one position differ little, so only the difference is calculated. */
        fun guessAll(positions: List<CardPosition>): FloatArray = FloatArray(positions.size) { guess(positions[it], isFirst = it == 0) }

        private fun guess(position: CardPosition, isFirst: Boolean): Float {
            val joined = values[0]
            joined.fill(0f)
            position.suits.forEachIndexed { index, on ->
                val out = suits[index]
                if (isFirst || lastSuits[index] !== on) {
                    weights[1].copyInto(out)
                    for (input in on) add(weights[0], input * size, out, 1f)
                    cut(out)
                    lastSuits[index] = on
                }
                add(out, 0, joined, shape.roles * size, size)
            }
            position.roles.forEachIndexed { role, suit -> if (suit >= 0) suits[suit].copyInto(joined, role * size) }
            position.table.copyInto(joined, (shape.roles + 1) * size)

            if (isFirst) {
                weights[3].copyInto(sums)
                before.fill(0f)
            }
            for (i in joined.indices) before[i] = joined[i] - before[i]
            multiply(before, weights[2], sums)
            joined.copyInto(before)
            sums.copyInto(values[1])
            for (layer in 1 until shape.sizes.size - 1) {
                cut(values[layer])
                weights[3 + 2 * layer].copyInto(values[layer + 1])
                multiply(values[layer], weights[2 + 2 * layer], values[layer + 1])
            }
            return values.last()[0]
        }

        /** Four rows at once, so the sums are read and written less often. */
        private fun multiply(input: FloatArray, weights: FloatArray, out: FloatArray) {
            val width = out.size
            val rows = IntArray(4)
            var found = 0
            for (i in input.indices) {
                if (input[i] == 0f) continue
                rows[found++] = i
                if (found == 4) {
                    addFour(weights, rows[0] * width, rows[1] * width, rows[2] * width, rows[3] * width, input[rows[0]], input[rows[1]], input[rows[2]], input[rows[3]], out)
                    found = 0
                }
            }
            for (k in 0 until found) add(weights, rows[k] * width, out, input[rows[k]])
        }

        private fun addFour(from: FloatArray, a: Int, b: Int, c: Int, d: Int, fa: Float, fb: Float, fc: Float, fd: Float, to: FloatArray) {
            for (i in to.indices) to[i] += from[a + i] * fa + from[b + i] * fb + from[c + i] * fc + from[d + i] * fd
        }

        private fun add(from: FloatArray, offset: Int, to: FloatArray, factor: Float) {
            for (i in to.indices) to[i] += from[offset + i] * factor
        }

        private fun add(from: FloatArray, fromOffset: Int, to: FloatArray, toOffset: Int, count: Int) {
            for (i in 0 until count) to[toOffset + i] += from[fromOffset + i]
        }

        private fun cut(values: FloatArray) {
            for (i in values.indices) values[i] = maxOf(0f, values[i])
        }
    }

    companion object {
        private const val MOST_SUITS = 5

        /** The nets of a file, one for each of [inputs]. Their sizes stand in the file, what goes in has to be the same as in the training. */
        fun loadAll(file: InputStream, inputs: List<CardNetShape>): List<CardNet> = DataInputStream(file.buffered()).use { input ->
            inputs.map { own ->
                val shape = own.sized(suitSize = input.readInt(), layers = List(input.readInt()) { input.readInt() })
                CardNet(shape, shape.weightSizes.map { size -> FloatArray(size) { input.readFloat() } })
            }.also { check(input.read() < 0) { "The nets were trained with other inputs" } }
        }
    }
}
