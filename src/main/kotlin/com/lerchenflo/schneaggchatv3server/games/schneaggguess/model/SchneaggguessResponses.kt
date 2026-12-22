package com.lerchenflo.schneaggchatv3server.games.schneaggguess.model

import com.lerchenflo.schneaggchatv3server.games.model.HighscoreEntryResponse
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

data class SchneaggguessStartResponse(
    val regionId: String,
    val photos: List<SchneaggguessPhotoResponse>,
)

/**
 * [url] loads without a token until [urlExpiresAt] (epoch millis). [panorama]: a 360° equirectangular
 * image. [compassAngle]: degrees clockwise from north the photo's centre looks to, null when unknown.
 */
data class SchneaggguessPhotoResponse(
    val imageId: String,
    val url: String,
    val lat: Double,
    val long: Double,
    val photographer: String,
    val mapillaryUrl: String,
    val urlExpiresAt: Long,
    val panorama: Boolean,
    val compassAngle: Double?,
)

/**
 * [day]: epoch millis of 00:00 Europe/Vienna; [guesses]: the player's guesses so far, to resume;
 * [scoreSubmitted]: the final score of that day is uploaded, so the daily is over for the player.
 */
data class SchneaggguessDailyStartResponse(
    val day: Long,
    val regionId: String,
    val photos: List<SchneaggguessPhotoResponse>,
    val guesses: List<SchneaggguessDailyGuessResponse>,
    val scoreSubmitted: Boolean,
)

data class SchneaggguessDailyGuessResponse(
    val round: Int,
    val lat: Double,
    val long: Double,
    val points: Int,
    val timeMillis: Long,
)

fun SchneaggguessDailyGuess.toResponse() = SchneaggguessDailyGuessResponse(
    round = round,
    lat = lat,
    long = long,
    points = points,
    timeMillis = timeMillis,
)

/** Another player's guess of one daily round, shown as a pin once the caller guessed that round too. */
data class SchneaggguessPlayerGuessResponse(
    val userId: String,
    val lat: Double,
    val long: Double,
    val points: Int,
    val timeMillis: Long,
)

/** Every final daily score of [day], best first. */
data class SchneaggguessDailyRankingResponse(
    val day: Long,
    val entries: List<HighscoreEntryResponse>,
)

/**
 * The player's best and place and the leader of one listed region. [myRank] is the place on the region's
 * all-time board (1 = best), null like the other own values while the player has no score there.
 */
data class SchneaggguessRegionOverviewResponse(
    val regionId: String,
    val myBestScore: Long?,
    val myBestTimeMillis: Long?,
    val myRank: Int?,
    val playerCount: Int,
    val topUserId: String?,
    val topScore: Long?,
)

fun mapillaryPageUrl(imageId: String) = "https://www.mapillary.com/app/?pKey=$imageId"

fun SchneaggguessRegion.toResponse() = SchneaggguessRegionResponse(
    id = id,
    parentId = parentId,
    level = level,
    names = names,
    outline = outline,
    diagonalMeters = diagonalMeters,
)
