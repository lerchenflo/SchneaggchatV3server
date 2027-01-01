@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.chat.extensions.model

import org.bson.types.ObjectId
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.annotation.Version
import org.springframework.data.mongodb.core.index.Indexed
import org.springframework.data.mongodb.core.mapping.Document
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * One extension instance of a chat (a split "Italien 2026", a quote collection, ...). A chat can
 * have any number of them, also several of the same [type]. The items are embedded, the same way
 * MapEntry.locationData is.
 *
 * [updatedAt] is the sync timestamp (id/timestamp diff, see ChatExtensionService.extensionSync), so
 * every item write must bump it as well.
 */
@Document("chats_extensions")
@TypeAlias("chatextension")
data class ChatExtension(
    @Id val id: ObjectId = ObjectId(),

    /** The DIRECT or GROUP chat it belongs to. */
    @Indexed //Index for the sync query over all chats of a user
    val chatId: ObjectId,

    val type: ChatExtensionType,
    val title: String,
    val settings: ExtensionSettings,

    val items: List<ChatExtensionItem> = emptyList(),

    val createdBy: ObjectId,
    val createdAt: Instant,

    val updatedBy: ObjectId,
    val updatedAt: Instant,

    val deleted: Boolean = false,

    /** Optimistic locking: every write is load-modify-save inside withOptimisticRetry. */
    @Version val version: Long? = null,
)
