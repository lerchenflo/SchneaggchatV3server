package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.IoMap
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.IoRegion
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.MapPoint
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.RegionType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.Ring
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.SliceGeometry
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.TileType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Movement
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.Pose
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim.ReportedPath
import org.junit.jupiter.api.Test
import kotlin.math.floor
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The server's snail follows the positions of its app, but never further than the rules allow. */
class SchneaggIoReportedPathTest {

    private val geometry = SliceGeometry(radius = 60.0, sliceCount = 2)
    private val start = Pose(geometry.middle.x - 20, geometry.middle.y, 0.0)

    private fun map(isRock: (column: Int, row: Int) -> Boolean = { _, _ -> false }): IoMap {
        val tiles = (0 until geometry.tileCount).map {
            when {
                geometry.middle.distanceTo(geometry.tileMiddle(it)) > geometry.radius -> TileType.VOID
                isRock(it % geometry.size, it / geometry.size) -> TileType.WATER
                else -> TileType.GRASS
            }
        }
        return IoMap(geometry, 1.0, listOf(IoRegion(0, RegionType.HOME, Ring.OUTER, slice = 0, tiles.count { !it.blocks })), tiles, IntArray(geometry.tileCount))
    }

    private class Report(val arrivesAt: Long, val angle: Double, val point: MapPoint)

    /** An app that drives by itself and tells the server about it, and the server's snail. */
    private inner class Race(
        val map: IoMap = map(),
        val delay: () -> Long = { 60 },
        val appSpeed: Double = IoTuning.SPEED,
        val angleAt: (Long) -> Double = { 0.0 },
        val isSilentAt: (Long) -> Boolean = { false },
    ) {
        private val path = ReportedPath()
        private val reports = ArrayDeque<Report>()
        val driven = mutableListOf<MapPoint>()
        val serverPoses = mutableListOf(start)
        val entered = mutableListOf<Int>()
        private var app = start
        private var angle = start.angle

        fun run(millis: Long): Race {
            for (time in 1..millis) {
                if (time % FRAME == 0L) {
                    app = Movement.step(map, app, angleAt(time), FRAME, appSpeed).pose
                    driven += app.point
                }
                if (time % 50 == 0L && !isSilentAt(time)) reports += Report(maxOf(time + delay(), reports.lastOrNull()?.arrivesAt ?: 0), angleAt(time), app.point)
                while (reports.firstOrNull()?.let { it.arrivesAt <= time } == true) {
                    val report = reports.removeFirst()
                    angle = report.angle
                    path.report(serverPoses.last(), report.point)
                }
                if (time % IoTuning.TICK_MILLIS == 0L) {
                    val step = path.step(map, serverPoses.last(), angle, IoTuning.TICK_MILLIS, IoTuning.SPEED)
                    serverPoses += step.pose
                    entered += step.entered
                }
            }
            return this
        }

        fun serverDistance() = serverPoses.zipWithNext { a, b -> a.point.distanceTo(b.point) }.sum()

        fun awayFromApp(pose: Pose) = driven.minOf { it.distanceTo(pose.point) }
    }

    private fun curves(time: Long) = 2.5 * sin(time / 400.0)

    @Test
    fun `the server drives the curves the player saw, with a slow and uneven line`() {
        val random = Random(4)
        val race = Race(delay = { random.nextLong(40, 180) }, angleAt = ::curves).run(8_000)

        val afterJoining = race.serverPoses.drop(20)
        assertTrue(afterJoining.maxOf(race::awayFromApp) < 0.1, "${afterJoining.maxOf(race::awayFromApp)}")
        assertTrue(race.serverPoses.last().point.distanceTo(race.driven.last()) < 2)
    }

    @Test
    fun `an app that drives too fast gains nothing`() {
        val race = Race(appSpeed = IoTuning.SPEED * 1.6).run(6_000)
        assertTrue(race.serverDistance() <= IoTuning.SPEED * 6.0 + 1e-6, "${race.serverDistance()}")
    }

    @Test
    fun `an app that stands still or goes silent is driven on`() {
        val standing = Race(appSpeed = 0.0).run(6_000)
        assertTrue(standing.serverDistance() > IoTuning.SPEED * 6.0 * 0.75, "${standing.serverDistance()}")

        val silent = Race(isSilentAt = { it > 1_000 }).run(6_000)
        assertTrue(silent.serverDistance() > IoTuning.SPEED * 5.0, "${silent.serverDistance()}")
    }

    @Test
    fun `after a gap in the line it finds back to the path of the app`() {
        listOf(300, 600, 1_200).forEach { gap ->
            val race = Race(angleAt = { if (it < 4_000) 0.0 else 0.6 }, isSilentAt = { it in 2_000..2_000 + gap }).run(6_000)
            assertTrue(race.serverPoses.takeLast(20).maxOf(race::awayFromApp) < 0.1, "$gap ms")
            assertTrue(race.serverPoses.last().point.distanceTo(race.driven.last()) < 1.5, "$gap ms")
        }
    }

    @Test
    fun `no jumps - every tile on the way is entered and rocks stay closed`() {
        val rock = { column: Int, row: Int -> column % 7 == 3 && row % 5 in 0..2 }
        val map = map(rock)
        val race = Race(map, angleAt = ::curves).run(8_000)
        val tiles = race.serverPoses.map { floor(it.y).toInt() * geometry.size + floor(it.x).toInt() }
        assertTrue(tiles.none(map::isBlocking) && race.entered.none(map::isBlocking))
        assertEquals(emptySet(), tiles.distinct().drop(1).toSet() - race.entered.toSet())
        assertTrue(race.serverPoses.zipWithNext { a, b -> a.point.distanceTo(b.point) }.max() <= IoTuning.SPEED * 0.066 * 3 + 1e-6)

        val path = ReportedPath()
        path.report(start, MapPoint(start.x + 30, start.y))
        path.report(start, MapPoint(1e300, -1e300))
        val step = path.step(map(), start, 0.0, IoTuning.TICK_MILLIS, IoTuning.SPEED)
        assertTrue(step.pose.x - start.x < 1)
        assertFalse(step.pose.x.isNaN())
    }

    private companion object {
        const val FRAME = 10L
    }
}
