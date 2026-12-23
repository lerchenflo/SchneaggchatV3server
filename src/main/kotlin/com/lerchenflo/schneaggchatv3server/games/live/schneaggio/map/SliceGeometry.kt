package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** A position in tile units; tile (x, y) covers x..x+1 and y..y+1. */
data class MapPoint(val x: Double, val y: Double) {
    fun distanceTo(other: MapPoint): Double = hypot(x - other.x, y - other.y)

    /** The point [distance] away in the direction [angle]. */
    fun moved(angle: Double, distance: Double): MapPoint = MapPoint(x + cos(angle) * distance, y + sin(angle) * distance)

    fun angleTo(other: MapPoint): Double = atan2(other.y - y, other.x - x)
}

/** Where a tile lies inside its slice. The angle counts from the slice's center line, mirrored in every second slice. */
data class SlicePosition(val slice: Int, val distance: Double, val angle: Double)

/** The grid and how its circle is cut into slices. Tiles are row-major: index = y * size + x. */
class SliceGeometry(val radius: Double, val sliceCount: Int) {
    val size: Int = 2 * ceil(radius).toInt() + 3
    val tileCount: Int = size * size
    val middle: MapPoint = MapPoint(size / 2.0, size / 2.0)

    private val sliceAngle = 2 * PI / sliceCount

    fun tileMiddle(index: Int): MapPoint = MapPoint(index % size + 0.5, index / size + 0.5)

    fun isOnGrid(point: MapPoint): Boolean = point.x >= 0 && point.y >= 0 && point.x < size && point.y < size

    fun indexAt(point: MapPoint): Int = point.y.toInt() * size + point.x.toInt()

    /** The point on a slice's center line at this distance from the middle of the map. */
    fun onCenterLine(slice: Int, distance: Double): MapPoint = middle.moved(slice * sliceAngle, distance)

    /** The tile at a place of a slice, the other way round than [slicePosition]. */
    fun indexAt(place: SlicePosition): Int =
        indexAt(middle.moved(place.slice * sliceAngle + mirrorOf(place.slice) * place.angle, place.distance))

    /** Every second slice is mirrored. */
    private fun mirrorOf(slice: Int): Int = if (slice % 2 == 1) -1 else 1

    fun slicePosition(index: Int): SlicePosition {
        val point = tileMiddle(index)
        val turns = (middle.angleTo(point) + 2 * PI) / sliceAngle
        val nearest = turns.roundToInt()
        val slice = nearest % sliceCount
        return SlicePosition(slice, middle.distanceTo(point), (turns - nearest) * sliceAngle * mirrorOf(slice))
    }
}
