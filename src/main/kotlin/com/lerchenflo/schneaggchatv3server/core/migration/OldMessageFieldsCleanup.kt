package com.lerchenflo.schneaggchatv3server.core.migration

import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Updates
import org.springframework.beans.factory.InitializingBean
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.stereotype.Component

/**
 * Removes `receiverId`, `groupMessage` and `legacySenderId` from the stored messages: the fields of the
 * old addressing, which the chat-based migration (3.1.0) kept so a wrong step could be repaired.
 * Nothing reads them any more, and [com.lerchenflo.schneaggchatv3server.message.messagemodel.Message]
 * no longer maps them.
 *
 * - Runs while the Spring context starts ([InitializingBean]), before the first request.
 * - Needs no marker in `migrations`: without the old fields there is nothing to do.
 *
 * Remove this class once it ran on production (Todo.md, one-shot startup migrations).
 */
@Component
class OldMessageFieldsCleanup(
    private val mongoTemplate: MongoTemplate,
) : InitializingBean {

    override fun afterPropertiesSet() {
        val cleaned = mongoTemplate.db.getCollection("messages").updateMany(
            Filters.or(FIELDS.map { Filters.exists(it) }),
            Updates.combine(FIELDS.map { Updates.unset(it) }),
        ).modifiedCount
        if (cleaned > 0) AppLogger.success("Old message fields: removed from $cleaned messages", tag = "oldmessagefieldscleanup")
    }

    private companion object {
        val FIELDS = listOf("receiverId", "groupMessage", "legacySenderId")
    }
}
