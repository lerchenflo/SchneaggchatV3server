package com.lerchenflo.schneaggchatv3server.message

import com.lerchenflo.schneaggchatv3server.monitoring.DiskSpaceMonitor
import com.lerchenflo.schneaggchatv3server.util.refuse
import org.bson.types.ObjectId
import org.bson.Document as BsonDocument
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.aggregation.Aggregation
import org.springframework.data.mongodb.core.index.Indexed
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** One picture, voice recording or file somebody sent, kept by [UploadLimitService] as long as it counts. */
@TypeAlias("upload")
@Document("messages_uploads")
data class Upload(
    /** The id of its message. */
    @Id val id: ObjectId,
    @Indexed val userId: ObjectId,
    val bytes: Long,
    val sentAt: Instant,
)

/**
 * Keeps uploads from filling the disk: at most [MAX_BYTES_PER_DAY] per account for pictures, voice and files
 * together, and none at all when the disk is nearly full. [MessageService] asks it before it stores one.
 * The app tells the refusals apart by their status alone, the texts are for the log.
 */
@Service
class UploadLimitService(
    private val mongoTemplate: MongoTemplate,
) {
    companion object {
        const val MAX_BYTES_PER_DAY = 250L * 1024 * 1024
        /** Not an official code, and its constant in Spring is deprecated. 429 is the rate limit: the app tells them apart by the code. */
        const val DAILY_LIMIT_STATUS = 509
        /** The refusals above 500 that are no error of the server. */
        val REFUSAL_STATUSES = setOf(HttpStatus.INSUFFICIENT_STORAGE.value(), DAILY_LIMIT_STATUS)
        const val DAILY_LIMIT = "UPLOAD_DAILY_LIMIT"
        const val STORAGE_FULL = "UPLOAD_STORAGE_FULL"
        /** The last warning mail of [DiskSpaceMonitor] goes out at the same value. */
        val MIN_FREE_BYTES = DiskSpaceMonitor.WARNING_LEVELS_GB.last() * DiskSpaceMonitor.GB
        private val PERIOD = 24.hours
    }

    /**
     * Counts an upload of [bytes] for [userId], or refuses it: 507 [STORAGE_FULL], 509 [DAILY_LIMIT]. Deleting
     * the message later does not give the bytes back (user 2027-01-01). Call [release] when it is not stored after all.
     * Keywords: upload, limit, quota, daily, disk, full, reserve, bytes
     */
    fun reserve(userId: ObjectId, messageId: ObjectId, bytes: Long) {
        if (DiskSpaceMonitor.freeBytes() - bytes < MIN_FREE_BYTES) refuse(HttpStatus.INSUFFICIENT_STORAGE, STORAGE_FULL)

        // Counted first, summed up second: uploads at the same moment see each other and can't exceed the limit together
        mongoTemplate.insert(Upload(id = messageId, userId = userId, bytes = bytes, sentAt = Clock.System.now()))
        if (bytesOfLastDay(userId) > MAX_BYTES_PER_DAY) {
            release(messageId)
            refuse(HttpStatusCode.valueOf(DAILY_LIMIT_STATUS), DAILY_LIMIT)
        }
    }

    /**
     * Takes back an upload that was counted but not stored.
     * Keywords: upload, release, undo, quota, failed
     */
    fun release(messageId: ObjectId) {
        mongoTemplate.remove(Query(Criteria.where("_id").`is`(messageId)), Upload::class.java)
    }

    /**
     * Deletes every hour what no longer counts.
     * Keywords: upload, delete, old, expired, cleanup, schedule
     */
    @Scheduled(fixedDelay = 3_600_000, initialDelay = 60_000)
    fun deleteExpired() {
        mongoTemplate.remove(Query(Criteria.where("sentAt.epochSeconds").lte(periodStart())), Upload::class.java)
    }

    /**
     * What [userId] uploaded in the last 24 hours, in bytes. Summed up by the database, it can be many small ones.
     * Keywords: upload, sum, bytes, day, user, quota
     */
    private fun bytesOfLastDay(userId: ObjectId): Long {
        val aggregation = Aggregation.newAggregation(
            Aggregation.match(Criteria.where("userId").`is`(userId).and("sentAt.epochSeconds").gt(periodStart())),
            Aggregation.group().sum("bytes").`as`("total"),
        )
        val sum = mongoTemplate.aggregate(aggregation, Upload::class.java, BsonDocument::class.java).uniqueMappedResult
        return (sum?.get("total") as? Number)?.toLong() ?: 0
    }

    /**
     * Uploads up to this epoch second no longer count.
     * Keywords: upload, period, day, start, cutoff
     */
    private fun periodStart(): Long = (Clock.System.now() - PERIOD).epochSeconds
}
