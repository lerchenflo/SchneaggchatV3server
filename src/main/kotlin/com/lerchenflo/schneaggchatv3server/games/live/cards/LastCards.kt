package com.lerchenflo.schneaggchatv3server.games.live.cards

import kotlin.math.sqrt

/**
 * How much better each of [moves] is than the one at [usual], when each is played to the end with the same [deals] that are possible for
 * the player. Careful: less than it looks like when luck decides much. Only for the last cards of a round, before that it takes too long.
 * Always tries all [deals], no matter how busy the server is: the same cards and the same luck have to end in the same decision.
 * Keywords: try, last cards, compare, moves, deals, simulate, computer player
 */
fun <S, M> tryOut(moves: List<M>, usual: Int, deals: Int, deal: () -> S, result: (S, M) -> Int): FloatArray {
    val sums = DoubleArray(moves.size)
    val squares = DoubleArray(moves.size)
    repeat(deals) {
        val state = deal()
        val results = moves.map { result(state, it) }
        results.forEachIndexed { index, own ->
            val better = (own - results[usual]).toDouble()
            sums[index] += better
            squares[index] += better * better
        }
    }
    return FloatArray(moves.size) { index ->
        val average = sums[index] / deals
        (average - sqrt((squares[index] / deals - average * average).coerceAtLeast(0.0) / deals)).toFloat()
    }
}
