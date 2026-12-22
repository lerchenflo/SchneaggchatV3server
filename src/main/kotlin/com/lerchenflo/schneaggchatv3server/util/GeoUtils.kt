package com.lerchenflo.schneaggchatv3server.util

import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** GeoJSON MultiPolygon coordinates: polygons, their rings (the first is the border, the others are holes), points as [long, lat]. */
typealias MultiPolygonCoordinates = List<List<List<List<Double>>>>

data class GeoBounds(val south: Double, val west: Double, val north: Double, val east: Double)

/**
 * Geo math shared by anything that needs to measure distance between two coordinates (e.g. the
 * 24h-distance-traveled calculation in `UserLocationService`). There was no existing geo utility in
 * the codebase, so this is the single source of truth for distance math going forward.
 */
object GeoUtils {

    private const val EARTH_RADIUS_METERS = 6_371_000.0

    /**
     * Segments shorter than this are treated as GPS jitter (a stationary phone reporting slightly
     * different coordinates) and don't count towards distance traveled.
     */
    const val MIN_SEGMENT_METERS = 5.0

    /** Great-circle distance between [a] and [b] in meters (haversine formula). */
    fun haversineMeters(a: LatLong, b: LatLong): Double {
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val deltaLat = Math.toRadians(b.lat - a.lat)
        val deltaLong = Math.toRadians(b.long - a.long)

        val h = sin(deltaLat / 2) * sin(deltaLat / 2) +
                cos(lat1) * cos(lat2) * sin(deltaLong / 2) * sin(deltaLong / 2)
        val c = 2 * atan2(sqrt(h), sqrt(1 - h))

        return EARTH_RADIUS_METERS * c
    }

    /** Works on plain degrees, so an outline must not cross the 180° meridian. */
    fun contains(outline: MultiPolygonCoordinates, point: LatLong): Boolean = outline.any { rings ->
        isInsideRing(rings.first(), point) && rings.drop(1).none { hole -> isInsideRing(hole, point) }
    }

    fun boundsOf(outline: MultiPolygonCoordinates): GeoBounds {
        val borderPoints = outline.flatMap { rings -> rings.first() }
        return GeoBounds(
            south = borderPoints.minOf { (_, lat) -> lat },
            west = borderPoints.minOf { (long, _) -> long },
            north = borderPoints.maxOf { (_, lat) -> lat },
            east = borderPoints.maxOf { (long, _) -> long },
        )
    }

    /** Ray casting: a point is inside when a line going east from it crosses the ring an odd number of times. */
    private fun isInsideRing(ring: List<List<Double>>, point: LatLong): Boolean {
        val crossings = ring.zipWithNext().count { (start, end) ->
            val (startLong, startLat) = start
            val (endLong, endLat) = end
            val spansLatitude = (startLat > point.lat) != (endLat > point.lat)
            spansLatitude && point.long < startLong + (point.lat - startLat) / (endLat - startLat) * (endLong - startLong)
        }
        return crossings % 2 == 1
    }
}
