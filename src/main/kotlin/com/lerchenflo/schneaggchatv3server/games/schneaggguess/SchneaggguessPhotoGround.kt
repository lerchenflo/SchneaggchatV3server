package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoBounds
import com.lerchenflo.schneaggchatv3server.util.GeoUtils
import com.lerchenflo.schneaggchatv3server.util.MultiPolygonCoordinates
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Where the photos of [region] may come from (docs/schneaggguess-plan.md, S26): inside its settlements
 * when it has any, else anywhere in its outline. Split into areas that all get the same share of the
 * pool (S27).
 */
internal class SchneaggguessPhotoGround(
    private val region: SchneaggguessRegion,
    settlements: MultiPolygonCoordinates?,
) {

    private class Settlement(rings: List<List<List<Double>>>) {
        val outline: MultiPolygonCoordinates = listOf(rings)
        val bounds: GeoBounds = GeoUtils.boundsOf(outline)

        /** The bounds first: most settlements are far away, and their outlines have hundreds of points. */
        fun contains(position: LatLong): Boolean =
            position.lat in bounds.south..bounds.north && position.long in bounds.west..bounds.east &&
                GeoUtils.contains(outline, position)
    }

    private val settlements: List<Settlement>? = settlements?.map(::Settlement)

    val areaMeters: Double = region.areaMeters()

    // A search never reaches far into the neighbouring areas
    private val searchBoxMeters = min(areaMeters, MAX_SEARCH_BOX_METERS)

    fun accepts(position: LatLong): Boolean =
        (settlements?.any { it.contains(position) } ?: true) && isInRegion(position)

    private fun isInRegion(position: LatLong): Boolean = region.outline?.let { GeoUtils.contains(it, position) } ?: true

    fun areaOf(position: LatLong): GridCell = gridCellOf(position, areaMeters)

    /** The middles of the search boxes per area: the region's sample points, else boxes side by side over the ground. */
    fun searchSpots(): Map<GridCell, List<LatLong>> {
        val spots = region.samplePoints.map { (long, lat) -> LatLong(lat = lat, long = long) }.ifEmpty { boxesOverGround() }
        return spots.groupBy(::areaOf)
    }

    fun searchBoxAround(spot: LatLong): GeoBounds {
        val halfHeight = searchBoxMeters / 2 / METERS_PER_DEGREE
        val halfWidth = halfHeight / cosineOf(spot.lat)
        return GeoBounds(
            south = (spot.lat - halfHeight).coerceAtLeast(-90.0),
            west = (spot.long - halfWidth).coerceAtLeast(-180.0),
            north = (spot.lat + halfHeight).coerceAtMost(90.0),
            east = (spot.long + halfWidth).coerceAtMost(180.0),
        )
    }

    /** Every box that holds a piece of the ground, found with a grid of points much finer than the boxes. */
    private fun boxesOverGround(): List<LatLong> {
        val outline = region.outline ?: return emptyList()
        val regionBounds = GeoUtils.boundsOf(outline)
        val stepMeters = max(areaMeters / GROUND_STEPS_PER_AREA, MIN_GROUND_STEP_METERS)
        val searchedBounds = settlements?.map { it.bounds.overlapWith(regionBounds) } ?: listOf(regionBounds)
        return searchedBounds
            .flatMapTo(LinkedHashSet<GridCell>()) { bounds ->
                gridPoints(bounds, stepMeters).filter(::accepts).map { gridCellOf(it, searchBoxMeters) }
            }
            .map { it.center(searchBoxMeters) }
    }

    /** Empty when [bounds] is (south above north or west after east). */
    private fun gridPoints(bounds: GeoBounds, stepMeters: Double): Sequence<LatLong> {
        val latStep = stepMeters / METERS_PER_DEGREE
        return generateSequence(bounds.south) { it + latStep }.takeWhile { it <= bounds.north }.flatMap { lat ->
            generateSequence(bounds.west) { it + latStep / cosineOf(lat) }.takeWhile { it <= bounds.east }
                .map { long -> LatLong(lat = lat, long = long) }
        }
    }

    private fun GeoBounds.overlapWith(other: GeoBounds) = GeoBounds(
        south = max(south, other.south),
        west = max(west, other.west),
        north = min(north, other.north),
        east = min(east, other.east),
    )

    private companion object {
        // Below Mapillary's limit of 0.01 square degrees up to the poles
        const val MAX_SEARCH_BOX_METERS = 2_000.0
        const val GROUND_STEPS_PER_AREA = 20
        const val MIN_GROUND_STEP_METERS = 100.0
    }
}

/** The side of the squares that share the pool evenly, from 200 m (a town) to about 800 km (the World). */
internal fun SchneaggguessRegion.areaMeters(): Double =
    (diagonalMeters / AREAS_PER_DIAGONAL).coerceAtLeast(MIN_AREA_METERS)

/** A square of a grid over the world. */
internal data class GridCell(val row: Long, val column: Long) {

    fun center(sizeMeters: Double): LatLong {
        val height = sizeMeters / METERS_PER_DEGREE
        return LatLong(lat = (row + 0.5) * height, long = (column + 0.5) * widthOf(row, height))
    }
}

/** The cell of [position] in a grid with cells of [sizeMeters] x [sizeMeters]. */
internal fun gridCellOf(position: LatLong, sizeMeters: Double): GridCell {
    val height = sizeMeters / METERS_PER_DEGREE
    val row = floor(position.lat / height).toLong()
    return GridCell(row, floor(position.long / widthOf(row, height)).toLong())
}

/** In degrees: further from the equator a cell needs more of them for the same width in meters. */
private fun widthOf(row: Long, height: Double): Double = height / cosineOf((row + 0.5) * height)

private fun cosineOf(lat: Double): Double = cos(Math.toRadians(lat)).coerceAtLeast(MIN_COSINE)

private const val METERS_PER_DEGREE = 111_320.0
private const val MIN_COSINE = 0.1
private const val AREAS_PER_DIAGONAL = 25.0
private const val MIN_AREA_METERS = 200.0
