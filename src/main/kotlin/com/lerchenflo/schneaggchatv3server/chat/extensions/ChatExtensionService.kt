@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.chat.extensions

import com.lerchenflo.schneaggchatv3server.chat.ChatError
import com.lerchenflo.schneaggchatv3server.chat.ChatLookupService
import com.lerchenflo.schneaggchatv3server.chat.model.ChatRole
import com.lerchenflo.schneaggchatv3server.chat.extensions.model.*
import com.lerchenflo.schneaggchatv3server.chat.model.ChatMember
import com.lerchenflo.schneaggchatv3server.message.messagemodel.SystemEventType
import com.lerchenflo.schneaggchatv3server.message.system.SystemMessageService
import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.UserService
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.LogType
import com.lerchenflo.schneaggchatv3server.util.LoggingService
import com.lerchenflo.schneaggchatv3server.util.requireOrLog
import com.lerchenflo.schneaggchatv3server.util.withOptimisticRetry
import org.bson.types.ObjectId
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Chat extensions (DIRECT and GROUP chats): one document per extension with its items embedded.
 * Every write is a load-modify-save on the whole document, guarded by [ChatExtension.version] and
 * retried by [withOptimisticRetry], so two members writing at the same time never lose a change.
 *
 * Permissions: every member who may send in the chat creates, renames and writes items (a DIRECT
 * chat after unfriend or block is read-only: `CHAT_NOT_FRIENDS`). An extension is deleted by its
 * creator or a group admin, an item by its creator, the extension creator or a group admin. A
 * DIRECT chat has no admins, so there only the creators delete.
 */
