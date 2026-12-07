@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.core.migration

import com.lerchenflo.schneaggchatv3server.chat.extensions.model.ChatExtension
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.mongodb.MongoNamespace
import com.mongodb.client.MongoCollection
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Projections
import com.mongodb.client.model.Sorts
import com.mongodb.client.model.UpdateOptions
import com.mongodb.client.model.Updates
import org.bson.Document
import org.springframework.beans.factory.InitializingBean
import org.springframework.context.annotation.DependsOn
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.index.IndexResolver
import org.springframework.stereotype.Component
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Group extensions become chat extensions (docs/CHAT_EXTENSIONS_PLAN.md), once, after
 * [ChatBasedMigration] (the old `ownerId` is a group id, which that migration keeps as the chat id).
 *
 * - Runs while the Spring context starts ([InitializingBean]), before the first request.
 * - Raw documents only: the Kotlin models are already in the new shape.
 * - Every step is idempotent, so a crash just runs it again, and a resumed run ends in the same
 *   state as a clean one: the marker `migrations{_id: "chat_extensions_v1"}` keeps the message
 *   counter of the first start, and the new versions count up from it. `done` is set after the
 *   checks pass; a failed check throws: the server does not start, the log names the check.
 *
 * Remove this class once it ran on production.
 */
@Component
@DependsOn("chatBasedMigration")
class ChatExtensionMigration(
    private val mongoTemplate: MongoTemplate,
) : InitializingBean {

    private val db get() = mongoTemplate.db
    private fun collection(name: String): MongoCollection<Document> = db.getCollection(name)
    private val markers get() = collection("migrations")
    private val extensions get() = collection(NEW_COLLECTION)

    override fun afterPropertiesSet() {
        val marker = markers.find(Filters.eq("_id", MARKER_ID)).first()
        if (marker?.getBoolean("done") == true) return
        val started = System.currentTimeMillis()
        val versionBase = (marker?.get("versionBase") as? Number)?.toLong() ?: messageCounter().also { base ->
            markers.insertOne(Document("_id", MARKER_ID).append("done", false).append("versionBase", base))
        }

        renameCollection()
        val owners = renameOwnerFields()
        recreateIndexes()
        val messages = renameSystemCodes(versionBase)
        val logs = renameLogTypes()
        verify()

        markers.updateOne(
            Filters.eq("_id", MARKER_ID),
            Updates.combine(Updates.set("done", true), Updates.set("finishedAt", Clock.System.now().toEpochMilliseconds())),
        )
        AppLogger.success(
            "Chat extension migration: done in ${System.currentTimeMillis() - started} ms " +
                "($owners extensions, $messages system messages, $logs log rows)",
            tag = TAG,
        )
    }

    /** `group_extensions` -> `chat_extensions`; an empty target made by auto-index-creation is dropped first. */
    private fun renameCollection() {
        if (!mongoTemplate.collectionExists(OLD_COLLECTION)) return
        if (mongoTemplate.collectionExists(NEW_COLLECTION)) {
            check(extensions.countDocuments() == 0L) {
                "Chat extension migration: '$OLD_COLLECTION' and '$NEW_COLLECTION' both hold documents, refusing to rename"
            }
            extensions.drop()
        }
        collection(OLD_COLLECTION).renameCollection(MongoNamespace(db.name, NEW_COLLECTION))
    }

    /** `ownerId` -> `chatId` (same value), `ownerType` gone, the new type alias. */
    private fun renameOwnerFields(): Long {
        val moved = extensions.updateMany(
            Filters.exists("ownerId"),
            Updates.combine(Updates.rename("ownerId", "chatId"), Updates.unset("ownerType")),
        ).modifiedCount
        extensions.updateMany(Filters.exists("ownerType"), Updates.unset("ownerType"))
        extensions.updateMany(Filters.eq("_class", OLD_ALIAS), Updates.set("_class", NEW_ALIAS))
        return moved
    }

    /** The model's indexes (on `chatId`); the renamed collection still carries the old `ownerId` one. */
    private fun recreateIndexes() {
        val ops = mongoTemplate.indexOps(ChatExtension::class.java)
        ops.dropAllIndexes() // all but _id
        IndexResolver.create(mongoTemplate.converter.mappingContext).resolveIndexFor(ChatExtension::class.java).forEach { ops.createIndex(it) }
    }

    /**
     * `GROUP_EXTENSION_*` -> `CHAT_EXTENSION_*` in stored system messages, each with a new `version`
     * above [versionBase] so `/messages/sync` hands the row out again (a safety net: 3.1.0 clients
     * start empty). Rows already renamed by an interrupted run count along (no server wrote one
     * since: the migration runs before the first request), so every row gets the version a clean
     * run gives it. The message counter moves up past the last one.
     */
    private fun renameSystemCodes(versionBase: Long): Long {
        val messages = collection("messages")
        var rank = 0L
        messages.find(Filters.`in`(EVENT_TYPE, CODES.keys + CODES.values))
            .projection(Projections.include("_id", EVENT_TYPE))
            .sort(Sorts.ascending("_id"))
            .forEach { message ->
                rank++
                val code = message.get("systemEvent", Document::class.java)?.getString("eventType")
                messages.updateOne(
                    Filters.eq("_id", message.getObjectId("_id")),
                    Updates.combine(Updates.set(EVENT_TYPE, CODES[code] ?: code), Updates.set("version", versionBase + rank)),
                )
            }
        if (rank > 0) {
            collection(COUNTERS).updateOne(Filters.eq("_id", MESSAGE_COUNTER_ID), Updates.max("seq", versionBase + rank), UpdateOptions().upsert(true))
        }
        return rank
    }

    /** The message version counter now (0 without one). */
    private fun messageCounter(): Long =
        (collection(COUNTERS).find(Filters.eq("_id", MESSAGE_COUNTER_ID)).first()?.get("seq") as? Number)?.toLong() ?: 0L

    /** `GROUP_EXTENSION_*` -> `CHAT_EXTENSION_*` in the logs (admin log viewer, statistics). */
    private fun renameLogTypes(): Long {
        val logs = collection("logs")
        return LOG_TYPES.sumOf { type ->
            logs.updateMany(Filters.eq("logType", "GROUP_$type"), Updates.set("logType", "CHAT_$type")).modifiedCount
        }
    }

    private fun verify() {
        val problems = buildList {
            if (mongoTemplate.collectionExists(OLD_COLLECTION) && collection(OLD_COLLECTION).countDocuments() > 0) add("'$OLD_COLLECTION' still holds documents")
            extensions.countDocuments(Filters.or(Filters.exists("ownerId"), Filters.exists("ownerType"))).let { if (it > 0) add("$it extensions still have ownerId/ownerType") }
            extensions.countDocuments(Filters.exists("chatId", false)).let { if (it > 0) add("$it extensions without chatId") }
            extensions.countDocuments(Filters.eq("_class", OLD_ALIAS)).let { if (it > 0) add("$it extensions with the old type alias") }
            collection("messages").countDocuments(Filters.`in`(EVENT_TYPE, CODES.keys)).let { if (it > 0) add("$it system messages with old codes") }
            collection("logs").countDocuments(Filters.`in`("logType", LOG_TYPES.map { "GROUP_$it" })).let { if (it > 0) add("$it log rows with old types") }
        }
        check(problems.isEmpty()) { "Chat extension migration: check failed, marker not written: ${problems.joinToString("; ")}" }
    }

    private companion object {
        const val MARKER_ID = "chat_extensions_v1"
        const val TAG = "chatextensionmigration"
        const val OLD_COLLECTION = "group_extensions"
        const val NEW_COLLECTION = "chat_extensions"
        const val OLD_ALIAS = "groupextension"
        const val NEW_ALIAS = "chatextension"
        const val EVENT_TYPE = "systemEvent.eventType"
        const val COUNTERS = "counters"
        const val MESSAGE_COUNTER_ID = "messages"
        val CODES = listOf("CREATED", "RENAMED", "DELETED").associate { "GROUP_EXTENSION_$it" to "CHAT_EXTENSION_$it" }
        val LOG_TYPES = listOf("CREATED", "EDITED", "DELETED", "ITEM_CREATED", "ITEM_EDITED", "ITEM_DELETED").map { "EXTENSION_$it" }
    }
}
