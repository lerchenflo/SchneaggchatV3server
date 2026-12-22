package com.lerchenflo.schneaggchatv3server.repository

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import org.bson.types.ObjectId
import org.springframework.data.mongodb.repository.MongoRepository

interface SchneaggguessPhotoRepository : MongoRepository<SchneaggguessPhoto, ObjectId> {
    fun findByRegionId(regionId: String): List<SchneaggguessPhoto>

    fun countByRegionId(regionId: String): Long
}
