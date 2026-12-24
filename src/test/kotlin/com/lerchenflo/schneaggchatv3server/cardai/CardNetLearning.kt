package com.lerchenflo.schneaggchatv3server.cardai

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNet
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNetShape
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardPosition
import java.io.DataOutputStream
import java.io.File
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/** Everything about a [CardNet] that only the training needs. */
fun newCardNet(shape: CardNetShape, random: Random): CardNet = CardNet(shape, buildList {
    fun weights(inputs: Int, outputs: Int, active: Int, factor: Double = 1.0) =
        add(Array(inputs) { FloatArray(outputs) { (random.nextDouble(-1.0, 1.0) * sqrt(3.0 / active) * factor).toFloat() } })
    weights(shape.suitInputs, shape.suitSize, active = 16)
    add(arrayOf(FloatArray(shape.suitSize)))
    shape.sizes.zipWithNext().forEachIndexed { index, (inputs, outputs) ->
        weights(inputs, outputs, active = inputs, factor = if (index == shape.sizes.size - 2) 0.1 else 1.0)
        add(arrayOf(FloatArray(outputs)))
    }
})

val CardNet.kilobytes get() = shape.weightSizes.sumOf { (rows, width) -> rows * width } * 4 / 1024

/** One file for all nets of a game, as [CardNet.loadAll] reads it. */
fun List<CardNet>.save(file: File) = DataOutputStream(file.outputStream().buffered()).use { out ->
    forEach { net ->
        (listOf(net.shape.suitSize, net.shape.layers.size) + net.shape.layers).forEach(out::writeInt)
        net.weights.forEach { rows -> rows.forEach { row -> row.forEach(out::writeFloat) } }
    }
}

/**
 * A bigger net that guesses exactly the same at first and can learn on: the old numbers keep their places, what is new
 * doesn't reach them yet. More layers than before come at the end and only pass on what they get.
 */
fun CardNet.grownTo(suitSize: Int, layers: List<Int>, random: Random): CardNet {
    val old = shape
    require(suitSize >= old.suitSize && layers.size >= old.layers.size) { "A net only grows" }
    // An extra layer has to have room for everything the last old one gives on
    val oldLayers = List(layers.size) { old.layers.getOrElse(it) { old.layers.last() } }
    require(layers.zip(oldLayers).all { (new, before) -> new >= before }) { "A net only grows" }
    return newCardNet(old.sized(suitSize, layers), random).also { net ->
        copyTo(net, layer = 0, List(old.suitInputs) { it }, old.suitSize)
        val blocks = old.roles + 1
        var from = List(old.joined) { if (it < blocks * old.suitSize) it / old.suitSize * suitSize + it % old.suitSize else blocks * suitSize + it - blocks * old.suitSize }
        for (index in 0..layers.size) {
            val outputs = oldLayers.getOrElse(index) { 1 }
            val oldIndex = if (index == layers.size) old.layers.size else index
            val isExtra = index in old.layers.size until layers.size
            copyTo(net, layer = 2 + 2 * index, from, outputs, old = if (isExtra) null else 2 + 2 * oldIndex)
            from = List(outputs) { it }
        }
    }
}

/** Rows [from] of [net] get what the rows of this net have, all its other rows don't reach the first [outputs]. [old] null: pass on. */
private fun CardNet.copyTo(net: CardNet, layer: Int, from: List<Int>, outputs: Int, old: Int? = layer) {
    val to = net.weights[layer]
    to.forEach { it.fill(0f, 0, outputs) }
    from.forEachIndexed { row, place -> if (old == null) to[place][row] = 1f else weights[old][row].copyInto(to[place]) }
    if (old == null) net.weights[layer + 1][0].fill(0f) else weights[old + 1][0].copyInto(net.weights[layer + 1][0])
}

/** Guesses and learns from what it guessed wrong. One for each thread. */
class LearningWorker(private val net: CardNet) {
    private val worker = net.Worker()
    private val shape = net.shape
    private val weights = net.weights
    private val size = shape.suitSize
    private val values = worker.values

    // Only needed to learn
    val gradients: List<Array<FloatArray>> by lazy { weights.map(::zerosLike) }
    private val suitErrors by lazy { Array(worker.suits.size) { FloatArray(size) } }
    private val errors by lazy { shape.sizes.map(::FloatArray) }

