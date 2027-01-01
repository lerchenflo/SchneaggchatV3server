package com.lerchenflo.schneaggchatv3server.core.migration

import com.lerchenflo.schneaggchatv3server.authentication.model.RefreshToken
import com.lerchenflo.schneaggchatv3server.chat.extensions.model.ChatExtension
import com.lerchenflo.schneaggchatv3server.chat.model.ChatMember
import com.lerchenflo.schneaggchatv3server.games.model.GameScore
import com.lerchenflo.schneaggchatv3server.monitoring.model.AppLog
import com.lerchenflo.schneaggchatv3server.monitoring.model.RequestCount
import com.lerchenflo.schneaggchatv3server.notifications.websocket.connectiontimelogger.model.ConnectionLogEntry
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.MapEntryVersion
import com.lerchenflo.schneaggchatv3server.schneaggmap.userlocations.model.UserLocation
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.Friendship
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.FriendshipSetting
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.Log
import com.lerchenflo.schneaggchatv3server.util.VersionCounter
import com.lerchenflo.schneaggchatv3server.website.donations.model.Donation
import com.lerchenflo.schneaggchatv3server.website.faq.model.FaqEntry
import com.mongodb.MongoNamespace
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Updates
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.index.MongoPersistentEntityIndexResolver
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.data.mongodb.core.mapping.MongoPersistentEntity
import org.springframework.stereotype.Component
import kotlin.reflect.KClass
import org.bson.Document as BsonDocument

/**
 * Gives the collections their names that start with their feature (`docs/database-names-plan.md`, 3.1.3). Needs no marker:
 * without a collection under an old name there is nothing to rename. An error stops the start, because a server with
 * empty collections would log everybody out.
 *
 * Runs as soon as the [MongoTemplate] exists, before any other bean can get it. Later is too late:
 * [com.lerchenflo.schneaggchatv3server.util.LoggingService] stores a row while it is created, and a rename onto a
 * collection with rows fails.
 *
 * Also deletes the two collections left over from earlier versions that no code uses ([deleteLeftovers]).
 *
 * Remove this class once it ran on production (Todo.md, one-shot startup migrations).
 */
@Component
class CollectionRenames : BeanPostProcessor {

    private lateinit var mongoTemplate: MongoTemplate
    private val db by lazy { mongoTemplate.db }

    override fun postProcessAfterInitialization(bean: Any, beanName: String): Any {
        if (bean is MongoTemplate) {
            mongoTemplate = bean
            migrate()
        }
        return bean
    }

    /**
     * Renames the collections that still have an old name, then deletes the leftovers. In this order, because
     * server 3.1.2 needs the markers in `migrations`, and it can only come back as long as nothing was renamed.
     * Keywords: migration, rename, delete, collections, start, database
     */
    private fun migrate() {
        val existing = db.listCollectionNames().toSet()
        val toRename = OLD_NAMES.filterKeys { it in existing }
        if (toRename.isNotEmpty()) renameAll(toRename, existing)
        deleteLeftovers()
        if (toRename.isNotEmpty()) reportUnknown()
    }

    /**
     * Class names first, then the renames.
     * Keywords: migration, rename, collections, class, alias
     */
    private fun renameAll(toRename: Map<String, KClass<*>>, existing: Set<String>) {
        // The renames come last: an interrupted start finds the old names again and repeats everything before them
        storedEntities().forEach { shortenClassNames(it, existing) }
        existing.forEach(::reportNestedClassNames)
        toRename.forEach { [oldName, type] -> rename(oldName, type) }
    }

    /**
     * What Spring knows about every class with a collection of its own.
     * Keywords: entities, classes, collections, mapping, list
     */
    private fun storedEntities(): List<MongoPersistentEntity<*>> = mongoTemplate.converter.mappingContext.persistentEntities
        .filterIsInstance<MongoPersistentEntity<*>>()
        .filter { it.isAnnotationPresent(Document::class.java) }

    /**
     * Deletes the markers of startup migrations that are no longer in the code, and the map subtypes of an early
     * version, those only when empty: what production has in there nobody has looked at.
     * Keywords: delete, drop, unused, leftover, collection, migration
     */
    private fun deleteLeftovers() {
        val existing = db.listCollectionNames().toSet()
        if ("migrations" in existing) delete("migrations")
        if ("map_subtypes" in existing && db.getCollection("map_subtypes").find().first() == null) delete("map_subtypes")
    }

