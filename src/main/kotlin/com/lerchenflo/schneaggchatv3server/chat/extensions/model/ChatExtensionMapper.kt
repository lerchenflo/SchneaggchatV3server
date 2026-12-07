@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.chat.extensions.model

import kotlin.time.ExperimentalTime

fun ChatExtension.toChatExtensionResponse(): ChatExtensionResponse = ChatExtensionResponse(
    id = id.toHexString(),
    chatId = chatId.toHexString(),
    type = type,
    title = title,
    settings = settings,
    items = items.map { it.toChatExtensionItemResponse() },
    createdBy = createdBy.toHexString(),
    createdAt = createdAt.toEpochMilliseconds(),
    updatedBy = updatedBy.toHexString(),
    updatedAt = updatedAt.toEpochMilliseconds(),
)

fun ChatExtensionItem.toChatExtensionItemResponse(): ChatExtensionItemResponse = ChatExtensionItemResponse(
    id = id.toHexString(),
    data = data,
    createdBy = createdBy.toHexString(),
    createdAt = createdAt.toEpochMilliseconds(),
    updatedBy = updatedBy.toHexString(),
    updatedAt = updatedAt.toEpochMilliseconds(),
)
