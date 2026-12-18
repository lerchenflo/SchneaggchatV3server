package com.lerchenflo.schneaggchatv3server.core.migration

import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.SyncCollection
import com.lerchenflo.schneaggchatv3server.util.VersionCounterService
import com.mongodb.client.MongoCollection
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Projections
import com.mongodb.client.model.Sorts
import com.mongodb.client.model.UpdateOneModel
import com.mongodb.client.model.Updates
import org.bson.Document
import org.bson.types.ObjectId
import org.springframework.beans.factory.InitializingBean
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.stereotype.Component
import kotlin.time.Clock

/**
 * Gives every map entry stored before the version sync its first `version`, deleted ones included,
 * once (docs/map-version-sync-plan.md). Without one `/map/sync` never hands an entry out.
 *
 * - Runs while the Spring context starts ([InitializingBean]), before the first request.
 * - Adds only the number, every other field stays as it is.
 * - An interrupted run leaves no marker: the next start continues with the entries still missing.
 * - With the marker `migrations{_id: "map_entry_version_v1"}` it never runs again, so entries added
 *   by hand need their own number.
 *
 * Remove this class once it ran on production.
 */
@Component
class MapEntryVersionMigration(
    private val mongoTemplate: MongoTemplate,
    private val versionCounterService: VersionCounterService,
) : InitializingBean {

    private val markers: MongoCollection<Document> get() = mongoTemplate.db.getCollection("migrations")
    private val entries: MongoCollection<Document> get() = mongoTemplate.db.getCollection("map_entries")

    /** Null also matches the missing field. 0 is what the model reads for both. */
    private val withoutVersion = Filters.`in`("version", listOf(null, 0L))

    override fun afterPropertiesSet() {
        if (markers.find(Filters.eq("_id", MARKER_ID)).first() != null) return

        val ids = entries.find(withoutVersion)
            .projection(Projections.include("_id"))
            .sort(Sorts.ascending("_id"))
            .map { it.getObjectId("_id") }
            .toList()
        if (ids.isNotEmpty()) addVersions(ids)

        val left = entries.countDocuments(withoutVersion)
        check(left == 0L) { "Map entry version migration: $left entries still have no version, marker not written" }

        markers.insertOne(Document("_id", MARKER_ID).append("finishedAt", Clock.System.now().toEpochMilliseconds()))
        AppLogger.success("Map entry version migration: done, ${ids.size} entries numbered", tag = "mapentryversionmigration")
    }

    private fun addVersions(ids: List<ObjectId>) {
        versionCounterService.withVersions(SyncCollection.MAP, ids.size) { versions ->
            entries.bulkWrite(
                ids.zip(versions) { id, version ->
                    UpdateOneModel<Document>(Filters.eq("_id", id), Updates.set("version", version))
                }
            )
        }
    }

    private companion object {
        const val MARKER_ID = "map_entry_version_v1"
    }
}
