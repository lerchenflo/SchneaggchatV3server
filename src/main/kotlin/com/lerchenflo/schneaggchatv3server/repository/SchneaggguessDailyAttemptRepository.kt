package com.lerchenflo.schneaggchatv3server.repository

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyAttempt
import org.bson.types.ObjectId
import org.springframework.data.mongodb.repository.MongoRepository

interface SchneaggguessDailyAttemptRepository : MongoRepository<SchneaggguessDailyAttempt, ObjectId> {
    fun findByUserIdAndDay(userId: ObjectId, day: Long): SchneaggguessDailyAttempt?

    fun findByDayAndUserIdIn(day: Long, userIds: Collection<ObjectId>): List<SchneaggguessDailyAttempt>

    fun deleteByUserId(userId: ObjectId)
}
