package com.lerchenflo.schneaggchatv3server.games.schneaggguess.model

import com.lerchenflo.schneaggchatv3server.util.MultiPolygonCoordinates

/** The region of the daily challenge (Vorarlberg). */
const val DAILY_REGION_ID = "AT-8"

/** From the widest to the smallest; the app's selector map shows the next level when zooming in. */
enum class RegionLevel {
    WORLD,
    CONTINENT,
    COUNTRY,
    STATE,
    DISTRICT,
    MUNICIPALITY,

    /** The main town of a municipality, without its mountains, forests and outlying villages (S30). */
    TOWN,
}

data class RegionNames(val en: String, val de: String, val it: String)

/** One region of `seed/schneaggguess_regions.json`, built by `scripts/schneaggguess_regions.py`. */
data class SchneaggguessRegion(
    /** Official code: ISO 3166 for countries and states, then the Austrian district and municipality codes; a town adds "-TOWN". */
    val id: String,
    val parentId: String?,
    val level: RegionLevel,
    val names: RegionNames,
    /** Diagonal of the outline's bounding box, the distance scale of the app's scoring. */
    val diagonalMeters: Long,
    /** Null for the World: a guess may go anywhere. */
    val outline: MultiPolygonCoordinates?,
    /** Populated places as [long, lat]. Random points in a huge region would mostly hit water or wilderness. */
    val samplePoints: List<List<Double>> = emptyList(),
)