    /**
     * Deletes a collection with all its rows.
     * Keywords: delete, drop, collection, rows, log
     */
    private fun delete(name: String) {
        val rows = db.getCollection(name).countDocuments()
        db.getCollection(name).drop()
        AppLogger.success("Collection $name ($rows rows) deleted, no code uses it", tag = TAG)
    }

    /**
     * Rows of [entity] stored before its type had an alias hold the full class name, they get the alias.
     * Keywords: migration, class, alias, type, shorten, rows
     */
    private fun shortenClassNames(entity: MongoPersistentEntity<*>, existing: Set<String>) {
        val names = OLD_NAMES.filterValues { it.java == entity.type }.keys + entity.collection
        names.filter { it in existing }.forEach { name ->
            val changed = db.getCollection(name).updateMany(
                Filters.regex("_class", "^" + Regex.escape(OWN_PACKAGE)),
                Updates.set("_class", entity.typeAlias.value.toString()),
            ).modifiedCount
            if (changed > 0) AppLogger.success("Collection $name: $changed full class names replaced", tag = TAG)
        }
    }

    /**
     * Logs full class names inside the rows of a collection: field, class name and count, never content.
     * Keywords: migration, class, nested, report, log, rows
     */
    private fun reportNestedClassNames(collection: String) {
        val found = HashMap<String, Int>()
        db.getCollection(collection).find().forEach { row -> row.forEach { (key, value) -> collectClassNames(value, key, found) } }
        found.forEach { (place, count) -> AppLogger.warn("Collection $collection: full class name deeper in a row, $count times at $place", tag = TAG) }
    }

    /**
     * Counts every full class name in [value] and below it into [found], by field and name.
     * Keywords: class, nested, walk, recursive, count
     */
    private fun collectClassNames(value: Any?, path: String, found: MutableMap<String, Int>) {
        when (value) {
            is BsonDocument -> value.forEach { (key, child) ->
                if (key == "_class" && child is String && child.startsWith(OWN_PACKAGE)) found.merge("$path: $child", 1, Int::plus)
                else collectClassNames(child, "$path.$key", found)
            }
            is List<*> -> value.forEach { collectClassNames(it, path, found) }
        }
    }

    /**
     * Moves a collection with its rows and indexes to the name of [type]. Spring has created the new one already at
     * this point, empty. One with rows is never dropped: then the rename fails and the server does not start.
     * Keywords: migration, rename, collection, move, index
     */
    private fun rename(oldName: String, type: KClass<*>) {
        val newName = mongoTemplate.getCollectionName(type.java)
        db.getCollection(newName).run { if (find().first() == null) drop() }
        db.getCollection(oldName).renameCollection(MongoNamespace(db.name, newName))

        // An index that is new in this version was only on the dropped one
        val indexes = mongoTemplate.indexOps(type.java)
        MongoPersistentEntityIndexResolver(mongoTemplate.converter.mappingContext).resolveIndexFor(type.java).forEach { indexes.createIndex(it) }
        AppLogger.success("Collection $oldName is now $newName", tag = TAG)
    }

    /**
     * Logs the collections no class belongs to, left over from earlier versions. Deletes nothing.
     * Keywords: collection, unknown, unused, leftover, report
     */
    private fun reportUnknown() {
        val known = storedEntities().map { it.collection }.toSet()
        db.listCollectionNames().filter { it !in known && !it.startsWith("system.") }.forEach {
            AppLogger.warn("Collection $it (${db.getCollection(it).estimatedDocumentCount()} rows) is used by no code", tag = TAG)
        }
    }

    private companion object {
        const val TAG = "collection_renames"
        const val OWN_PACKAGE = "com.lerchenflo."

        /** The new name is the one in `@Document` of the class. */
        val OLD_NAMES = mapOf(
            "refreshTokens" to RefreshToken::class,
            "friendships" to Friendship::class,
            "friendship_settings" to FriendshipSetting::class,
            "userlocations" to UserLocation::class,
            "socketconnections" to ConnectionLogEntry::class,
            "app_logs" to AppLog::class,
            "logs" to Log::class,
            "request_counts" to RequestCount::class,
            "counters" to VersionCounter::class,
            "chatmembers" to ChatMember::class,
            "chat_extensions" to ChatExtension::class,
            "gamescores" to GameScore::class,
            "map_entry_versions" to MapEntryVersion::class,
            "faqentries" to FaqEntry::class,
            "donations" to Donation::class,
        )
    }
}
