package com.lerchenflo.schneaggchatv3server.hobbies

import com.lerchenflo.schneaggchatv3server.hobbies.model.Hobby
import com.lerchenflo.schneaggchatv3server.repository.HobbyRepository
import org.springframework.data.mongodb.core.MongoTemplate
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
        val query = Query().apply { fields().include("_id", "deleted") }
        return mongoTemplate.find(query, Hobby::class.java).associate { it.id to it.deleted }
    }

    fun insertAll(hobbies: List<Hobby>): List<Hobby> = hobbyRepository.insert(hobbies)
}
