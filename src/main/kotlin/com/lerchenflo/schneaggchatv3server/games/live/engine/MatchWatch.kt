package com.lerchenflo.schneaggchatv3server.games.live.engine

import com.lerchenflo.schneaggchatv3server.util.AppLogger
import java.lang.management.ManagementFactory

/**
 * Notices when a match cannot keep up, or when app and server do not agree, and writes one line about it for every [WINDOW_MS].
 * Times in nanoseconds of the clock that only goes forward.
 */
class MatchWatch(private val gameId: String, private val playerCount: Int, private val tickMillis: Long) {
    private var firstTickAt: Long? = null
    private var tickCount = 0L

    private var windowFrom: Long? = null
    private var ticks = 0
    private var late = 0
    private var mostLate = 0L
    private var longest = 0L
    private var total = 0L
    private val refusals = HashMap<String, Int>()

    /** Ticks are planned at fixed times, so one that begins late had to wait for others. */
    fun ticked(beganAt: Long, endedAt: Long) {
        val first = firstTickAt ?: beganAt.also { firstTickAt = it }
        val lateBy = (beganAt - first) / 1_000_000 - tickCount++ * tickMillis
        ticks++
        if (lateBy >= LATE_MS) late++
        mostLate = maxOf(mostLate, lateBy)
        longest = maxOf(longest, endedAt - beganAt)
        total += endedAt - beganAt
        val from = windowFrom ?: beganAt.also { windowFrom = it }
        if (endedAt - from >= WINDOW_MS * 1_000_000) tell()
    }

    fun refused(code: String) {
        refusals.merge(code, 1, Int::plus)
    }

    /** Also at the end of a match, or its last seconds would be missing. */
    fun tell() {
        if (late > 0) {
            val average = total / 1e6 / ticks
            AppLogger.warn(
                "A match of $gameId with $playerCount players does not keep up: $late of $ticks ticks began more than $LATE_MS ms late, up to $mostLate ms. " +
                    "A tick took %.1f ms on average, %.1f ms at most. ${machine()}".format(average, longest / 1e6),
                tag = "live_ticks_late",
            )
        }
        if (refusals.values.sum() >= MANY_REFUSALS) {
            AppLogger.warn("A match of $gameId refused many messages of the apps: ${refusals.entries.sortedByDescending { it.value }.joinToString { "${it.key} ${it.value}x" }}", tag = "live_many_refusals")
        }
        windowFrom = null
        ticks = 0
        late = 0
        mostLate = 0
        longest = 0
        total = 0
        refusals.clear()
    }

    companion object {
        const val WINDOW_MS = 30_000L

        /** Two ticks of the fastest games: the players see it from there on. */
        const val LATE_MS = 100L

        /** Now and then a move is refused in every game. */
        const val MANY_REFUSALS = 50

        fun machine(): String {
            val system = ManagementFactory.getOperatingSystemMXBean()
            val runtime = Runtime.getRuntime()
            return "Load %.1f on ${system.availableProcessors} cores, memory ${(runtime.totalMemory() - runtime.freeMemory()) / MEGABYTE} of ${runtime.maxMemory() / MEGABYTE} MB".format(system.systemLoadAverage)
        }

        private const val MEGABYTE = 1024 * 1024
    }
}
