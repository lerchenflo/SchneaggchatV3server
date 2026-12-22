package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitService
import com.lerchenflo.schneaggchatv3server.core.security.ratelimit.RateLimitTier
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoPicker.PickedPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhotoResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegionsResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessSeen
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessStartResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.mapillaryPageUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.toResponse
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import org.bson.types.ObjectId
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import kotlin.random.Random
import kotlin.time.Clock

@Service
class SchneaggguessService(
    private val regionService: SchneaggguessRegionService,
    private val photoRepository: SchneaggguessPhotoRepository,
    private val photoPicker: SchneaggguessPhotoPicker,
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
        val photos = photoPicker.pick(
            pool = photoRepository.findByRegionId(region.id),
            now = now,
            usedLatelyBefore = now - SchneaggguessSeen.MEMORY,
            lastUsed = { photo -> photo.seenBy.filter { it.userId == requesterId }.maxOfOrNull { it.at } },
        ) ?: throw ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Photos can't be loaded right now")
        photoUpdates.markSeen(photos.map { it.photo.id }, requesterId, now)
        return SchneaggguessStartResponse(regionId = region.id, photos = photos.map { it.toResponse() }.shuffled(random))
    }

    private fun PickedPhoto.toResponse() = SchneaggguessPhotoResponse(
        imageId = photo.imageId,
        url = url.url,
        lat = photo.lat,
        long = photo.long,
        photographer = photo.photographer,
        mapillaryUrl = mapillaryPageUrl(photo.imageId),
        urlExpiresAt = url.expiresAt.toEpochMilliseconds(),
        panorama = photo.panorama,
        compassAngle = photo.compassAngle,
    )

    internal companion object {
        const val MIN_LISTED_POOL_SIZE = 100
    }
}
