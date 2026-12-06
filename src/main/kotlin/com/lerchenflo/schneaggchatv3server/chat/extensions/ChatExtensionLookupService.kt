package com.lerchenflo.schneaggchatv3server.chat.extensions

import com.lerchenflo.schneaggchatv3server.chat.extensions.model.ChatExtension
import com.lerchenflo.schneaggchatv3server.repository.ChatExtensionRepository
import org.bson.types.ObjectId
import org.springframework.stereotype.Service

/** Owns [ChatExtensionRepository]; other features read and delete chat extensions through here. */
@Service
class ChatExtensionLookupService(
    private val chatExtensionRepository: ChatExtensionRepository,
) {
    /** The extension, or null when it does not exist or is soft-deleted. */
    fun findActive(extensionId: ObjectId): ChatExtension? {
        return chatExtensionRepository.findByIdAndDeletedFalse(extensionId)
    }

    fun findActiveByChats(chatIds: List<ObjectId>): List<ChatExtension> {
        if (chatIds.isEmpty()) return emptyList()
        return chatExtensionRepository.findByChatIdInAndDeletedFalse(chatIds)
    }

    fun save(extension: ChatExtension): ChatExtension {
        return chatExtensionRepository.save(extension)
    }

    /**
     * Hard-deletes every extension of a deleted chat, soft-deleted ones included. Clients drop them
     * as unknown ids on their next /chatextensions/sync.
     */
    fun deleteAllChatExtensions(chatId: ObjectId) {
        chatExtensionRepository.deleteByChatId(chatId)
    }
}
