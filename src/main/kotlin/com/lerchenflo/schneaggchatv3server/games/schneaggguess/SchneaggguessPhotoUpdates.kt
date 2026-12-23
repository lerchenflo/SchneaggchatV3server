package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.PhotoUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessSeen
import org.bson.Document
import org.bson.types.ObjectId
import org.springframework.data.mongodb.core.BulkOperations
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.Update
import org.springframework.stereotype.Component
import kotlin.time.Instant

/**
 * Field updates on pool photos (S3, S15). The weekly pool refresh and game starts write the same
 * documents at the same time, so nothing here replaces a whole document.
 */
@Component
class SchneaggguessPhotoUpdates(private val mongoTemplate: MongoTemplate) {

    /** Fresh URLs from Mapillary, which also means the photos are still published at [checkedAt]. */
    fun storeUrls(urls: Map<ObjectId, PhotoUrl>, checkedAt: Instant) {
        if (urls.isEmpty()) return
        val bulk = mongoTemplate.bulkOps(BulkOperations.BulkMode.UNORDERED, SchneaggguessPhoto::class.java)
        urls.forEach { (photoId, url) ->
            bulk.updateOne(
                Query(Criteria.where("_id").`is`(photoId)),
                Update().set("url", url.url).set("urlExpiresAt", url.expiresAt).set("lastCheckedAt", checkedAt),
            )
        }
        bulk.execute()
    }

    fun markSeen(photoIds: Collection<ObjectId>, userId: ObjectId, at: Instant) = markSeenByAll(photoIds, listOf(userId), at)

    /** Keeps one entry per player and photo, the latest. */
    fun markSeenByAll(photoIds: Collection<ObjectId>, userIds: Collection<ObjectId>, at: Instant) {
        val photos = Query(Criteria.where("_id").`in`(photoIds))
        // MongoDB refuses $pull and $push on the same array in one update
        mongoTemplate.updateMulti(photos, Update().pull("seenBy", Document("userId", Document("\$in", userIds))), SchneaggguessPhoto::class.java)
        val seen = userIds.map { SchneaggguessSeen(it, at) }.toTypedArray()
        mongoTemplate.updateMulti(photos, Update().push("seenBy").each(*seen), SchneaggguessPhoto::class.java)
    }

    fun forgetSeenBefore(regionId: String, cutoff: Instant) {
        mongoTemplate.updateMulti(
            Query(Criteria.where("regionId").`is`(regionId)),
            Update().pull("seenBy", Document("at.epochSeconds", Document("\$lt", cutoff.epochSeconds))),
            SchneaggguessPhoto::class.java,
        )
    }

    fun forgetPlayer(userId: ObjectId) {
        mongoTemplate.updateMulti(
            Query(Criteria.where("seenBy.userId").`is`(userId)),
            Update().pull("seenBy", Document("userId", userId)),
            SchneaggguessPhoto::class.java,
        )
    }
}
