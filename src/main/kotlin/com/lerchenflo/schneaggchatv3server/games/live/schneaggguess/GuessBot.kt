package com.lerchenflo.schneaggchatv3server.games.live.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.live.engine.gaussian
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoUtils
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.random.Random

/** A bot can't look at a photo, so it is told the place and misses it like a person would: by a share of the region's size. */
object GuessBot {

    /** Always inside the region. When no direction fits, the miss gets smaller, so the bots don't gather at the border. */
    fun guess(region: SchneaggguessRegion, place: LatLong, random: Random): LatLong {
        val share = exp(ln(TYPICAL_MISS) + random.gaussian() * MISS_SPREAD).coerceAtMost(LARGEST_MISS)
        val outline = region.outline ?: return place.missedBy(share, region, random)
        return generateSequence(share) { it * SMALLER_MISS }.take(MISSES_TRIED)
            .flatMap { miss -> generateSequence { place.missedBy(miss, region, random) }.take(DIRECTIONS_TRIED) }
            .firstOrNull { GeoUtils.contains(outline, it) } ?: place
    }

    private fun LatLong.missedBy(share: Double, region: SchneaggguessRegion, random: Random): LatLong {
        val degrees = share * region.diagonalMeters / METERS_PER_DEGREE
        val direction = random.nextDouble() * 2 * PI
        val guessLat = (lat + sin(direction) * degrees).coerceIn(-85.0, 85.0)
        val guessLong = long + cos(direction) * degrees / cos(guessLat * PI / 180).coerceAtLeast(0.1)
        return LatLong(guessLat, (guessLong + 540).mod(360.0) - 180)
    }

    /** Of the region's diagonal; brings about 2,200 of 5,000 points. */
    private const val TYPICAL_MISS = 0.08
    private const val MISS_SPREAD = 0.8
    private const val LARGEST_MISS = 0.4
    private const val METERS_PER_DEGREE = 111_000.0

    private const val DIRECTIONS_TRIED = 8
    private const val MISSES_TRIED = 8
    private const val SMALLER_MISS = 0.6
}