@Service
class ChatExtensionService(
    private val chatExtensionLookupService: ChatExtensionLookupService,
    private val chatLookupService: ChatLookupService,
    private val userLookupService: UserLookupService,
    private val notificationService: NotificationService,
    private val loggingService: LoggingService,
    private val systemMessageService: SystemMessageService,
) {

    // ─── Extensions ──────────────────────────────────────────────────────────

    /** Creates the extension when [extensionId] is null, else renames it / changes its settings. */
    fun upsertExtension(
        extensionId: ObjectId?,
        chatId: ObjectId,
        type: ChatExtensionType,
        title: String,
        settings: ExtensionSettings,
        requesterId: ObjectId,
    ): ChatExtension {
        validateSettings(type, settings)

        var previousTitle: String? = null
        val saved = withOptimisticRetry {
            val now = Clock.System.now()
            val existing = extensionId?.let { findActive(it) }
            previousTitle = existing?.title

            if (existing != null) {
                require(existing.chatId == chatId && existing.type == type) {
                    "Chat and type of an extension can not be changed"
                }
            }
            requireWriter(chatId, requesterId, action = if (existing == null) "CREATE" else "EDIT")

            chatExtensionLookupService.save(
                existing?.copy(
                    title     = title,
                    settings  = settings,
                    updatedBy = requesterId,
                    updatedAt = now,
                ) ?: ChatExtension(
                    chatId    = chatId,
                    type      = type,
                    title     = title,
                    settings  = settings,
                    createdBy = requesterId,
                    createdAt = now,
                    updatedBy = requesterId,
                    updatedAt = now,
                )
            )
        }

        AppLogger.info("CHAT EXTENSION: $type \"$title\" ${if (extensionId == null) "created" else "updated"}", user = requesterId)
        loggingService.log(
            userId = requesterId,
            logType = if (extensionId == null) LogType.CHAT_EXTENSION_CREATED else LogType.CHAT_EXTENSION_EDITED,
        )
        notificationService.notifyChatExtensionUpdate(saved, deleted = false)

        // A settings-only edit (e.g. the currency) is no news for the chat
        val oldTitle = previousTitle
        when {
            extensionId == null -> postSystemMessage(saved, SystemEventType.CHAT_EXTENSION_CREATED, requesterId)
            oldTitle != null && oldTitle != saved.title ->
                postSystemMessage(saved, SystemEventType.CHAT_EXTENSION_RENAMED, requesterId, previousTitle = oldTitle)
        }
        return saved
    }

    private fun postSystemMessage(extension: ChatExtension, eventType: SystemEventType, actorId: ObjectId, previousTitle: String? = null) {
        systemMessageService.chatEvent(
            chatId = extension.chatId,
            eventType = eventType,
            actorId = actorId,
            text = extension.title,
            previousText = previousTitle,
            extensionId = extension.id,
            extensionType = extension.type,
        )
    }

    /** Soft delete, so the sync reports it as deleted. Extension creator or group admin only. */
    fun deleteExtension(extensionId: ObjectId, requesterId: ObjectId) {
        val saved = withOptimisticRetry {
            val extension = findActive(extensionId)
            val members = requireWriter(extension.chatId, requesterId, action = "DELETE")
            requireOrLog(
                "delete_chat_extension_not_allowed",
                extension.createdBy == requesterId || isAdmin(requesterId, members),
                { "Unauthorized chat extension action - user: ${userLookupService.getUsername(requesterId)}, action: DELETE, extension: ${extension.id}: Not creator or admin" }
            ) { "Only the creator or a group admin can delete this extension" }

            chatExtensionLookupService.save(
                extension.copy(
                    deleted   = true,
                    updatedBy = requesterId,
                    updatedAt = Clock.System.now(),
                )
            )
        }

        AppLogger.info("CHAT EXTENSION: ${saved.type} \"${saved.title}\" deleted", user = requesterId)
        loggingService.log(userId = requesterId, logType = LogType.CHAT_EXTENSION_DELETED)
        notificationService.notifyChatExtensionUpdate(saved, deleted = true)
        postSystemMessage(saved, SystemEventType.CHAT_EXTENSION_DELETED, requesterId)
    }

    // ─── Items ───────────────────────────────────────────────────────────────

    /** Creates the item when [itemId] is null, else replaces its data. Returns the whole extension. */
    fun upsertItem(
        extensionId: ObjectId,
        itemId: ObjectId?,
        data: ExtensionItemData,
        requesterId: ObjectId,
    ): ChatExtension {
        val saved = withOptimisticRetry {
            val extension = findActive(extensionId)
            val members = requireWriter(extension.chatId, requesterId, action = "WRITE_ITEM")

            require(data.extensionType == extension.type) {
                "A ${data.extensionType} item does not fit a ${extension.type} extension"
            }

            val existing = itemId?.let { id ->
                extension.items.find { it.id == id }
                    ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Item not found")
            }
            if (existing == null && extension.items.size >= extension.type.maxItems) {
                throw ResponseStatusException(HttpStatus.CONFLICT, "This extension can hold at most ${extension.type.maxItems} items")
            }

            val prepared = data.prepareForSave(existing?.data, requesterId.toHexString())
            validateItem(prepared, existing, members, extension.items)

            val now = Clock.System.now()
            val items = if (existing == null) {
                extension.items + ChatExtensionItem(
                    data      = prepared,
                    createdBy = requesterId,
                    createdAt = now,
                    updatedBy = requesterId,
                    updatedAt = now,
                )
            } else {
                extension.items.map { item ->
                    if (item.id == existing.id) item.copy(data = prepared, updatedBy = requesterId, updatedAt = now) else item
                }
            }

            chatExtensionLookupService.save(extension.copy(items = items, updatedBy = requesterId, updatedAt = now))
        }

        loggingService.log(
            userId = requesterId,
            logType = if (itemId == null) LogType.CHAT_EXTENSION_ITEM_CREATED else LogType.CHAT_EXTENSION_ITEM_EDITED,
        )
        notificationService.notifyChatExtensionUpdate(saved, deleted = false)
        return saved
    }

    /** Item creator, extension creator or group admin only. Returns the whole extension. */
    fun deleteItem(extensionId: ObjectId, itemId: ObjectId, requesterId: ObjectId): ChatExtension {
        val saved = withOptimisticRetry {
            val extension = findActive(extensionId)
            val members = requireWriter(extension.chatId, requesterId, action = "DELETE_ITEM")

            val item = extension.items.find { it.id == itemId }
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Item not found")
            requireOrLog(
                "delete_chat_extension_item_not_allowed",
                item.createdBy == requesterId || extension.createdBy == requesterId || isAdmin(requesterId, members),
                { "Unauthorized chat extension action - user: ${userLookupService.getUsername(requesterId)}, action: DELETE_ITEM, extension: ${extension.id}: Not creator or admin" }
            ) { "Only the creator or a group admin can delete this item" }

            chatExtensionLookupService.save(
                extension.copy(
                    items     = extension.items - item,
                    updatedBy = requesterId,
                    updatedAt = Clock.System.now(),
                )
            )
        }

        loggingService.log(userId = requesterId, logType = LogType.CHAT_EXTENSION_ITEM_DELETED)
        notificationService.notifyChatExtensionUpdate(saved, deleted = false)
        return saved
    }

    // ─── Sync ────────────────────────────────────────────────────────────────

    /**
     * Same shape as /map/sync, limited to the requester's chats: extensions the client does not
     * have or that changed since its timestamp, and (on page 0) every id the client has that is
     * deleted, unknown, or in a chat the requester left.
     */
    fun extensionSync(
        clientEntries: List<UserService.IdTimeStamp>,
        page: Int,
        pageSize: Int,
        requesterId: ObjectId,
    ): ChatExtensionSyncResponse {
        val clientMap = clientEntries.associate { it.id to it.timeStamp }
        val chatIds = chatLookupService.getChatIds(requesterId)
        val allExtensions = chatExtensionLookupService.findActiveByChats(chatIds)
        val serverIds = allExtensions.map { it.id.toHexString() }.toSet()

        val changed = allExtensions.filter { extension ->
            val clientTs = clientMap[extension.id.toHexString()] ?: return@filter true
            clientTs.toLongOrNull()?.let { extension.updatedAt.toEpochMilliseconds() > it } ?: true
        }.sortedByDescending { it.updatedAt.toEpochMilliseconds() }

        val start = page * pageSize
        return ChatExtensionSyncResponse(
            updatedExtensions = changed.drop(start).take(pageSize).map { it.toChatExtensionResponse() },
            deletedExtensions = if (page == 0) clientMap.keys.filter { it !in serverIds } else emptyList(),
            moreEntries = (start + pageSize) < changed.size,
        )
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private fun findActive(extensionId: ObjectId): ChatExtension =
        chatExtensionLookupService.findActive(extensionId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Extension not found")

    /**
     * Throws unless [userId] may write in the chat [chatId] (the same check as sending a message),
     * with the codes of every chat route: [ChatError.CHAT_NOT_FOUND] (unknown or deleted),
     * [ChatError.CHAT_NOT_MEMBER], and [ChatError.CHAT_NOT_FRIENDS] for a read-only DIRECT chat.
     * Returns the members.
     */
    private fun requireWriter(chatId: ObjectId, userId: ObjectId, action: String): List<ChatMember> {
        try {
            chatLookupService.requireSender(userId, chatId)
        } catch (e: ResponseStatusException) {
            AppLogger.warn(
                "Unauthorized chat extension action - user: ${userLookupService.getUsername(userId)}, action: $action, chat: $chatId: ${e.reason}",
                tag = "chat_extension_not_member",
            )
            throw e
        }
        return chatLookupService.getMembers(chatId)
    }

    private fun isAdmin(userId: ObjectId, members: List<ChatMember>): Boolean =
        members.any { it.userId == userId && it.role == ChatRole.ADMIN }

    private fun validateSettings(type: ChatExtensionType, settings: ExtensionSettings) {
        require(type.settingsType.isInstance(settings)) {
            "${settings::class.simpleName} settings do not fit a $type extension"
        }
        val errors = settings.validate()
        if (errors.isNotEmpty()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid settings: ${errors.joinToString("; ")}")
        }
    }

    /**
     * Field limits of the payload, and every referenced user must be a current member - or already
     * be referenced by the stored item, so an old expense of someone who left stays editable.
     * Referenced items ([ExtensionItemData.referencedItems]) must be [items] of the same extension
     * with the right payload type, the same leniency applies to unchanged references.
     */
    private fun validateItem(
        data: ExtensionItemData,
        existing: ChatExtensionItem?,
        members: List<ChatMember>,
        items: List<ChatExtensionItem>,
    ) {
        val errors = data.validate().toMutableList()

        val allowedIds = members.map { it.userId.toHexString() }.toSet() +
            (existing?.data?.referencedUserIds() ?: emptySet())
        val unknownIds = data.referencedUserIds() - allowedIds
        if (unknownIds.isNotEmpty()) errors += "users not in this chat: ${unknownIds.joinToString()}"

        val storedReferences = existing?.data?.referencedItems()?.map { it.field to it.itemId }?.toSet() ?: emptySet()
        data.referencedItems()
            .filter { (it.field to it.itemId) !in storedReferences }
            .forEach { reference ->
                val target = items.find { it.id.toHexString() == reference.itemId }
                if (target == null || !reference.type.isInstance(target.data)) {
                    errors += "${reference.field}: no ${reference.type.simpleName} item ${reference.itemId} in this extension"
                }
            }

        if (errors.isNotEmpty()) {
            throw ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Invalid ${data::class.simpleName}: ${errors.joinToString("; ")}"
            )
        }
    }
}
