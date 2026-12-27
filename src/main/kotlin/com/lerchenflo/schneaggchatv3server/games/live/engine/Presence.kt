package com.lerchenflo.schneaggchatv3server.games.live.engine

/** Whether a player is there, and how long the others wait when not. The same for every game. */
class Presence {
    /** Null while connected. */
    var goneSince: Long? = null
        private set

    /** On purpose, and not back yet. */
    var hasLeft = false
        private set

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

    /** Away for so long that the match goes on without them. */
    fun isGoneForGood(now: Long): Boolean = goneSince.let { it != null && now - it >= COME_BACK_MS }

    companion object {
        const val SHORT_LOSS_MS = 10_000L
        const val COME_BACK_MS = 30_000L
    }
}
