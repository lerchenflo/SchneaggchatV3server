package com.lerchenflo.schneaggchatv3server.schneaggmap

import com.lerchenflo.schneaggchatv3server.repository.MapEntryRepository
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.MapEntry
import com.lerchenflo.schneaggchatv3server.util.SyncCollection
import com.lerchenflo.schneaggchatv3server.util.VersionCounterService
import org.bson.types.ObjectId
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.stereotype.Service

/**
 * Owns the `map_entries` collection. Every write goes through [insertAll] or [saveIfUnchanged], so each
 * change gets its own [MapEntry.version] and no parallel change is overwritten.
 */
@Service
class MapEntryLookupService(
    private val mapEntryRepository: MapEntryRepository,
    private val mongoTemplate: MongoTemplate,
    private val versionCounterService: VersionCounterService,
) {

    /** Null for an unknown id. Deleted entries are returned too, callers check [MapEntry.deleted]. */
    fun findById(id: ObjectId): MapEntry? = mapEntryRepository.findById(id).orElse(null)

    /** Deleted entries included. */
    fun findAllById(ids: Collection<ObjectId>): List<MapEntry> = mapEntryRepository.findAllById(ids)

    /** Entries of the seed, deleted ones included (a deleted seed must not be inserted again). */
    fun findSeeded(): List<MapEntry> = mapEntryRepository.findBySeedKeyNotNull()

    /** Every version up to this one is written, see [VersionCounterService.safeWatermark]. */
    fun syncWatermark(): Long = versionCounterService.safeWatermark(SyncCollection.MAP)

    /**
     * Entries with a version in (since, watermark], oldest change first, at most [limit] of them.
     * With [includeDeleted] false (a first sync) tombstones are left out: there is nothing to delete yet.
     */
    fun findChangedSince(since: Long, watermark: Long, limit: Int, includeDeleted: Boolean): List<MapEntry> {
        val criteria = Criteria.where("version").gt(since).lte(watermark)
        if (!includeDeleted) criteria.and("deleted").`is`(false)

        val query = Query(criteria)
            .with(Sort.by(Sort.Direction.ASC, "version"))
            .limit(limit)
        return mongoTemplate.find(query, MapEntry::class.java)
    }

    fun insertAll(entries: List<MapEntry>): List<MapEntry> {
        if (entries.isEmpty()) return emptyList()
        return versionCounterService.withVersions(SyncCollection.MAP, entries.size) { versions ->
            mapEntryRepository.insert(entries.zip(versions) { entry, version -> entry.copy(version = version) })
        }
    }

    /**
     * Writes [changed] with a new version, unless another request changed the entry since [read] was
     * read. The caller retries through `withOptimisticRetry` and starts again from a fresh read.
     */
    fun saveIfUnchanged(read: MapEntry, changed: MapEntry): MapEntry {
        // An entry stored without a version is read as 0: null also matches the missing field
        val versionRead = Criteria.where("version").let {
            if (read.version == 0L) it.`in`(listOf(0L, null)) else it.`is`(read.version)
        }
        val query = Query(Criteria.where("_id").`is`(read.id)).addCriteria(versionRead)

        return versionCounterService.withVersion(SyncCollection.MAP) { version ->
            val saved = changed.copy(version = version)
            if (mongoTemplate.replace(query, saved).matchedCount == 0L) {
                throw OptimisticLockingFailureException("Map entry was modified by another request")
            }
            saved
        }
    }
}
