package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.PhotoUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoUtils
import org.bson.types.ObjectId
import org.springframework.stereotype.Component
import kotlin.random.Random
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * Picks the photos of one game, for region games and the daily (S3, S15, S16, S23, S28, S33): photos not
 * used lately first, those with buildings before the others and pure nature last, panoramas before normal ones, each kind in
 * random order; then the ones used longest ago. The photos lie as far apart as the region allows, but never at the price of a
 * worse kind of photo or a repeat.
 */
@Component
class SchneaggguessPhotoPicker(
    private val mapillaryClient: MapillaryClient,
    private val photoUpdates: SchneaggguessPhotoUpdates,
    private val regionService: SchneaggguessRegionService,
) {

    /** Replaced in tests. */
    internal var random: Random = Random.Default

    class PickedPhoto(val photo: SchneaggguessPhoto, val url: PhotoUrl)

    /**
     * [pool]: the photos of one region. [lastUsed]: when a photo was last used, null when never; uses up to
     * [usedLatelyBefore] no longer count. Null when fewer than [count] photos can be loaded.
     */
    fun pick(
        pool: List<SchneaggguessPhoto>,
        now: Instant,
        usedLatelyBefore: Instant,
        lastUsed: (SchneaggguessPhoto) -> Instant?,
        count: Int = ROUNDS,
    ): List<PickedPhoto>? {
        val [usedLately, unused] = pool.shuffled(random).partition { photo -> lastUsed(photo)?.let { it > usedLatelyBefore } ?: false }
        val fresh = unused.sortedWith(BEST_KIND_FIRST)
        val urls = UrlLookup(now)

        fun kindsAt(distance: Double) = spread(fresh, distance).take(count).map { it.content to it.panorama }.toList()
        val bestKinds = kindsAt(MIN_DISTANCE_METERS)
        return distances(pool)
            .filter { distance -> kindsAt(distance) == bestKinds }
            .firstNotNullOfOrNull { distance -> gameOf(spread(fresh, distance), urls, count) }
            ?: gameOf(spread(fresh + usedLately.sortedBy(lastUsed), MIN_DISTANCE_METERS), urls, count)
    }

    /** From the size of the region's areas (about 800 km for the World, 4 km for Vorarlberg) down to [MIN_DISTANCE_METERS]. */
    private fun distances(pool: List<SchneaggguessPhoto>): Sequence<Double> {
        val farthest = pool.firstOrNull()?.let { regionService.find(it.regionId) }?.areaMeters() ?: MIN_DISTANCE_METERS
        return generateSequence(farthest) { it / 2 }.takeWhile { it > MIN_DISTANCE_METERS } + MIN_DISTANCE_METERS
    }

    /** [photos] in their order, without those closer than [distanceMeters] to an earlier one. */
    private fun spread(photos: List<SchneaggguessPhoto>, distanceMeters: Double): Sequence<SchneaggguessPhoto> = sequence {
        val taken = mutableListOf<SchneaggguessPhoto>()
        photos.forEach { photo ->
            if (taken.none { GeoUtils.haversineMeters(it.position(), photo.position()) < distanceMeters }) {
                taken += photo
                yield(photo)
            }
        }
    }

    /** The first [count] photos that can be loaded, null when there are fewer. */
    private fun gameOf(candidates: Sequence<SchneaggguessPhoto>, urls: UrlLookup, count: Int): List<PickedPhoto>? {
        val chosen = mutableListOf<PickedPhoto>()
        val untried = candidates.iterator()
        while (chosen.size < count && untried.hasNext()) {
            val batch = buildList { while (size < count - chosen.size && untried.hasNext()) add(untried.next()) }
            chosen += urls.loadable(batch)
        }
        return chosen.takeIf { it.size == count }
    }

    /**
     * Stored URLs while they last more than [MIN_URL_VALIDITY]; the others are asked and stored, each photo
     * once per game. Photos Mapillary no longer publishes are left out. When Mapillary can't be asked, only
     * photos with a stored URL are left.
     */
    private inner class UrlLookup(private val now: Instant) {
        private val urls = HashMap<ObjectId, PhotoUrl>()
        private val asked = HashSet<ObjectId>()
        private var mapillaryAnswers = true

        fun loadable(photos: List<SchneaggguessPhoto>): List<PickedPhoto> {
            photos.forEach { photo -> photo.storedUrl()?.let { urls[photo.id] = it } }
            val stale = photos.filter { it.id !in urls && it.id !in asked }
            if (stale.isNotEmpty() && mapillaryAnswers) ask(stale)
            return photos.mapNotNull { photo -> urls[photo.id]?.let { PickedPhoto(photo, it) } }
        }

        private fun ask(photos: List<SchneaggguessPhoto>) {
            val fetched = mapillaryClient.photoUrls(photos.map { it.imageId })
            if (fetched == null) {
                mapillaryAnswers = false
                return
            }
            photos.mapTo(asked) { it.id }
            val renewed = photos.mapNotNull { photo -> fetched[photo.imageId]?.let { photo.id to it } }.toMap()
            photoUpdates.storeUrls(renewed, checkedAt = now)
            urls += renewed
        }

        private fun SchneaggguessPhoto.storedUrl(): PhotoUrl? {
            val url = url ?: return null
            val expiresAt = urlExpiresAt?.takeIf { it > now + MIN_URL_VALIDITY } ?: return null
            return PhotoUrl(url, expiresAt)
        }
    }

    private fun SchneaggguessPhoto.position() = LatLong(lat, long)

    companion object {
        const val ROUNDS = 5
        const val MIN_DISTANCE_METERS = 200.0

        private val BEST_KIND_FIRST = compareBy<SchneaggguessPhoto> { it.content }.thenByDescending { it.panorama }

        // A game is played within minutes, but may be resumed later the same day
        val MIN_URL_VALIDITY = 1.days
    }
}
