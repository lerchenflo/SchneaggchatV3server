package com.lerchenflo.schneaggchatv3server.games.live.engine

import com.lerchenflo.schneaggchatv3server.util.AppLogger
import jakarta.annotation.PreDestroy
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap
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

    private class Running(val since: Long) {
        @Volatile
        var isTold = false
    }

    /** What the threads do right now. */
    private val running = ConcurrentHashMap<Thread, Running>()

    /** On its own thread: when the others hang, nobody else could tell. Begins with the first timer. */
    private val watch = lazy {
        Executors.newSingleThreadScheduledExecutor { Thread(it, "live-games-watch").apply { isDaemon = true } }
            .apply { scheduleWithFixedDelay(::tellIfStuck, WATCH_EVERY_MS, WATCH_EVERY_MS, TimeUnit.MILLISECONDS) }
    }

    fun every(millis: Long, action: () -> Unit): ScheduledFuture<*> = watch.value.let { ticks }.scheduleAtFixedRate({
        running[Thread.currentThread()] = Running(System.nanoTime())
        try {
            action()
        } catch (e: Exception) {
            // An exception that gets out would silently end the repetition
            AppLogger.error("A live game timer failed", tag = "live_timer_failed", error = e)
        } catch (e: Error) {
            // As above, and nobody would ever hear of it
            AppLogger.error("A live game timer failed and is over", tag = "live_timer_failed", error = e)
            throw e
        } finally {
            running -= Thread.currentThread()
        }
    }, millis, millis, TimeUnit.MILLISECONDS)

    /** With the place in the code where it hangs. Once for each. */
    private fun tellIfStuck() {
        for ((thread, work) in running) {
            val millis = (System.nanoTime() - work.since) / 1_000_000
            if (millis < STUCK_MS || work.isTold) continue
            work.isTold = true
            val place = Throwable("Here it is now").apply { stackTrace = thread.stackTrace }
            AppLogger.error("A live game timer has been running for $millis ms, ${ticks.queue.size} others may have to wait. ${MatchWatch.machine()}", tag = "live_timer_stuck", error = place)
        }
    }

    @PreDestroy
    fun stop() {
        if (watch.isInitialized()) watch.value.shutdownNow()
        ticks.shutdownNow()
        background.shutdownNow()
    }

    companion object {
        const val STUCK_MS = 3_000L
        private const val WATCH_EVERY_MS = 1_000L
    }
}
