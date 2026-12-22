package com.lerchenflo.schneaggchatv3server.repository

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyAttempt
import org.bson.types.ObjectId
import org.springframework.data.mongodb.repository.MongoRepository

interface SchneaggguessDailyAttemptRepository : MongoRepository<SchneaggguessDailyAttempt, ObjectId> {
    fun findByUserIdAndDay(userId: ObjectId, day: Long): SchneaggguessDailyAttempt?

    fun findByDay(day: Long): List<SchneaggguessDailyAttempt>

    fun deleteByUserId(userId: ObjectId)
}
