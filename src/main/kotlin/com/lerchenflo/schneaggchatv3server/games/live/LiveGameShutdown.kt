package com.lerchenflo.schneaggchatv3server.games.live

import org.springframework.context.SmartLifecycle
import org.springframework.stereotype.Component

/**
 * Closes the game sockets with a code before the web server stops: it stops its connectors first, and the apps would only see a dropped
 * line. The default phase is the highest one, so this stops before everything else.
 */
@Component
class LiveGameShutdown(private val connections: LiveConnections) : SmartLifecycle {

    @Volatile private var hasStarted = false

    override fun start() {
        hasStarted = true
    }

    override fun stop() {
        hasStarted = false
        connections.stop(LONGEST_WAIT_MS)
    }

    override fun isRunning(): Boolean = hasStarted

    private companion object {
        const val LONGEST_WAIT_MS = 2_000L
    }
}
