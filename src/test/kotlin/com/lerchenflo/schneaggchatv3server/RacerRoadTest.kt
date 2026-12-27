package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.racer.CARS
import com.lerchenflo.schneaggchatv3server.games.live.racer.outwardsIn
import com.lerchenflo.schneaggchatv3server.games.live.racer.sidewaysFor
import com.lerchenflo.schneaggchatv3server.games.live.racer.HIGHEST_PACE
import com.lerchenflo.schneaggchatv3server.games.live.racer.RacerRoad
import com.lerchenflo.schneaggchatv3server.games.live.racer.RoadCurves
import com.lerchenflo.schneaggchatv3server.games.live.racer.TightBend
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RacerRoadTest {

    private companion object {
        const val SEEDS = 300
        const val FINISH = 5_000.0

        /** Every 300 m. */
        val HEIGHTS = listOf(0, 0, -4, -27, -29, -29, -29, -29, -29, -29, -29, -29, -29, -27, -1, 2, 0)
    }

    private val curvy = listOf(RoadCurves.NORMAL, RoadCurves.STRONG)

    private fun roads(curves: RoadCurves, finish: Double? = FINISH) = (1L..SEEDS).map { RacerRoad(it * 7_919, curves, finish) }
    private fun everyMeter(to: Int = 5_400) = (-60..to).map { it.toDouble() }

    private fun tightBends(road: RacerRoad, to: Double = FINISH): List<TightBend> =
        generateSequence(road.nextTightBend(0.0, to)) { road.nextTightBend(it.to, to - it.to) }.toList()

    @Test
    fun `without curves the road is straight and flat`() {
        for (road in roads(RoadCurves.NONE).take(20)) for (place in everyMeter()) {
            assertEquals(0.0, abs(road.bendAt(place)) + abs(road.heightAt(place)) + abs(road.slopeAt(place)))
        }
    }

    @Test
    fun `the same seed is the same road, wherever somebody looks first`() {
        val places = everyMeter()
        fun look(road: RacerRoad, order: List<Double>) = order.associateWith { Triple(road.bendAt(it), road.heightAt(it), road.slopeAt(it)) }
        assertEquals(look(RacerRoad(42, RoadCurves.STRONG, null), places), look(RacerRoad(42, RoadCurves.STRONG, null), places.reversed()))
        val other = RacerRoad(43, RoadCurves.STRONG, null)
        assertTrue(places.any { other.bendAt(it) != RacerRoad(42, RoadCurves.STRONG, null).bendAt(it) })
    }

    /** Whatever changes these numbers gives old and new versions a different road. */
    @Test
    fun `one road as an example`() {
        val road = RacerRoad(42, RoadCurves.NORMAL, FINISH)
        assertEquals("1440-1760 left 180, 1760-2195 right 180, 2195-2495 left 180, 2495-2930 right 180, 2930-3250 left 180, 3728-3958 right 213", tightBends(road).joinToString { "${it.from.toInt()}-${it.to.toInt()} ${if (it.side == 1) "right" else "left"} ${it.radius}" })
        assertEquals(HEIGHTS, (0..5_000 step 300).map { road.heightAt(it.toDouble()).toInt() })
    }

    @Test
    fun `it bends and rises evenly, also from one piece to the next`() {
        for (curves in curvy) for (road in roads(curves, finish = null)) for (place in 0 until 8_000) {
            val at = place.toDouble()
            // Within a meter at most the steepest part of the way into the tightest bend
            assertTrue(abs(road.bendAt(at + 1) - road.bendAt(at)) <= 1.51 / 70 / minOf(curves.tightest, 180), "$curves at $place")
            assertEquals(road.slopeAt(at + 0.5), road.heightAt(at + 1) - road.heightAt(at), 1e-4, "$curves at $place")
        }
    }

    @Test
    fun `the start and the finish are straight, and the start is flat`() {
        for (curves in curvy) for (road in roads(curves)) {
            for (place in -60..300) assertEquals(0.0, abs(road.bendAt(place.toDouble())) + abs(road.heightAt(place.toDouble())))
            for (place in 4_800..5_600) assertEquals(0.0, road.bendAt(place.toDouble()))
        }
    }

    @Test
    fun `the wheel is enough for every car at the highest pace, and at full speed in every bend that is not called tight`() {
        for (curves in curvy) for (road in roads(curves)) {
            val tight = tightBends(road)
            for (place in everyMeter()) {
                val bend = road.bendAt(place)
                for (car in CARS) {
                    if (tight.none { it.isSharp && place in it.from..it.to }) assertTrue(abs(outwardsIn(bend, HIGHEST_PACE)) < sidewaysFor(0.9, HIGHEST_PACE, car), "$curves at $place")
                    if (tight.none { place in it.from..it.to }) assertTrue(abs(outwardsIn(bend, car.topSpeed)) < sidewaysFor(0.7, car.topSpeed, car), "$curves at $place")
                }
            }
        }
    }

    @Test
    fun `sharp bends are only in a race with a finish and strong curves, with room to brake before them`() {
        for (road in roads(RoadCurves.NORMAL) + roads(RoadCurves.STRONG, finish = null)) assertTrue(tightBends(road).none { it.isSharp })
        val roads = roads(RoadCurves.STRONG)
        val sharp = roads.map { road -> tightBends(road).filter { it.isSharp } }
        println("RACER sharp bends: ${sharp.map { it.size }.average()} a race (none in ${sharp.count { it.isEmpty() }} of $SEEDS)")
        for ((road, bends) in roads zip sharp) for (bend in bends) {
            assertTrue(bend.radius in 55..80)
            for (car in CARS) assertTrue(abs(outwardsIn(1.0 / bend.radius, 90 / 3.6)) < sidewaysFor(1.0, 90 / 3.6, car), "90 km/h is slow enough")
            for (before in 1..100) assertTrue(abs(road.bendAt(bend.from - before)) < 1 / 100.0, "no other sharp one right before ${bend.from}")
        }
        assertTrue(roads.all { road -> everyMeter().runningFold(0.0) { turned, place -> turned + road.bendAt(place) }.all { abs(it) < 1.76 } })
    }

    @Test
    fun `it never turns far away from the direction at the start, and hills begin softly`() {
        for (curves in curvy) for (road in roads(curves, finish = null)) {
            val directions = everyMeter(40_500).runningFold(0.0) { turned, place -> turned + road.bendAt(place) }
            assertTrue(directions.all { abs(it) < 1.76 }, "$curves ${directions.maxOf { abs(it) }}")
            assertTrue(everyMeter(40_500).all { abs(road.slopeAt(it + 1) - road.slopeAt(it)) <= 0.001 })
        }
    }

    @Test
    fun `slopes stay below 12 percent, and no steep way down leads into a tight bend`() {
        for (curves in curvy) for (road in roads(curves)) {
            assertTrue(everyMeter().all { abs(road.slopeAt(it)) <= 0.12 + 1e-9 })
            for (bend in tightBends(road)) for (before in 0..150) assertTrue(road.slopeAt(bend.from - before) >= -0.0563, "$curves, $before m before ${bend.from}")
        }
    }

    @Test
    fun `a tight bend is found with its side`() {
        val road = roads(RoadCurves.STRONG).first { tightBends(it).size >= 2 }
        val (first, second) = tightBends(road)
        assertEquals(first.side / first.radius.toDouble(), road.bendAt((first.from + first.to) / 2), 1e-9)
        assertEquals(null, road.nextTightBend(first.from - 100, within = 99.0))
        assertEquals(first.from, assertNotNull(road.nextTightBend(first.from - 100, within = 100.0)).from)
        assertEquals(second.from, assertNotNull(road.nextTightBend(first.from + 1, within = 5_000.0)).from)
    }

    @Test
    fun `what a race of 5 km looks like`() {
        for (curves in curvy) {
            val roads = roads(curves)
            fun isInDetour(road: RacerRoad, bend: TightBend) = road.detours.any { bend.from >= it.from && bend.to <= it.to }
            val tight = roads.map { road -> tightBends(road).count { !isInDetour(road, it) } }
            val detours = roads.map { it.detours.size }
            val bent = roads.map { road -> everyMeter(5_000).count { road.bendAt(it) != 0.0 } / 50.0 }.average()
            val steep = roads.map { road -> everyMeter(5_000).count { abs(road.slopeAt(it)) > 0.06 } }
            val steepest = roads.map { road -> everyMeter(5_000).maxOf { abs(road.slopeAt(it)) } }
            val toTheRight = roads.flatMap(::tightBends).let { all -> all.count { it.side == 1 } * 100 / all.size }
            println(
                "RACER road $curves: tight bends ${tight.average()} (${tight.min()} to ${tight.max()}, none in ${tight.count { it == 0 }} of $SEEDS), $toTheRight % to the right, " +
                    "${detours.average()} detours (none in ${detours.count { it == 0 }}), ${bent.toInt()} % of the way in a bend, ${steep.average().toInt()} m steeper than 6 % (none in ${steep.count { it == 0 }}), steepest ${steepest.average()} on average",
            )
            println("RACER hills $curves by the number of detours: ${roads.indices.groupBy { detours[it] }.toSortedMap().map { (count, those) -> "$count: ${those.count { steep[it] == 0 }} of ${those.size} without a steep hill" }}")
            assertTrue(tight.average() in if (curves == RoadCurves.NORMAL) 1.0..4.0 else 2.5..7.0, "${tight.average()}")
            assertTrue(detours.average() in 0.6..2.0, "${detours.average()}")
            assertTrue(steep.count { it == 0 } < SEEDS / 5, "hills")
        }
    }
}
