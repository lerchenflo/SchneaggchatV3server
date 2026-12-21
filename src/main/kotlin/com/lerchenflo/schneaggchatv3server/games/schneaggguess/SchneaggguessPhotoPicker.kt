package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.PhotoUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoUtils
import org.springframework.stereotype.Component
import kotlin.random.Random
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * Picks the photos of one game, for region games and the daily (S3, S15, S16, S23): photos not used
 * lately first, panoramas before normal ones, each kind in random order; then the ones used longest
 * ago. No two photos of a game are closer than [MIN_DISTANCE_METERS].
 */
@Component
class SchneaggguessPhotoPicker(
    private val mapillaryClient: MapillaryClient,
    private val photoUpdates: SchneaggguessPhotoUpdates,
) {

    /** Replaced in tests. */
    internal var random: Random = Random.Default

    class PickedPhoto(val photo: SchneaggguessPhoto, val url: PhotoUrl)

    /**
     * [lastUsed]: when a photo was last used, null when never; uses up to [usedLatelyBefore] no longer count.
     * Null when fewer than [ROUNDS] photos can be loaded.
     */
    fun pick(
        pool: List<SchneaggguessPhoto>,
        now: Instant,
        usedLatelyBefore: Instant,
        lastUsed: (SchneaggguessPhoto) -> Instant?,
    ): List<PickedPhoto>? = withUrls(order(pool, usedLatelyBefore, lastUsed), now)

    private fun order(
        pool: List<SchneaggguessPhoto>,
        usedLatelyBefore: Instant,
        lastUsed: (SchneaggguessPhoto) -> Instant?,
    ): List<SchneaggguessPhoto> {
        val [usedLately, fresh] = pool.shuffled(random).partition { photo -> lastUsed(photo)?.let { it > usedLatelyBefore } ?: false }
        val ordered = fresh.sortedByDescending { it.panorama } + usedLately.sortedBy(lastUsed)

        val spread = mutableListOf<SchneaggguessPhoto>()
        ordered.forEach { photo ->
            if (spread.none { GeoUtils.haversineMeters(it.position(), photo.position()) < MIN_DISTANCE_METERS }) spread += photo
        }
        return spread
    }

    /**
     * Stored URLs while they last more than [MIN_URL_VALIDITY]; the rest are asked in one call and stored.
     * Photos Mapillary no longer publishes are skipped. When Mapillary can't be asked, only photos with a
     * stored URL are left.
     */
    private fun withUrls(candidates: List<SchneaggguessPhoto>, now: Instant): List<PickedPhoto>? {
        val chosen = mutableListOf<PickedPhoto>()
        var untried = candidates
        var mapillaryAnswers = true
        while (chosen.size < ROUNDS && untried.isNotEmpty()) {
            val batch = untried.take(ROUNDS - chosen.size)
            untried = untried.drop(batch.size)
            val withStoredUrl = batch.mapNotNull { photo -> photo.storedUrl(now)?.let { PickedPhoto(photo, it) } }
            chosen += withStoredUrl
            val stale = batch.filter { photo -> withStoredUrl.none { it.photo.id == photo.id } }
            if (stale.isEmpty() || !mapillaryAnswers) continue

            val fetched = mapillaryClient.photoUrls(stale.map { it.imageId })
            if (fetched == null) {
                mapillaryAnswers = false
                continue
            }
            val renewed = stale.mapNotNull { photo -> fetched[photo.imageId]?.let { PickedPhoto(photo, it) } }
            photoUpdates.storeUrls(renewed.associate { it.photo.id to it.url }, checkedAt = now)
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

    companion object {
        const val ROUNDS = 5
        const val MIN_DISTANCE_METERS = 200.0

        // A game is played within minutes, but may be resumed later the same day
        val MIN_URL_VALIDITY = 1.days
    }
}
