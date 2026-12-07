package com.lerchenflo.schneaggchatv3server.repository

import com.lerchenflo.schneaggchatv3server.chat.extensions.model.ChatExtension
import org.bson.types.ObjectId
import org.springframework.data.mongodb.repository.MongoRepository

interface ChatExtensionRepository : MongoRepository<ChatExtension, ObjectId> {
    fun findByIdAndDeletedFalse(id: ObjectId): ChatExtension?
    fun findByChatIdInAndDeletedFalse(chatIds: List<ObjectId>): List<ChatExtension>
    fun deleteByChatId(chatId: ObjectId)
}
