package com.lerchenflo.schneaggchatv3server.games.live.walk

/** The middle of a snail in tiles; whole numbers are the middle of a tile. */
data class Spot(val x: Double, val y: Double)

/** Where one can walk. */
interface Ways {
    /** The points to walk to one after the other, straight in between, the last one is [to]. Null: no direct way. */
    fun between(from: Spot, to: Spot): List<Spot>?

    /** In tiles, straight. */
    fun distance(from: Spot, to: Spot): Double
}

/**
 * Walks along the points an app reports. The app is not trusted: walking costs time from [spareMillis], which only
 * grows with the clock, so nobody gets faster, and at most [CATCH_UP] times the usual way is done at once, so
 * nobody passes anything unseen.
 */
class Walker(start: Spot, private val ways: Ways) {
    var spot = start
        private set
    private val waiting = ArrayDeque<Spot>()

    /** Where it is as soon as it has walked everything. */
    val goal: Spot get() = waiting.lastOrNull() ?: spot
    private var spareMillis = 0L

    /** Where it was at which time, the newest last. */
    private val history = ArrayDeque<Pair<Long, Spot>>()

    /** There at once, everything reported before is forgotten. */
    fun placeAt(place: Spot) {
        spot = place
        stop()
        spareMillis = 0
        history.clear()
    }

    /** Stays where it is, what is still to walk is forgotten. */
    fun stop() = waiting.clear()

    /** False: there is no way, or it is too far behind. Then nothing is left to walk. */
    fun goTo(target: Spot, millisPerTile: Long): Boolean {
        val way = ways.between(goal, target)
        if (way != null) waiting += way
        val isPossible = way != null && millisLeft(millisPerTile) <= MAX_BEHIND_MILLIS
        if (!isPossible) stop()
        return isPossible
    }

    /** For everything it still has to walk. */
    fun millisLeft(millisPerTile: Long): Double {
        var from = spot
        return waiting.sumOf { to -> ways.distance(from, to).also { from = to } } * millisPerTile
    }

    /** The next [millis], which end at [time]. [canCatchUp]: faster while it is behind. */
    fun walk(time: Long, millis: Long, millisPerTile: Long, canCatchUp: Boolean) {
        spareMillis += millis
        val affordable = minOf(spareMillis, if (canCatchUp) millis * CATCH_UP else millis).toDouble()
        var left = affordable
        while (left > 0 && waiting.isNotEmpty()) {
            val target = waiting.first()
            val cost = ways.distance(spot, target) * millisPerTile
            if (cost <= left) {
                spot = waiting.removeFirst()
                left -= cost
            } else {
                val part = left / cost
                spot = Spot(spot.x + (target.x - spot.x) * part, spot.y + (target.y - spot.y) * part)
                left = 0.0
            }
        }
        spareMillis = (spareMillis - (affordable - left).toLong()).coerceAtMost(MAX_SAVED_MILLIS)
        remember(time)
    }

    /** Where the other apps show it at [time]. */
    fun shownSpot(time: Long): Spot = (history.lastOrNull { it.first <= time - SHOWN_LATE_MILLIS } ?: history.firstOrNull())?.second ?: spot

    private fun remember(time: Long) {
        history.addLast(time to spot)
        while (history.size > 1 && history[1].first <= time - SHOWN_LATE_MILLIS) history.removeFirst()
    }

    companion object {
        /** So long a connection may hang without the snail being put back. */
        const val MAX_SAVED_MILLIS = 1_000L

        /** A little more, because new points come together with those that hung. */
        const val MAX_BEHIND_MILLIS = 1_200L
        const val CATCH_UP = 2L

        /** The apps play the others back this much later, to move them smoothly. */
        const val SHOWN_LATE_MILLIS = 150L
    }
}
