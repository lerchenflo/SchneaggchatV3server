package com.lerchenflo.schneaggchatv3server.games.schneaggguess.model

import org.bson.types.ObjectId
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.index.CompoundIndex
import org.springframework.data.mongodb.core.mapping.Document
import kotlin.time.Instant

/**
 * A Mapillary photo a game in [regionId] may show. The same image can be in the pools of several
 * regions (Dornbirn, its district, Vorarlberg). Photo URLs are never stored: they expire.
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
    val addedAt: Instant,
    /** Last time Mapillary still published it. */
    val lastCheckedAt: Instant,
)
