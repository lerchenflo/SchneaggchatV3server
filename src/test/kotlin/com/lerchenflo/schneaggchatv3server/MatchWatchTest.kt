package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameScheduler
import com.lerchenflo.schneaggchatv3server.games.live.engine.MatchWatch
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch

class MatchWatchTest {
    private val watch = MatchWatch("RACER_LIVE", playerCount = 8, tickMillis = 50)

    @BeforeEach
    fun listen() = mockkObject(AppLogger)

    @AfterEach
    fun stopListening() = unmockkObject(AppLogger)

    private fun warned(count: Int, tag: String, text: String = "") = verify(exactly = count) { AppLogger.warn(match { text in it }, any(), tag, any()) }

    /** [lateBy] in milliseconds, by the number of the tick. */
    private fun tick(numbers: IntRange, lateBy: (Int) -> Long) = numbers.forEach { number ->
        val beganAt = (number * 50L + lateBy(number)) * 1_000_000
        watch.ticked(beganAt, beganAt + 2_000_000)
    }

    @Test
    fun `ticks in time are not in the log`() {
        tick(0..1_300) { it % 40L }
        warned(0, "live_ticks_late")
    }

    @Test
    fun `a match that falls behind is in the log every half a minute, and the rest at its end`() {
        tick(0..1_300) { if (it < 10) 0 else it * 2L }
        warned(2, "live_ticks_late", "RACER_LIVE with 8 players does not keep up")
        watch.tell()
        warned(3, "live_ticks_late")
        watch.tell()
        warned(3, "live_ticks_late")
    }

    @Test
    fun `many refused messages are in the log, a few are not`() {
        repeat(MatchWatch.MANY_REFUSALS - 1) { watch.refused("BAD_DRIVE") }
        watch.tell()
        warned(0, "live_many_refusals")
        repeat(MatchWatch.MANY_REFUSALS) { watch.refused("BAD_DRIVE") }
        watch.tell()
        warned(1, "live_many_refusals", "BAD_DRIVE 50x")
    }

    @Test
    fun `a timer that hangs is in the log once, with the place where it hangs`() {
        val scheduler = LiveGameScheduler()
        val isOver = CountDownLatch(1)
        try {
            scheduler.every(10) { isOver.await() }
            verify(timeout = 2 * LiveGameScheduler.STUCK_MS + 4_000, exactly = 1) {
                AppLogger.error(any(), any(), "live_timer_stuck", match { error -> error.stackTrace.any { MatchWatchTest::class.java.name in it.className } })
            }
        } finally {
            isOver.countDown()
            scheduler.stop()
        }
    }
}
