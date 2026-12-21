package com.lerchenflo.schneaggchatv3server.games.schneaggguess.model

import com.lerchenflo.schneaggchatv3server.util.MultiPolygonCoordinates

/** [regions] is null when the app's cached [version] is still current. */
data class SchneaggguessRegionsResponse(
    val version: String,
    val regions: List<SchneaggguessRegionResponse>?,
)

data class SchneaggguessRegionResponse(
    val id: String,
    val parentId: String?,
    val level: RegionLevel,
    val names: RegionNames,
    /** GeoJSON MultiPolygon coordinates, [long, lat]; null for the World, where a guess may go anywhere. */
    val outline: MultiPolygonCoordinates?,
    val diagonalMeters: Long,
)

fun SchneaggguessRegion.toResponse() = SchneaggguessRegionResponse(
    id = id,
    parentId = parentId,
    level = level,
    names = names,
    outline = outline,
    diagonalMeters = diagonalMeters,
)
