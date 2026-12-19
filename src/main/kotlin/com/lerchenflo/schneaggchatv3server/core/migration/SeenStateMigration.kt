package com.lerchenflo.schneaggchatv3server.core.migration

import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.mongodb.client.model.Filters
import org.bson.Document
import org.springframework.beans.factory.InitializingBean
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.stereotype.Component

/**
 * Moves `settings.lastContributePopupShown` and `settings.lastDismissedAnnouncementId` of every account
 * into `settings.seen` (docs/already-seen-sync-plan.md). Where both places hold a value, the higher one stays.
 *
 * - Runs while the Spring context starts ([InitializingBean]), before the first request.
 * - Adding the new and removing the old fields is one update per account, so an interrupted run loses
 *   nothing and the next start continues with the accounts still missing.
 * - Needs no marker in `migrations`: without the old fields there is nothing to do.
 *
 * Remove this class once it ran on production.
 */
@Component
class SeenStateMigration(
    private val mongoTemplate: MongoTemplate,
) : InitializingBean {

    override fun afterPropertiesSet() {
        val moved = mongoTemplate.db.getCollection("users").updateMany(
            Filters.or(FIELDS.map { Filters.exists("settings.$it") }),
            listOf(
                Document("\$set", Document(FIELDS.associate { "settings.seen.$it" to higherOfBoth(it) })),
                Document("\$unset", FIELDS.map { "settings.$it" }),
            ),
        ).modifiedCount
        if (moved > 0) AppLogger.success("Seen state migration: done, $moved accounts", tag = "seenstatemigration")
    }

    /** `$max` skips a missing field, the 0 is the default of both. */
    private fun higherOfBoth(field: String) = Document("\$max", listOf("\$settings.seen.$field", "\$settings.$field", 0L))

    private companion object {
        val FIELDS = listOf("lastContributePopupShown", "lastDismissedAnnouncementId")
    }
}
