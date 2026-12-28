package com.lerchenflo.schneaggchatv3server.games.live.racer

import kotlin.math.floor
import kotlin.random.Random

/** Cars that stand on the oncoming side after an accident, with their hazard lights on. [cars] from the edge of the road to its middle. */
class Accident(val cars: List<Car>) {

    /** [x] as that of a car somebody drives, [turns] and [ahead]: in rounds and in meters, so that it looks like an accident. */
    class Car(val kind: VehicleKind, val x: Double, val turns: Double, val ahead: Double) {
        val lane: Int get() = floor(-x / LANE_WIDTH).toInt()
    }
}

/**
 * Only on the server: where accidents are. One stands at the far edge of the oncoming side at least, so nobody drives a whole race there, and now and then
 * several cars leave no way through on that side. The own side always stays free.
 */
class RacerAccidents(private val lanes: Int, private val random: Random) {

    private var nextAt = random.nextDouble(FIRST_FROM, FIRST_TO)

    /** The one that comes into sight at the [horizon], if one does and the place [isFree]. */
    fun comeUp(horizon: Double, isFree: () -> Boolean): Accident? {
        if (horizon < nextAt || !isFree()) return null
        nextAt = horizon + random.nextDouble(NEXT_FROM, NEXT_TO)
        return if (random.nextDouble() < CLOSES_THE_SIDE) acrossTheSide() else atTheEdge()
    }

    private fun atTheEdge(): Accident {
        // With a single lane the others still have to get past it
        val kind = if (lanes == 1) VehicleKind.SMALL_CAR else listOf(VehicleKind.SMALL_CAR, VehicleKind.VAN).random(random)
        val turns = if (lanes == 1) 0.0 else SLIGHTLY_TURNED
        val width = extentOf(kind.width, kind.length, turn = turns * 2 * Math.PI)
        return Accident(listOf(Accident.Car(kind, x = -(railX(lanes) - TO_EDGE - width / 2), turns, ahead = 0.0)))
    }

    /** They stand crosswise one beside the other, with gaps between them that are too small for every car. */
    private fun acrossTheSide(): Accident {
        val kinds = ACROSS.getValue(lanes).shuffled(random)
        val gap = (railX(lanes) - kinds.sumOf { it.length }) / (kinds.size + 1)
        var outerEdge = railX(lanes)
        return Accident(kinds.mapIndexed { index, kind ->
            val x = -(outerEdge - gap - kind.length / 2)
            outerEdge -= gap + kind.length
            Accident.Car(kind, x, turns = if (random.nextBoolean()) CROSSWISE else -CROSSWISE, ahead = index % 2 * STAGGERED)
        })
    }

    private companion object {
        /** Right behind what is on the road at the start. */
        const val FIRST_FROM = 950.0
        const val FIRST_TO = 1_250.0
        const val NEXT_FROM = 700.0
        const val NEXT_TO = 1_300.0
        const val CLOSES_THE_SIDE = 0.4

        const val TO_EDGE = 0.1
        const val SLIGHTLY_TURNED = 0.1
        const val CROSSWISE = 0.25
        const val STAGGERED = 1.5

        val ACROSS = mapOf(
            1 to listOf(VehicleKind.SMALL_CAR),
            2 to listOf(VehicleKind.SMALL_CAR, VehicleKind.SMALL_CAR),
            3 to listOf(VehicleKind.VAN, VehicleKind.SMALL_CAR),
            4 to listOf(VehicleKind.VAN, VehicleKind.VAN, VehicleKind.SMALL_CAR),
        )
    }
}
