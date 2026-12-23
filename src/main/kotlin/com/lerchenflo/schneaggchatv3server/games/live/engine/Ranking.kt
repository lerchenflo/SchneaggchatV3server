package com.lerchenflo.schneaggchatv3server.games.live.engine

/** Best first after [order], with places from 1. Who is equal in everything shares a place, the next one comes after all of them. */
fun <P, S> Collection<P>.ranked(order: Comparator<P>, standing: (player: P, place: Int) -> S): List<S> =
    sortedWith(order).map { player -> standing(player, 1 + count { order.compare(it, player) < 0 }) }
