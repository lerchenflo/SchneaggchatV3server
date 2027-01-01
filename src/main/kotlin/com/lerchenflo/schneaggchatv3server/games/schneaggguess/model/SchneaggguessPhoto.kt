package com.lerchenflo.schneaggchatv3server.games.schneaggguess.model

import org.bson.types.ObjectId
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.index.CompoundIndex
import org.springframework.data.mongodb.core.mapping.Document
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * A Mapillary photo a game in [regionId] may show. The same image can be in the pools of several
 * regions (Dornbirn, its district, Vorarlberg).
 */
@TypeAlias("schneaggguessphoto")
@Document("games_schneaggguess_photos")
@CompoundIndex(name = "region_image_idx", def = "{'regionId': 1, 'imageId': 1}", unique = true)
data class SchneaggguessPhoto(
    @Id val id: ObjectId = ObjectId.get(),
    val regionId: String,
    val imageId: String,
    val lat: Double,
    val long: Double,
    val photographer: String,
    /** A 360° equirectangular image, shown in the app's 3D view. */
    val panorama: Boolean,
    /** Degrees clockwise from north the photo's centre looks to; null when Mapillary has no angle. */
    val compassAngle: Double?,
    /** Also [PhotoContent.UNKNOWN] when Mapillary could not be asked, and for photos stored before 2027. */
    val content: PhotoContent = PhotoContent.UNKNOWN,
    val addedAt: Instant,
    /** Last time Mapillary still published it. */
    val lastCheckedAt: Instant,
    /** Loads without a token until [urlExpiresAt]; renewed by the weekly pool refresh (S3). */
    val url: String? = null,
    val urlExpiresAt: Instant? = null,
    /** Players who got the photo in a game of this region (S15). */
    val seenBy: List<SchneaggguessSeen> = emptyList(),
)

@TypeAlias("schneaggguessseen")
data class SchneaggguessSeen(val userId: ObjectId, val at: Instant) {
    companion object {
        /** A player doesn't get a photo again within this time, while the pool has others (S15). */
        val MEMORY = 30.days
    }
}
