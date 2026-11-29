package com.lerchenflo.schneaggchatv3server.hobbies

import com.lerchenflo.schneaggchatv3server.hobbies.model.Hobby
import com.lerchenflo.schneaggchatv3server.repository.HobbyRepository
import org.bson.Document
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.stereotype.Service

/** Owns the hobby catalog repository; every read and write of the `hobbies` collection goes through here. */
@Service
class HobbyLookupService(
    private val hobbyRepository: HobbyRepository,
    private val mongoTemplate: MongoTemplate,
) {

    /** Id -> deleted flag of every entry, tombstones included (a deleted seed must not come back). */
    fun findAllIdsWithDeleted(): Map<String, Boolean> {
        // Raw documents: a projection can not be read into Hobby, its required fields would be missing
        val query = Query().apply { fields().include("_id", "deleted") }
        return mongoTemplate.find(query, Document::class.java, COLLECTION)
            .associate { it.getString("_id") to (it.getBoolean("deleted") ?: false) }
    }

    fun insertAll(hobbies: List<Hobby>): List<Hobby> = hobbyRepository.insert(hobbies)

    /**
     * Entries with a version in (since, watermark], oldest first, at most [limit] of them.
     * With [includeDeleted] false (a first sync) tombstones are left out: there is nothing to delete yet.
     */
    fun findChangedSince(since: Long, watermark: Long, limit: Int, includeDeleted: Boolean): List<Hobby> {
        val criteria = Criteria.where("version").gt(since).lte(watermark)
        if (!includeDeleted) criteria.and("deleted").`is`(false)

        val query = Query(criteria)
            .with(Sort.by(Sort.Direction.ASC, "version"))
            .limit(limit)
        return mongoTemplate.find(query, Hobby::class.java)
    }

    private companion object {
        const val COLLECTION = "hobbies"
    }
}
