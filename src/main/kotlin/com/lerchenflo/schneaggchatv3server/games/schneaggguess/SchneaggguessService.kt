package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitService
import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitTier
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.PhotoUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhotoResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegionsResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessSeen
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessStartResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.toResponse
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoUtils
import org.bson.types.ObjectId
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

@Service
class SchneaggguessService(
    private val regionService: SchneaggguessRegionService,
    private val photoRepository: SchneaggguessPhotoRepository,
    private val mapillaryClient: MapillaryClient,
    private val photoUpdates: SchneaggguessPhotoUpdates,
    private val rateLimitService: RateLimitService,
) {

    /** Replaced in tests. */
    internal var random: Random = Random.Default
    internal var clock: Clock = Clock.System

    /** [knownVersion]: the version the app has cached; when it is still current, the regions are left out. */
    fun regions(knownVersion: String?): SchneaggguessRegionsResponse {
        val listed = listedRegions()
        val version = regionService.versionOf(listed.map { it.id })
        return SchneaggguessRegionsResponse(
            version = version,
            regions = if (knownVersion == version) null else listed.map { it.toResponse() },
        )
    }

    /** Only regions with enough photos for variety (S7), so the app never offers a region without a game. */
    fun listedRegions(): List<SchneaggguessRegion> = regionService.regions.filter(::isListed)

    private fun isListed(region: SchneaggguessRegion) = photoRepository.countByRegionId(region.id) >= MIN_LISTED_POOL_SIZE

    /** 5 photos of the region with their positions; the app scores the guesses itself (S11). */
    fun start(requesterId: ObjectId, regionId: String): SchneaggguessStartResponse {
        val region = regionService.find(regionId)?.takeIf(::isListed)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown region")
        rateLimitService.requireWithinUserLimit(requesterId, RateLimitTier.SCHNEAGGGUESS_START)
        val now = clock.now()
        val photos = withUrls(photoOrder(photoRepository.findByRegionId(region.id), requesterId, now), now)
            ?: throw ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Photos can't be loaded right now")
        photoUpdates.markSeen(photos.map { (photo, _) -> photo.id }, requesterId, now)
        return SchneaggguessStartResponse(
            regionId = region.id,
            photos = photos.map { (photo, url) -> photo.toResponse(url) }.shuffled(random),
        )
    }

    /**
     * Photos the player didn't get lately first, panoramas before normal ones (S15, S23), each kind in
     * random order; then the ones the player saw longest ago. No two photos of a game close to each other.
     */
    private fun photoOrder(pool: List<SchneaggguessPhoto>, playerId: ObjectId, now: Instant): List<SchneaggguessPhoto> {
        fun lastSeen(photo: SchneaggguessPhoto) = photo.seenBy.filter { it.userId == playerId }.maxOfOrNull { it.at }
        val [seen, fresh] = pool.shuffled(random).partition { photo -> lastSeen(photo)?.let { it > now - SchneaggguessSeen.MEMORY } ?: false }
        val ordered = fresh.sortedByDescending { it.panorama } + seen.sortedBy(::lastSeen)

        val spread = mutableListOf<SchneaggguessPhoto>()
        ordered.forEach { photo ->
            if (spread.none { GeoUtils.haversineMeters(it.position(), photo.position()) < MIN_DISTANCE_METERS }) spread += photo
        }
        return spread
    }

    /**
     * Stored URLs while they last more than [MIN_URL_VALIDITY] (S3); the rest are asked in one call and stored.
     * Photos Mapillary no longer publishes are skipped. When Mapillary can't be asked, only photos with a
     * stored URL are left; null when fewer than [ROUNDS] remain.
     */
    private fun withUrls(candidates: List<SchneaggguessPhoto>, now: Instant): List<Pair<SchneaggguessPhoto, PhotoUrl>>? {
        val chosen = mutableListOf<Pair<SchneaggguessPhoto, PhotoUrl>>()
        var untried = candidates
        var mapillaryAnswers = true
        while (chosen.size < ROUNDS && untried.isNotEmpty()) {
            val batch = untried.take(ROUNDS - chosen.size)
            untried = untried.drop(batch.size)
            val withStoredUrl = batch.mapNotNull { photo -> photo.storedUrl(now)?.let { photo to it } }
            chosen += withStoredUrl
            val stale = batch.filter { photo -> withStoredUrl.none { (stored, _) -> stored.id == photo.id } }
            if (stale.isEmpty() || !mapillaryAnswers) continue

            val fetched = mapillaryClient.photoUrls(stale.map { it.imageId })
            if (fetched == null) {
                mapillaryAnswers = false
                continue
            }
            val renewed = stale.mapNotNull { photo -> fetched[photo.imageId]?.let { photo to it } }
            photoUpdates.storeUrls(renewed.associate { (photo, url) -> photo.id to url }, checkedAt = now)
            chosen += renewed
        }
        return chosen.takeIf { it.size == ROUNDS }
    }

    private fun SchneaggguessPhoto.storedUrl(now: Instant): PhotoUrl? {
        val url = url ?: return null
        val expiresAt = urlExpiresAt?.takeIf { it > now + MIN_URL_VALIDITY } ?: return null
        return PhotoUrl(url, expiresAt)
    }

    private fun SchneaggguessPhoto.position() = LatLong(lat, long)

    private fun SchneaggguessPhoto.toResponse(url: PhotoUrl) = SchneaggguessPhotoResponse(
        imageId = imageId,
        url = url.url,
        lat = lat,
        long = long,
        photographer = photographer,
        mapillaryUrl = "https://www.mapillary.com/app/?pKey=$imageId",
        urlExpiresAt = url.expiresAt.toEpochMilliseconds(),
        panorama = panorama,
        compassAngle = compassAngle,
    )

    private companion object {
        const val MIN_LISTED_POOL_SIZE = 100
        const val ROUNDS = 5
        const val MIN_DISTANCE_METERS = 200.0

        // A game is played within minutes, but may be resumed later the same day
        val MIN_URL_VALIDITY = 1.days
    }
}
