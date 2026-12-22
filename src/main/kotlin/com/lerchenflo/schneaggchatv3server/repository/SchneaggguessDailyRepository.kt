package com.lerchenflo.schneaggchatv3server.repository

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDaily
import org.bson.types.ObjectId
import org.springframework.data.mongodb.repository.MongoRepository

interface SchneaggguessDailyRepository : MongoRepository<SchneaggguessDaily, ObjectId> {
    fun findByDay(day: Long): SchneaggguessDaily?
}
