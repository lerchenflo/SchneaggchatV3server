package com.lerchenflo.schneaggchatv3server.games.live

/** Token bucket for one connection's inbound frames. Only the socket's own thread uses it. */
class FrameRateLimit(startedAt: Long) {

    enum class Verdict { OK, DROP, DROP_AND_TELL, CLOSE }

    private var tokens = LiveLimits.FRAME_BURST.toDouble()
    private var refilledAt = startedAt
    private var toldAt: Long? = null
    private var floodSince: Long? = null
    private var lastDropAt = 0L

    fun check(now: Long): Verdict {
        tokens = (tokens + (now - refilledAt) * LiveLimits.FRAMES_PER_SECOND / 1000.0).coerceAtMost(LiveLimits.FRAME_BURST.toDouble())
        refilledAt = now
        if (tokens >= 1) {
            tokens -= 1
            return Verdict.OK
        }
        val since = floodSince?.takeIf { now - lastDropAt < CALM_MS } ?: now
        floodSince = since
        lastDropAt = now
        if (now - since >= LiveLimits.MAX_FLOOD_MS) return Verdict.CLOSE
        if (toldAt?.let { now - it < TELL_INTERVAL_MS } == true) return Verdict.DROP
        toldAt = now
        return Verdict.DROP_AND_TELL
    }

    /** A lobby frame costs more than a game frame: the whole lobby state goes to every member after it. */
    fun chargeLobbyFrame() {
        tokens -= LiveLimits.LOBBY_FRAME_COST - 1
    }

    private companion object {
        const val TELL_INTERVAL_MS = 1_000L

        /** Without a dropped frame for this long the flood is over. */
        const val CALM_MS = 1_000L
    }
}
