package com.lerchenflo.schneaggchatv3server.repository

import com.lerchenflo.schneaggchatv3server.chat.model.ChatMember
import org.bson.types.ObjectId
import org.springframework.data.mongodb.repository.MongoRepository

interface ChatMemberRepository : MongoRepository<ChatMember, ObjectId> {
    fun findByUserId(userId: ObjectId): List<ChatMember>
    fun findByChatId(chatId: ObjectId): List<ChatMember>
    fun findByChatIdIn(chatIds: Collection<ObjectId>): List<ChatMember>
    fun findByChatIdAndUserId(chatId: ObjectId, userId: ObjectId): ChatMember?
    fun deleteByChatIdAndUserId(chatId: ObjectId, userId: ObjectId): Long
}
