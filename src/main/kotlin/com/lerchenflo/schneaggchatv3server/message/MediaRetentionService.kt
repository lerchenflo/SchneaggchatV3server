package com.lerchenflo.schneaggchatv3server.message

import com.lerchenflo.schneaggchatv3server.message.messagemodel.Message
import com.lerchenflo.schneaggchatv3server.message.messagemodel.MessageType
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.SyncCollection
import com.lerchenflo.schneaggchatv3server.util.VersionCounterService
import org.bson.Document
import org.bson.types.ObjectId
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.getCollectionName
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.Update
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

/**
 * Image and voice files are kept [MEDIA_RETENTION] after the message's sendDate, other files only
 * [FILE_RETENTION] (the app says so before sending, its copy stays on the phones). After that only
 * the file is deleted: the message stays (caption, reactions, replies) and gets
 * `mediaExpired = true` with a new version, so `/messages/sync` hands the change to every client.
 * No socket frame or push. Text, poll and system messages are never touched.
 */
@Component
class MediaRetentionService(
    private val mongoTemplate: MongoTemplate,
    private val versionCounterService: VersionCounterService,
    private val messageLookupService: MessageLookupService,
) {
    companion object {
        val MEDIA_RETENTION = 60.days
        val FILE_RETENTION = 5.days
        private const val BATCH_SIZE = 500
    }

    /**
     * Daily at 03:00 Vienna time, so a file stays up to a day longer than its time. The API test sets
     * `MEDIA_RETENTION_CRON` to run it every few seconds.
     * Keywords: expire, delete, old, media, files, retention, schedule
     */
    @Scheduled(cron = "\${media.retention.cron:0 0 3 * * *}", zone = "Europe/Vienna")
    fun expireOldMedia() {
        expireOlderThan(MEDIA_RETENTION, MessageType.IMAGE, MessageType.AUDIO)
        expireOlderThan(FILE_RETENTION, MessageType.FILE)
    }

    /**
     * Expires every message of [types] that was sent longer than [retention] ago.
     * Keywords: expire, delete, old, media, files, retention, age
     */
    private fun expireOlderThan(retention: Duration, vararg types: MessageType) {
        val cutoffSeconds = (Clock.System.now() - retention).epochSeconds
        var lastId: ObjectId? = null
        var expired = 0

        // Paged by _id, so a message whose update fails is skipped instead of being found again forever
        while (true) {
            val criteria = Criteria.where("msgType").`in`(types.map { it.name })
                .and("deleted").`is`(false)
                .and("mediaExpired").ne(true) // messages stored before the field have none
                .and("sendDate.epochSeconds").lt(cutoffSeconds)
            lastId?.let { criteria.and("_id").gt(it) }

            // Raw documents with only the fields needed: a projected Message can't be constructed
            val query = Query(criteria).with(Sort.by(Sort.Direction.ASC, "_id")).limit(BATCH_SIZE)
            query.fields().include("_id", "msgType", "version")
            val batch = mongoTemplate.find(query, Document::class.java, mongoTemplate.getCollectionName<Message>())

            batch.forEach { document ->
                val messageId = document.getObjectId("_id")
                if (expire(messageId, MessageType.valueOf(document.getString("msgType")), (document["version"] as? Number)?.toLong())) expired++
            }

            if (batch.size < BATCH_SIZE) break
            lastId = batch.last().getObjectId("_id")
        }

        if (expired > 0) {
            AppLogger.info("Media retention: removed the files of $expired ${types.joinToString("/")} messages older than $retention", tag = "media_retention")
        }
    }

    /**
     * File first, flag second: if the flag write fails, the next run finds the message again and
     * the file delete is a no-op. The other way round, a failed file delete would leave the file
     * on disk forever.
     * The write is guarded by the [version] read above, like every message write: a change that
     * came in meanwhile (reaction, edit) already holds a higher version, and writing the version
     * reserved here would move the row's version down, so clients past it would never see the
     * flag. A lost race leaves the flag for the next run (the file delete is a no-op then).
     * @return whether the message was marked (false when it was deleted, marked or changed in the meantime)
     * Keywords: expire, mark, delete, media, file, version, message
     */
    private fun expire(messageId: ObjectId, type: MessageType, version: Long?): Boolean {
        messageLookupService.deleteMedia(messageId, type)

        val criteria = Criteria.where("_id").`is`(messageId)
            .and("deleted").`is`(false)
            .and("mediaExpired").ne(true)
        if (version != null) criteria.and("version").`is`(version) else criteria.and("version").exists(false)
        val query = Query(criteria)

        return versionCounterService.withVersion(SyncCollection.MESSAGES) { version ->
            // lastChanged moves too, like on every change of the row
            val update = Update()
                .set("mediaExpired", true)
                .set("lastChanged", Clock.System.now())
                .set("version", version)
            mongoTemplate.updateFirst(query, update, Message::class.java).modifiedCount > 0
        }
    }
}
