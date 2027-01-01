package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.fasterxml.jackson.annotation.JsonProperty
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.PhotoContent
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.GeoBounds
import com.lerchenflo.schneaggchatv3server.util.Json
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.toJavaDuration

/**
 * Street photos from the Mapillary API v4 (https://www.mapillary.com/developer/api-documentation).
 *
 * The token travels only in the Authorization header: never in a URL, a log line or an answer.
 * Every call answers null when Mapillary could not be asked (no token, down, refused), so callers can
 * tell "nothing there" (empty) from "unknown" (null). Calls of the pool fill are tried once more when
 * Mapillary times out or answers 5XX; a game start is not, a player waits for it.
 *
 * @param apiUrl Mapillary's API, the tests point it to a fake
 */
@Component
class MapillaryClient(
    @Value("\${mapillary.access-token}") private val accessToken: String,
    @Value("\${mapillary.api-url}") private val apiUrl: String,
) {

    /**
     * [panorama]: a 360° equirectangular image. [compassAngle]: degrees clockwise from north the photo's
     * centre looks to (of a panorama: its horizontal centre), 0 until below 360.
     */
    data class MapillaryImage(
        val imageId: String,
        val position: LatLong,
        val photographer: String,
        val panorama: Boolean,
        val compassAngle: Double?,
    )

    data class PhotoUrl(val url: String, val expiresAt: Instant)

    /** What Mapillary recognised in a photo. [isSkiSlope]: snow but no road (docs/schneaggguess-plan.md, S32). */
    data class Recognition(val content: PhotoContent, val isSkiSlope: Boolean)

    internal data class ImageList(val data: List<ImageEntity> = emptyList())

    internal data class ImageEntity(
        val id: String = "",
        val geometry: PointGeometry? = null,
        @JsonProperty("computed_geometry") val computedGeometry: PointGeometry? = null,
        val creator: Creator? = null,
        @JsonProperty("is_pano") val isPano: Boolean = false,
        // Corrected by Mapillary's reconstruction; the phone's own reading can be far off (87° on a test photo)
        @JsonProperty("computed_compass_angle") val computedCompassAngle: Double? = null,
        @JsonProperty("compass_angle") val compassAngle: Double? = null,
        @JsonProperty("thumb_2048_url") val thumb2048Url: String? = null,
        val detections: DetectionList? = null,
    )

    internal data class DetectionList(val data: List<Detection> = emptyList())

    /** One thing Mapillary's image recognition found in the photo, and its outline (see [coveredShare]). */
    internal data class Detection(val value: String? = null, val geometry: String? = null)

    /** GeoJSON point: [long, lat]. */
    internal data class PointGeometry(val coordinates: List<Double> = emptyList())

    internal data class Creator(val username: String? = null)

    internal data class ErrorAnswer(val error: ErrorDetail? = null)

    internal data class ErrorDetail(val code: Int? = null, val message: String? = null)

    /** Replaced in tests. */
    internal var clock: Clock = Clock.System
    internal var requestTimeout: Duration = REQUEST_TIMEOUT
    internal var retryPause: Duration = RETRY_PAUSE

    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT.toJavaDuration())
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    val isConfigured: Boolean get() = accessToken.isNotBlank()

    /** Asks Mapillary for one photo. False also when it is not reached; the reason is in the log. */
    fun tokenWorks(): Boolean = searchImages(TOKEN_CHECK_BOX, limit = 1) != null

    /** Images inside [bounds], with their position (Mapillary's corrected one where it has it). */
    fun searchImages(bounds: GeoBounds, limit: Int): List<MapillaryImage>? {
        require(bounds.areaSquareDegrees() < MAX_SEARCH_AREA_SQUARE_DEGREES) { "Mapillary searches at most $MAX_SEARCH_AREA_SQUARE_DEGREES square degrees" }
        require(limit in 1..MAX_SEARCH_LIMIT) { "Mapillary returns 1 to $MAX_SEARCH_LIMIT images per search" }
        if (!isConfigured) return null

        val box = listOf(bounds.west, bounds.south, bounds.east, bounds.north).joinToString(",")
        val response = send(SEARCH, "/images?bbox=$box&fields=$SEARCH_FIELDS&limit=$limit", requestTimeout, retry = true) ?: return null
        return when {
            response.statusCode() == 200 -> parse(response.body(), ImageList::class.java)?.data?.mapNotNull { it.toImage() }
            errorCode(response.body()) == ERROR_CODE_SEARCH_GAVE_UP -> emptyList()
            else -> {
                logFailure(SEARCH, response)
                null
            }
        }
    }

    /**
     * Fresh photo URLs; an image Mapillary no longer publishes is missing from the answer.
     *
     * @param retry only where no player waits for the answer
     */
    fun photoUrls(imageIds: Collection<String>, retry: Boolean = false): Map<String, PhotoUrl>? =
        fetchImages("photo URLs", imageIds, PHOTO_FIELDS, requestTimeout, retry)?.mapNotNull { (imageId, entity) ->
            entity.thumb2048Url?.let { url -> imageId to PhotoUrl(url, expiryOf(url)) }
        }?.toMap()

    /**
     * What the photos show, asked in one slow call. An image Mapillary no longer publishes is missing. Null when Mapillary could not be asked.
     *
     * @param imageIds at most [MAX_IDS_PER_RECOGNITION_CALL]
     * Keywords: recognise, detections, building, nature, ski slope, photo, content
     */
    fun recognise(imageIds: Collection<String>): Map<String, Recognition>? {
        require(imageIds.size <= MAX_IDS_PER_RECOGNITION_CALL) { "At most $MAX_IDS_PER_RECOGNITION_CALL photos in one call" }
        return fetchImages("photo recognition", imageIds, RECOGNITION_FIELDS, RECOGNITION_TIMEOUT, retry = true)
            ?.mapValues { (_, image) -> recognitionOf(image.detections?.data.orEmpty()) }
    }

    /**
     * Sorts a photo by what was recognised in it (docs/schneaggguess-plan.md, S32, S33). Many photos only have single things like
     * traffic signs, that says nothing about what is around them.
     * Keywords: classify, detections, building, nature, snow, content
     */
    private fun recognitionOf(detections: List<Detection>): Recognition {
        val seen = detections.mapNotNullTo(HashSet()) { it.value }
        val buildings = detections.filter { it.value == BUILDING }.sumOf { it.geometry?.let(::coveredShare) ?: 0.0 }
        val content = when {
            buildings >= LEAST_BUILDING_SHARE -> PhotoContent.BUILDINGS
            seen.any { it in WHOLE_PICTURE_VALUES } -> PhotoContent.NATURE
            else -> PhotoContent.UNKNOWN
        }
        return Recognition(content, isSkiSlope = SNOW in seen && ROAD !in seen)
    }

    /** Mapillary leaves the images it no longer publishes out of the list. */
    private fun fetchImages(
        what: String,
        imageIds: Collection<String>,
        fields: String,
        timeout: Duration,
        retry: Boolean,
    ): Map<String, ImageEntity>? {
        if (!isConfigured) return null

        // Ids come from Mapillary or the pool, never from a client; anything else must not reach the query
        val validIds = imageIds.filter { IMAGE_ID.matches(it) }.distinct()
        return validIds.chunked(MAX_IDS_PER_CALL).fold(mapOf()) { found, batch ->
            val response = send(what, "/images?image_ids=${batch.joinToString(",")}&fields=$fields", timeout, retry) ?: return null
            if (response.statusCode() != 200) {
                logFailure(what, response)
                return null
            }
            val images = parse(response.body(), ImageList::class.java)?.data ?: return null
            found + images.filter { it.id in batch }.associateBy { it.id }
        }
    }

    /** @param what names the call in the log */
    private fun send(what: String, pathAndQuery: String, timeout: Duration, retry: Boolean): HttpResponse<ByteArray>? {
        try {
            val response = http.send(request(pathAndQuery, timeout), HttpResponse.BodyHandlers.ofByteArray())
            if (!retry || !isTemporaryFailure(response)) return response
            logFailure(what, response, TRYING_AGAIN)
        } catch (e: Exception) {
            val tryAgain = retry && e is HttpTimeoutException
            AppLogger.warn("Mapillary $what not reached: ${e.message}${if (tryAgain) TRYING_AGAIN else ""}", tag = "mapillary_call_failed")
            if (!tryAgain) return null
        }
        Thread.sleep(retryPause.toJavaDuration())
        return send(what, pathAndQuery, timeout, retry = false)
    }

    /** A search that gave up and a wrong token also come as a 500, but asking again gives the same answer. */
    private fun isTemporaryFailure(response: HttpResponse<ByteArray>): Boolean =
        response.statusCode() >= 500 && errorCode(response.body()) !in LASTING_ERROR_CODES

    private fun request(pathAndQuery: String, timeout: Duration): HttpRequest =
        HttpRequest.newBuilder(URI.create(apiUrl + pathAndQuery))
            .timeout(timeout.toJavaDuration())
            .header("Authorization", "OAuth $accessToken")
            .GET()
            .build()

    private fun <T> parse(body: ByteArray, type: Class<T>): T? = try {
        Json.mapper.readValue(body, type)
    } catch (e: Exception) {
        AppLogger.warn("Mapillary answer unreadable: ${e.message}", tag = "mapillary_call_failed")
        null
    }

    private fun errorCode(body: ByteArray): Int? = try {
        Json.mapper.readValue(body, ErrorAnswer::class.java).error?.code
    } catch (e: Exception) {
        null
    }

    private fun logFailure(what: String, response: HttpResponse<ByteArray>, suffix: String = "") {
        val error = try {
            Json.mapper.readValue(response.body(), ErrorAnswer::class.java).error
        } catch (e: Exception) {
            null
        }
        AppLogger.warn(
            "Mapillary $what: status ${response.statusCode()}, code ${error?.code}: ${error?.message}$suffix",
            tag = "mapillary_call_failed",
        )
    }

    private fun ImageEntity.toImage(): MapillaryImage? {
        val (long, lat) = (computedGeometry ?: geometry)?.coordinates?.takeIf { it.size >= 2 } ?: return null
        if (!IMAGE_ID.matches(id) || lat !in -90.0..90.0 || long !in -180.0..180.0) return null
        return MapillaryImage(
            imageId = id,
            position = LatLong(lat = lat, long = long),
            photographer = creator?.username.orEmpty(),
            panorama = isPano,
            compassAngle = (computedCompassAngle ?: compassAngle)?.mod(FULL_CIRCLE_DEGREES),
        )
    }

    /** The CDN refuses a URL after the hex epoch seconds in its `oe` parameter. */
    private fun expiryOf(url: String): Instant {
        val expiresAt = try {
            URI.create(url).rawQuery?.split('&')
                ?.firstOrNull { it.startsWith("oe=") }
                ?.removePrefix("oe=")
                ?.toLongOrNull(16)
                ?.let(Instant::fromEpochSeconds)
        } catch (e: IllegalArgumentException) {
            null
        }
        return expiresAt ?: (clock.now() + EXPIRY_WHEN_UNKNOWN)
    }

    private fun GeoBounds.areaSquareDegrees(): Double = (north - south) * (east - west)

    companion object {
        private const val SEARCH = "search"
        private const val TRYING_AGAIN = ", trying once more"
        private const val SEARCH_FIELDS = "id,computed_geometry,geometry,creator,is_pano,computed_compass_angle,compass_angle"
        private const val PHOTO_FIELDS = "id,thumb_2048_url"
        private const val RECOGNITION_FIELDS = "id,detections.value,detections.geometry"
        private const val SNOW = "nature--snow"
        private const val ROAD = "construction--flat--road"
        private const val BUILDING = "construction--structure--building"

        // At least one of them is found whenever Mapillary has divided the whole picture into what it shows
        private val WHOLE_PICTURE_VALUES = setOf(ROAD, SNOW, "nature--sky", "nature--vegetation", "nature--terrain")

        // Of the picture. A house far away covers less, and looks like pure nature (user 2026-12-31)
        private const val LEAST_BUILDING_SHARE = 0.01
        private const val MAX_SEARCH_AREA_SQUARE_DEGREES = 0.01
        private const val MAX_SEARCH_LIMIT = 5000
        private const val FULL_CIRCLE_DEGREES = 360.0
        // Tried with 100 on 2026-12-21, Mapillary documents no maximum
        private const val MAX_IDS_PER_CALL = 100

        // Slow, and about 1.6 MB: 50 images took 2 to 3 s on 2026-12-31
        const val MAX_IDS_PER_RECOGNITION_CALL = 50

        // Also answered for a box that is too large, which is refused before asking
        private const val ERROR_CODE_SEARCH_GAVE_UP = 100
        private const val ERROR_CODE_INVALID_TOKEN = 190
        private val LASTING_ERROR_CODES = setOf(ERROR_CODE_SEARCH_GAVE_UP, ERROR_CODE_INVALID_TOKEN)

        // Part of Dornbirn
        private val TOKEN_CHECK_BOX = GeoBounds(south = 47.41, west = 9.74, north = 47.42, east = 9.75)

        private val IMAGE_ID = Regex("^[0-9]{1,20}$")

        // Short, so a URL of unknown life is never handed out for long
        private val EXPIRY_WHEN_UNKNOWN = 1.days

        private val CONNECT_TIMEOUT = 5.seconds
        private val REQUEST_TIMEOUT = 10.seconds

        // Longer: photos of a call that failed stay in the pool unchecked
        private val RECOGNITION_TIMEOUT = 30.seconds
        private val RETRY_PAUSE = 2.seconds
    }
}
