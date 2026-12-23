package com.lerchenflo.schneaggchatv3server.games.live.engine

/** Whether a player is there, for games that go on early when nobody has anything left to do. */
class Presence {
    /** Null while connected. */
    var goneSince: Long? = null
        private set
    private var hasLeft = false

    fun lost(now: Long) {
        if (goneSince == null) goneSince = now
    }

    fun left(now: Long) {
        lost(now)
        hasLeft = true
    }

    fun back() {
        goneSince = null
        hasLeft = false
    }

    /** A short connection loss doesn't cost anybody the round. Nobody waits for a player who left on purpose. */
    fun isAwaited(now: Long): Boolean = goneSince.let { it == null || !hasLeft && now - it < SHORT_LOSS_MS }

    companion object {
        const val SHORT_LOSS_MS = 10_000L
    }
}
