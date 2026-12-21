package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.PhotoUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhotoResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegionsResponse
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

@Service
class SchneaggguessService(
    private val regionService: SchneaggguessRegionService,
    private val photoRepository: SchneaggguessPhotoRepository,
    private val photoUrls: SchneaggguessPhotoUrls,
) {

    /** Replaced in tests. */
    internal var random: Random = Random.Default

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
        val photos = withFreshUrls(photoOrder(photoRepository.findByRegionId(region.id)))
            ?: throw ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Photos can't be loaded right now")
        return SchneaggguessStartResponse(regionId = region.id, photos = photos.shuffled(random))
    }

    /** Panoramas first (S23), each kind in random order, no two photos of a game close to each other. */
    private fun photoOrder(pool: List<SchneaggguessPhoto>): List<SchneaggguessPhoto> {
        val (panoramas, flat) = pool.shuffled(random).partition { it.panorama }
        val spread = mutableListOf<SchneaggguessPhoto>()
        (panoramas + flat).forEach { photo ->
            if (spread.none { GeoUtils.haversineMeters(it.position(), photo.position()) < MIN_DISTANCE_METERS }) spread += photo
        }
        return spread
    }

    /** Skips photos Mapillary no longer publishes; null when Mapillary can't be asked or too few are left. */
    private fun withFreshUrls(candidates: List<SchneaggguessPhoto>): List<SchneaggguessPhotoResponse>? {
        val chosen = mutableListOf<Pair<SchneaggguessPhoto, PhotoUrl>>()
        var untried = candidates
        while (chosen.size < ROUNDS && untried.isNotEmpty()) {
            // A few spare ones, so a deleted photo costs no second call
            val batch = untried.take((ROUNDS - chosen.size) * 2)
            untried = untried.drop(batch.size)
            val urls = photoUrls.urlsFor(batch.map { it.imageId }) ?: return null
            batch.forEach { photo -> urls[photo.imageId]?.takeIf { chosen.size < ROUNDS }?.let { chosen += photo to it } }
        }
        return chosen.takeIf { it.size == ROUNDS }?.map { (photo, url) -> photo.toResponse(url) }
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
    }
}
