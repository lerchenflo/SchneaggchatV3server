package com.lerchenflo.schneaggchatv3server.games.live.racer

import kotlin.math.abs
import kotlin.math.roundToInt

// Only on the server: the phones are told the health that is left.

/** Enough for every car. */
const val DEADLY = 1_000

fun damageOf(kind: HitKind, strength: Double): Int = when (kind) {
    HitKind.HEAD_ON -> if (isDeadly(kind, strength)) DEADLY else between(50, 80, strength / DEADLY_FROM)
    HitKind.REAR -> between(4, 34, strength)
    HitKind.RAIL -> between(1, 8, strength)
    HitKind.SCRAPE -> between(1, 5, strength)
}

/** To the car that is pushed. One that can hardly be felt costs nothing. */
fun damageOf(ram: Ram): Int {
    val push = abs(ram.pushedSideways) + ram.pushedForward
    return if (push < RAM_LEAST) 0 else between(3, 12, ((push - RAM_LEAST) / (RAM_MOST - RAM_LEAST)).coerceAtMost(1.0))
}

/** To the one who rams. */
fun ownDamageOf(ram: Ram): Int = (damageOf(ram) / 3.0).roundToInt()

private fun between(least: Int, most: Int, share: Double): Int = (least + (most - least) * share).roundToInt()
