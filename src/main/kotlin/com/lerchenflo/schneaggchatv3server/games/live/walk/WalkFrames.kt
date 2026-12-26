package com.lerchenflo.schneaggchatv3server.games.live.walk

import kotlin.math.roundToInt

/** Only to the owner: the server has the snail there, it may walk from [at] on. Moves with an older [number] don't count. */
data class PutFrame(val number: Int, val x: Double, val y: Double, val at: Long) {
    val t = "put"
}

/** Everybody who has moved, where they were at [at]. Whoever is missing stands still. */
data class PositionsFrame(val at: Long, val snails: List<SnailAt>) {
    val t = "positions"
}

data class SnailAt(val id: Int, val x: Double, val y: Double)

/** For the apps, more decimals would only make the frames longer. */
fun Spot.rounded() = Spot((x * 100).roundToInt() / 100.0, (y * 100).roundToInt() / 100.0)

fun Spot.ofSnail(id: Int): SnailAt = rounded().let { SnailAt(id, it.x, it.y) }
