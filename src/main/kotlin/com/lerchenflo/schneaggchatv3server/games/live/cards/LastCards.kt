package com.lerchenflo.schneaggchatv3server.games.live.cards

import kotlin.math.sqrt

/** No decision of a computer player takes longer than that, however slow the server is. Usually it is a few milliseconds. */
private const val LONGEST_TRY_NANOS = 100_000_000L

/**
 * How much better each of [moves] is than the one at [usual], when each is played to the end with the same [deals] that are possible for
 * the player. Careful: less than it looks like when luck decides much. Only for the last cards of a round, before that it takes too long.
 */
fun <S, M> tryOut(moves: List<M>, usual: Int, deals: Int, deal: () -> S, result: (S, M) -> Int): FloatArray {
    val until = System.nanoTime() + LONGEST_TRY_NANOS
    val sums = DoubleArray(moves.size)
    val squares = DoubleArray(moves.size)
    var count = 0
    while (count < deals && (count == 0 || System.nanoTime() < until)) {
        val state = deal()
        val results = moves.map { result(state, it) }
        results.forEachIndexed { index, own ->
            val better = (own - results[usual]).toDouble()
            sums[index] += better
            squares[index] += better * better
        }
        count++
    }
    return FloatArray(moves.size) { index ->
        val average = sums[index] / count
        (average - sqrt((squares[index] / count - average * average).coerceAtLeast(0.0) / count)).toFloat()
    }
}
