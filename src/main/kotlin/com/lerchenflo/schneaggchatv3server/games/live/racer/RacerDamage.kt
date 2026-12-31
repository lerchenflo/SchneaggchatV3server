package com.lerchenflo.schneaggchatv3server.games.live.racer

import kotlin.math.abs
import kotlin.math.roundToInt

// Only on the server: the phones are told the health that is left.

/** Enough for every car. */
const val DEADLY = 1_000

fun damageOf(kind: HitKind, strength: Double, impact: CrashImpact): Int =
    if (isDeadly(kind, strength, impact)) DEADLY else (hardDamageOf(kind, strength) * impact.damageShare).roundToInt()

private fun hardDamageOf(kind: HitKind, strength: Double): Int = when (kind) {
    HitKind.HEAD_ON -> between(8, 110, strength)
    HitKind.REAR -> between(4, 34, strength)
    HitKind.RAIL -> between(1, 8, strength)
    HitKind.SCRAPE -> between(1, 5, strength)
    HitKind.TREE -> between(8, 40, strength)
    HitKind.LOG -> between(3, 12, strength)
    HitKind.HAY -> 0
}

/**
 * By how fast the car went [into] the rail: along it nearly nothing, but whoever doesn't brake for a hairpin doesn't get far.
 * Keywords: rail, damage, health, wall, speed, hairpin, points
 */
fun railDamageOf(into: Double, impact: CrashImpact): Int {
    val points = if (into < SIDEWAYS_HARDEST) between(1, 8, into / SIDEWAYS_HARDEST) else between(8, 100, ((into - SIDEWAYS_HARDEST) / (RAIL_HARDEST - SIDEWAYS_HARDEST)).coerceAtMost(1.0))
    return (points * impact.damageShare).roundToInt()
}

private const val RAIL_HARDEST = 45.0

/** To the car that is pushed, more in the emergency lane of a jam. One that can hardly be felt costs nothing. */
fun damageOf(ram: Ram, isInJam: Boolean, impact: CrashImpact): Int {
    val push = abs(ram.pushedSideways) + ram.pushedForward
    return if (push < RAM_LEAST) 0 else (between(3, 12, ((push - RAM_LEAST) / (RAM_MOST - RAM_LEAST)).coerceAtMost(1.0)) * impact.damageShare * if (isInJam) IN_JAM else 1.0).roundToInt()
}

/** To the one who rams. */
fun ownDamageOf(ram: Ram, impact: CrashImpact): Int = (damageOf(ram, isInJam = false, impact) / 3.0).roundToInt()

/**
 * In the points of the car, what a fall off a shortcut costs. With a HARD [impact] it is the end.
 * Keywords: fall, bridge, slope, shortcut, damage, health, deadly
 */
fun fallDamageOf(impact: CrashImpact): Int = if (impact == CrashImpact.HARD) DEADLY else (FALL_DAMAGE * impact.damageShare).roundToInt()

private const val FALL_DAMAGE = 30
private const val IN_JAM = 1.5

private fun between(least: Int, most: Int, share: Double): Int = (least + (most - least) * share).roundToInt()
