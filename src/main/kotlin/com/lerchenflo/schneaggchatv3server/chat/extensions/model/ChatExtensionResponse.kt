package com.lerchenflo.schneaggchatv3server.chat.extensions.model

import com.lerchenflo.schneaggchatv3server.chat.extensions.ExtensionItemData

/** One extension with all its items. Used by every endpoint and the socket. */
data class ChatExtensionResponse(
    val id: String,
    val chatId: String,
    val type: ChatExtensionType,
    val title: String,
    val settings: ExtensionSettings,
    val items: List<ChatExtensionItemResponse>,
    val createdBy: String,
    val createdAt: Long,
    val updatedBy: String,
    val updatedAt: Long,
)

data class ChatExtensionItemResponse(
    val id: String,
    val data: ExtensionItemData,
    val createdBy: String,
    val createdAt: Long,
    val updatedBy: String,
    val updatedAt: Long,
)

data class ChatExtensionSyncResponse(
    val updatedExtensions: List<ChatExtensionResponse>,
    val deletedExtensions: List<String>,
    val moreEntries: Boolean,
)
