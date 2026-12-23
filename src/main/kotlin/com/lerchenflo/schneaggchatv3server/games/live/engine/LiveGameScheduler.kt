package com.lerchenflo.schneaggchatv3server.games.live.engine

import com.lerchenflo.schneaggchatv3server.util.AppLogger
import jakarta.annotation.PreDestroy
import org.springframework.stereotype.Component
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Own threads for match ticks and lobby timers: a slow job of the server can't make a match stutter. */
@Component
class LiveGameScheduler {

    private val ticks = ScheduledThreadPoolExecutor(2) { Thread(it, "live-games").apply { isDaemon = true } }
        .apply { removeOnCancelPolicy = true }

    /** For work that waits: socket writes, database and photo lookups. */
    val background: ExecutorService = Executors.newVirtualThreadPerTaskExecutor()

    fun every(millis: Long, action: () -> Unit): ScheduledFuture<*> = ticks.scheduleAtFixedRate({
        try {
            action()
        } catch (e: Exception) {
            // An exception that gets out would silently end the repetition
            AppLogger.error("A live game timer failed", tag = "live_timer_failed", error = e)
        }
    }, millis, millis, TimeUnit.MILLISECONDS)

    @PreDestroy
    fun stop() {
        ticks.shutdownNow()
        background.shutdownNow()
    }
}
