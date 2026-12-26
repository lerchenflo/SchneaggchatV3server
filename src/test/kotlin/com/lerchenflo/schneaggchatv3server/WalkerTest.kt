package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import com.lerchenflo.schneaggchatv3server.games.live.walk.Walker
import com.lerchenflo.schneaggchatv3server.games.live.walk.Ways
import org.junit.jupiter.api.Test
import kotlin.math.hypot
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WalkerTest {

    /** Open land up to a wall at x = 100. */
    private object Field : Ways {
        override fun between(from: Spot, to: Spot): List<Spot>? = listOf(to).takeIf { to.x < 100 }
        override fun distance(from: Spot, to: Spot): Double = hypot(to.x - from.x, to.y - from.y)
    }

    private val walker = Walker(Spot(0.0, 0.0), Field)
    private var time = 1_000_000L

    private fun tick(times: Int = 1, canCatchUp: Boolean = true) = repeat(times) {
        time += TICK
        walker.walk(time, TICK, MILLIS_PER_TILE, canCatchUp)
    }

    private fun report(x: Double, y: Double = 0.0) = walker.goTo(Spot(x, y), MILLIS_PER_TILE)

    @Test
    fun `reports in time are followed without delay`() {
        repeat(100) { index ->
            assertTrue(report((index + 1) * 0.25))
            tick()
            assertEquals((index + 1) * 0.25, walker.spot.x, 0.001)
        }
    }

    @Test
    fun `an app that walks too fast is left behind and put back`() {
        var reported = 0.0
        var ticks = 0
        while (report(reported + 0.5)) {
            reported += 0.5
            tick()
            ticks++
        }
        assertTrue(ticks in 20..30, "$ticks ticks at double speed")
        assertTrue(walker.spot.x <= (ticks * TICK + Walker.MAX_SAVED_MILLIS) / MILLIS_PER_TILE.toDouble())
        val refusedAt = walker.spot
        tick(5)
        assertEquals(refusedAt, walker.spot, "nothing is left to walk")
    }

    @Test
    fun `after a second of silence everything is walked at double speed`() {
        tick(20)
        repeat(20) { assertTrue(report((it + 1) * 0.25)) }
        tick()
        assertEquals(0.5, walker.spot.x, 0.001)
        tick(9)
        assertEquals(5.0, walker.spot.x, 0.001)
    }

    @Test
    fun `saved time does not grow beyond a second`() {
        tick(200)
        assertFalse(report(6.5))
        assertTrue(report(5.0))
        tick(10)
        assertTrue(report(10.0))
        tick(10)
        assertEquals(10.0, walker.spot.x, 0.001, "one second saved, one second passed")
        assertTrue(report(15.0))
        tick(10)
        assertEquals(12.5, walker.spot.x, 0.001, "nothing saved is left")
    }

    @Test
    fun `a point without a way is refused, the snail stays`() {
        tick(20)
        assertTrue(report(1.0))
        assertFalse(report(100.0))
        tick(5)
        assertEquals(Spot(0.0, 0.0), walker.spot)
    }

    @Test
    fun `corners are walked, not cut`() {
        tick(20)
        report(0.5)
        report(0.5, 0.5)
        tick()
        assertEquals(Spot(0.5, 0.0), walker.spot)
        tick()
        assertEquals(Spot(0.5, 0.5), walker.spot)
    }

    @Test
    fun `the computer never catches up`() {
        tick(20)
        report(4.0)
        tick(8, canCatchUp = false)
        assertEquals(2.0, walker.spot.x, 0.001)
        assertEquals(400.0, walker.millisLeft(MILLIS_PER_TILE), 0.001)
    }

    @Test
    fun `the others see it 150 ms late, but at once after it was placed`() {
        repeat(10) {
            report((it + 1) * 0.25)
            tick()
        }
        assertEquals(1.75, walker.shownSpot(time).x, 0.001)
        walker.placeAt(Spot(50.0, 3.0))
        assertEquals(Spot(50.0, 3.0), walker.shownSpot(time))
        tick()
        assertEquals(Spot(50.0, 3.0), walker.shownSpot(time))
    }

    private companion object {
        const val TICK = 50L
        const val MILLIS_PER_TILE = 200L
    }
}
