package com.lerchenflo.schneaggchatv3server.games.live.engine

/** Best first after [order], with places from 1. Who is equal in everything shares a place, the next one comes after all of them. */
fun <P, S> Collection<P>.ranked(order: Comparator<P>, standing: (player: P, place: Int) -> S): List<S> =
    sortedWith(order).map { player -> standing(player, 1 + count { order.compare(it, player) < 0 }) }

/**
 * How long everybody lasted, for sorting: higher is longer, and whoever is still in has the highest number.
 * Those who went out within [window] milliseconds after the first of them are equal.
 */
fun <P> Collection<P>.outOrder(window: Long, outAt: (P) -> Long?): Map<P, Int> {
    var number = 0
    var firstAt = Long.MIN_VALUE
    val (stillIn, out) = partition { outAt(it) == null }
    val order = out.map { it to checkNotNull(outAt(it)) }.sortedBy { it.second }.associate { (player, at) ->
        if (number == 0 || at - firstAt > window) {
            number++
            firstAt = at
        }
        player to number
    }
    return order + stillIn.associateWith { number + 1 }
}