    fun guess(position: CardPosition): Float = worker.guess(position)
    fun guessAll(positions: List<CardPosition>): FloatArray = worker.guessAll(positions)

    /** After [guess] of the same [position]: adds what would have changed the guess by -[step]. */
    fun learn(position: CardPosition, step: Float) {
        errors.last()[0] = step
        for (layer in shape.sizes.size - 2 downTo 0) {
            back(values[layer], weights[2 + 2 * layer], gradients[2 + 2 * layer], gradients[3 + 2 * layer][0], errors[layer + 1], errors[layer])
        }
        val joinedErrors = errors[0]
        position.suits.forEachIndexed { index, on ->
            val own = suitErrors[index]
            joinedErrors.copyInto(own, 0, shape.roles * size, (shape.roles + 1) * size)
            position.roles.forEachIndexed { role, suit -> if (suit == index) for (i in 0 until size) own[i] += joinedErrors[role * size + i] }
            val out = worker.suits[index]
            for (i in 0 until size) if (out[i] <= 0f) own[i] = 0f
            add(own, gradients[1][0], 1f)
            for (input in on) add(own, gradients[0][input], 1f)
        }
    }

    private fun back(input: FloatArray, weights: Array<FloatArray>, gradient: Array<FloatArray>, biasGradient: FloatArray, errors: FloatArray, inputErrors: FloatArray) {
        add(errors, biasGradient, 1f)
        for (row in input.indices) {
            val value = input[row]
            // What is off neither was to blame nor passes a blame on
            if (value == 0f) {
                inputErrors[row] = 0f
                continue
            }
            inputErrors[row] = dot(weights[row], errors)
            add(errors, gradient[row], value)
        }
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var s0 = 0f
        var s1 = 0f
        var s2 = 0f
        var s3 = 0f
        var i = 0
        while (i + 3 < b.size) {
            s0 += a[i] * b[i]
            s1 += a[i + 1] * b[i + 1]
            s2 += a[i + 2] * b[i + 2]
            s3 += a[i + 3] * b[i + 3]
            i += 4
        }
        while (i < b.size) {
            s0 += a[i] * b[i]
            i++
        }
        return s0 + s1 + s2 + s3
    }

    private fun add(from: FloatArray, to: FloatArray, factor: Float) {
        for (i in to.indices) to[i] += from[i] * factor
    }
}

private fun zerosLike(rows: Array<FloatArray>) = Array(rows.size) { FloatArray(rows[it].size) }

/** Changes the weights of [net] a little against the errors (Adam). */
class CardNetTeacher(private val net: CardNet) {
    private val means = net.weights.map(::zerosLike)
    private val squares = net.weights.map(::zerosLike)
    private var steps = 0

    /** One job for every part of the weights, they don't depend on each other. */
    fun step(workers: List<LearningWorker>, samples: Int, rate: Float): List<() -> Unit> {
        steps++
        val meanFix = 1f / (1f - Math.pow(0.9, steps.toDouble()).toFloat())
        val squareFix = 1f / (1f - Math.pow(0.999, min(steps, 100_000).toDouble()).toFloat())
        return net.weights.indices.flatMap { layer ->
            val rows = net.weights[layer]
            val part = maxOf(1, PART / rows[0].size)
            rows.indices.step(part).map { from -> { for (row in from until min(from + part, rows.size)) change(layer, row, workers, samples, rate, meanFix, squareFix) } }
        }
    }

    private fun change(layer: Int, row: Int, workers: List<LearningWorker>, samples: Int, rate: Float, meanFix: Float, squareFix: Float) {
        val weights = net.weights[layer][row]
        val sum = workers.first().gradients[layer][row]
        for (index in 1 until workers.size) {
            val own = workers[index].gradients[layer][row]
            for (i in sum.indices) sum[i] += own[i]
            own.fill(0f)
        }
        val mean = means[layer][row]
        val square = squares[layer][row]
        val share = 1f / samples
        for (i in sum.indices) {
            val gradient = sum[i] * share
            mean[i] = 0.9f * mean[i] + 0.1f * gradient
            square[i] = 0.999f * square[i] + 0.001f * gradient * gradient
            weights[i] -= rate * mean[i] * meanFix / (sqrt(square[i] * squareFix) + 1e-6f)
        }
        sum.fill(0f)
    }

    private companion object {
        const val PART = 32_768
    }
}
