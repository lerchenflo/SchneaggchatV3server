package com.lerchenflo.schneaggchatv3server.tags

import com.lerchenflo.schneaggchatv3server.tags.model.Tag
import com.lerchenflo.schneaggchatv3server.repository.TagRepository
import org.bson.Document
import org.bson.types.ObjectId
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.stereotype.Service

/** Owns the tag catalog repository; every read and write of the `tags` collection goes through here. */
@Service
class TagLookupService(
    private val tagRepository: TagRepository,
    private val mongoTemplate: MongoTemplate,
) {

    /** Id -> deleted flag of every entry, tombstones included (a deleted seed must not come back). */
    fun findAllIdsWithDeleted(): Map<String, Boolean> {
        // Raw documents: a projection can not be read into Tag, its required fields would be missing
        val query = Query().apply { fields().include("_id", "deleted") }
        return mongoTemplate.find(query, Document::class.java, COLLECTION)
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

    /**
     * Every live tag's group (the root of its parent chain), keyed by tag id; groups themselves are
     * left out, as are tags with a broken parent chain.
     */
    fun findGroupOfEachTag(): Map<String, Tag> {
        val live = findAllLive().associateBy { it.id }
        val result = HashMap<String, Tag>()
        live.values.filter { it.parentId != null }.forEach { tag ->
            var current = tag
            repeat(MAX_DEPTH) {
                current = live[current.parentId] ?: return@forEach
                if (current.parentId == null) {
                    result[tag.id] = current
                    return@forEach
                }
            }
        }
        return result
    }

    /** Entries [userId] created since [sinceEpochSeconds], deleted ones included (for the daily create limit). */
    fun countCreatedBy(userId: ObjectId, sinceEpochSeconds: Long): Long = mongoTemplate.count(
        Query(Criteria.where("createdBy").`is`(userId).and("createdAt.epochSeconds").gte(sinceEpochSeconds)),
        Tag::class.java,
    )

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

    private companion object {
        const val COLLECTION = "tags"
        const val MAX_DEPTH = 20
    }
}
