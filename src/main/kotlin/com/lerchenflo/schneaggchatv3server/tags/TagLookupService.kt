package com.lerchenflo.schneaggchatv3server.tags

import com.lerchenflo.schneaggchatv3server.tags.model.Tag
import com.lerchenflo.schneaggchatv3server.repository.TagRepository
import org.bson.Document
import org.bson.types.ObjectId
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.getCollectionName
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.stereotype.Service

/** Owns the tag catalog repository; every read and write of the `tags` collection goes through here. */
@Service
class TagLookupService(
    private val tagRepository: TagRepository,
    private val mongoTemplate: MongoTemplate,
) {

    /**
     * Id -> deleted flag of every entry, tombstones included (a deleted seed must not come back).
     * Keywords: tags, ids, deleted, tombstones, seed, all
     */
    fun findAllIdsWithDeleted(): Map<String, Boolean> {
        // Raw documents: a projection can not be read into Tag, its required fields would be missing
        val query = Query().apply { fields().include("_id", "deleted") }
        return mongoTemplate.find(query, Document::class.java, mongoTemplate.getCollectionName<Tag>())
            .associate { it.getString("_id") to (it.getBoolean("deleted") ?: false) }
    }

    fun insertAll(tags: List<Tag>): List<Tag> = tagRepository.insert(tags)

    fun insert(tag: Tag): Tag = tagRepository.insert(tag)

    fun save(tag: Tag): Tag = tagRepository.save(tag)

    fun saveAll(tags: List<Tag>): List<Tag> = tagRepository.saveAll(tags)

    /** Every entry, tombstones included (admin page). */
    fun findAll(): List<Tag> = tagRepository.findAll()

    /** Null for an unknown id. Tombstones are returned too, callers check [Tag.deleted]. */
    fun findById(id: String): Tag? = tagRepository.findById(id).orElse(null)

    /** Every live entry, categories included. The catalog is small (a few hundred entries). */
    fun findAllLive(): List<Tag> = mongoTemplate.find(Query(Criteria.where("deleted").`is`(false)), Tag::class.java)

    /** The live catalog as a [TagCatalog], for the tree walks of the tag rules. */
    fun loadCatalog(): TagCatalog = TagCatalog(findAllLive())

    /**
     * Tags [userId] created in the app since [sinceEpochSeconds], deleted ones included (for the daily create
     * limit). Only those have an ObjectId as id: the slug entries of the seed (stored under the first admin or
     * the testaccount) and of the admin page do not count.
     * Keywords: tags, count, created, user, daily, limit
     */
    fun countCreatedInApp(userId: ObjectId, sinceEpochSeconds: Long): Int {
        val query = Query(Criteria.where("createdBy").`is`(userId).and("createdAt.epochSeconds").gte(sinceEpochSeconds))
            .apply { fields().include("_id") }
        return mongoTemplate.find(query, Document::class.java, mongoTemplate.getCollectionName<Tag>()).count { ObjectId.isValid(it.getString("_id")) }
    }

    /**
     * Entries with a version in (since, watermark], oldest first, at most [limit] of them.
     * With [includeDeleted] false (a first sync) tombstones are left out: there is nothing to delete yet.
     */
    fun findChangedSince(since: Long, watermark: Long, limit: Int, includeDeleted: Boolean): List<Tag> {
        val criteria = Criteria.where("version").gt(since).lte(watermark)
        if (!includeDeleted) criteria.and("deleted").`is`(false)

        val query = Query(criteria)
            .with(Sort.by(Sort.Direction.ASC, "version"))
            .limit(limit)
        return mongoTemplate.find(query, Tag::class.java)
    }
}
