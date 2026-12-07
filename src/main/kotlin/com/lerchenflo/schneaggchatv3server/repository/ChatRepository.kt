package com.lerchenflo.schneaggchatv3server.repository

import com.lerchenflo.schneaggchatv3server.chat.model.Chat
import org.bson.types.ObjectId
import org.springframework.data.mongodb.repository.MongoRepository
import kotlin.time.Instant

interface ChatRepository : MongoRepository<Chat, ObjectId> {
    fun findByIdAndDeletedFalse(id: ObjectId): Chat?
    fun findByIdInAndDeletedFalse(ids: Collection<ObjectId>): List<Chat>

    /** DIRECT chats only (GROUP chats have no pairKey), deleted or not. */
    fun findByPairKey(pairKey: String): Chat?

    /** Only GROUP chats carry an expiry. */
    fun findByDeletedFalseAndExpiresAtBefore(before: Instant): List<Chat>
}
