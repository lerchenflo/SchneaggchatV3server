@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.group.groupextensions

import com.lerchenflo.schneaggchatv3server.chat.ChatError
import com.lerchenflo.schneaggchatv3server.chat.ChatLookupService
import com.lerchenflo.schneaggchatv3server.chat.chatError
import com.lerchenflo.schneaggchatv3server.chat.model.ChatRole
import com.lerchenflo.schneaggchatv3server.chat.model.ChatType
import com.lerchenflo.schneaggchatv3server.group.groupextensions.model.*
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
 * Group extensions: one document per extension with its items embedded. Every write is a
 * load-modify-save on the whole document, guarded by [GroupExtension.version] and retried by
 * [withOptimisticRetry], so two members writing at the same time never lose a change.
 *
 * Permissions: any group member creates, renames and writes items; an extension is deleted by its
 * creator or a group admin, an item by its creator, the extension creator or a group admin.
 */
@Service
class GroupExtensionService(
    private val groupExtensionLookupService: GroupExtensionLookupService,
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
        ownerType: ExtensionOwnerType,
        ownerId: ObjectId,
        type: GroupExtensionType,
        title: String,
        settings: ExtensionSettings,
        requesterId: ObjectId,
    ): GroupExtension {
        require(ownerType == ExtensionOwnerType.GROUP) { "Only group extensions are supported" }
        validateSettings(type, settings)

        var previousTitle: String? = null
        val saved = withOptimisticRetry {
            val now = Clock.System.now()
            val existing = extensionId?.let { findActive(it) }
            previousTitle = existing?.title

            if (existing != null) {
                require(existing.ownerType == ownerType && existing.ownerId == ownerId && existing.type == type) {
                    "Owner and type of an extension can not be changed"
                }
            }
            requireMember(ownerId, requesterId, action = if (existing == null) "CREATE" else "EDIT")

            groupExtensionLookupService.save(
                existing?.copy(
                    title     = title,
                    settings  = settings,
                    updatedBy = requesterId,
                    updatedAt = now,
                ) ?: GroupExtension(
                    ownerType = ownerType,
                    ownerId   = ownerId,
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

        AppLogger.info("GROUP EXTENSION: $type \"$title\" ${if (extensionId == null) "created" else "updated"}", user = requesterId)
        loggingService.log(
            userId = requesterId,
            logType = if (extensionId == null) LogType.GROUP_EXTENSION_CREATED else LogType.GROUP_EXTENSION_EDITED,
        )
        notificationService.notifyGroupExtensionUpdate(saved, deleted = false)

        // A settings-only edit (e.g. the currency) is no news for the chat
        val oldTitle = previousTitle
        when {
            extensionId == null -> postSystemMessage(saved, SystemEventType.GROUP_EXTENSION_CREATED, requesterId)
            oldTitle != null && oldTitle != saved.title ->
                postSystemMessage(saved, SystemEventType.GROUP_EXTENSION_RENAMED, requesterId, previousTitle = oldTitle)
        }
        return saved
    }

    private fun postSystemMessage(extension: GroupExtension, eventType: SystemEventType, actorId: ObjectId, previousTitle: String? = null) {
        systemMessageService.chatEvent(
            chatId = extension.ownerId,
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
            val members = requireMember(extension.ownerId, requesterId, action = "DELETE")
            requireOrLog(
                "delete_group_extension_not_allowed",
                extension.createdBy == requesterId || isAdmin(requesterId, members),
                { "Unauthorized group extension action - user: ${userLookupService.getUsername(requesterId)}, action: DELETE, extension: ${extension.id}: Not creator or admin" }
            ) { "Only the creator or a group admin can delete this extension" }

            groupExtensionLookupService.save(
                extension.copy(
                    deleted   = true,
                    updatedBy = requesterId,
                    updatedAt = Clock.System.now(),
                )
            )
        }

        AppLogger.info("GROUP EXTENSION: ${saved.type} \"${saved.title}\" deleted", user = requesterId)
        loggingService.log(userId = requesterId, logType = LogType.GROUP_EXTENSION_DELETED)
        notificationService.notifyGroupExtensionUpdate(saved, deleted = true)
        postSystemMessage(saved, SystemEventType.GROUP_EXTENSION_DELETED, requesterId)
    }

    // ─── Items ───────────────────────────────────────────────────────────────

    /** Creates the item when [itemId] is null, else replaces its data. Returns the whole extension. */
    fun upsertItem(
        extensionId: ObjectId,
        itemId: ObjectId?,
        data: ExtensionItemData,
        requesterId: ObjectId,
    ): GroupExtension {
        val saved = withOptimisticRetry {
            val extension = findActive(extensionId)
            val members = requireMember(extension.ownerId, requesterId, action = "WRITE_ITEM")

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
                extension.items + GroupExtensionItem(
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

            groupExtensionLookupService.save(extension.copy(items = items, updatedBy = requesterId, updatedAt = now))
        }

        loggingService.log(
            userId = requesterId,
            logType = if (itemId == null) LogType.GROUP_EXTENSION_ITEM_CREATED else LogType.GROUP_EXTENSION_ITEM_EDITED,
        )
        notificationService.notifyGroupExtensionUpdate(saved, deleted = false)
        return saved
    }

    /** Item creator, extension creator or group admin only. Returns the whole extension. */
    fun deleteItem(extensionId: ObjectId, itemId: ObjectId, requesterId: ObjectId): GroupExtension {
        val saved = withOptimisticRetry {
            val extension = findActive(extensionId)
            val members = requireMember(extension.ownerId, requesterId, action = "DELETE_ITEM")

            val item = extension.items.find { it.id == itemId }
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Item not found")
            requireOrLog(
                "delete_group_extension_item_not_allowed",
                item.createdBy == requesterId || extension.createdBy == requesterId || isAdmin(requesterId, members),
                { "Unauthorized group extension action - user: ${userLookupService.getUsername(requesterId)}, action: DELETE_ITEM, extension: ${extension.id}: Not creator or admin" }
            ) { "Only the creator or a group admin can delete this item" }

            groupExtensionLookupService.save(
                extension.copy(
                    items     = extension.items - item,
                    updatedBy = requesterId,
                    updatedAt = Clock.System.now(),
                )
            )
        }

        loggingService.log(userId = requesterId, logType = LogType.GROUP_EXTENSION_ITEM_DELETED)
        notificationService.notifyGroupExtensionUpdate(saved, deleted = false)
        return saved
    }

    // ─── Sync ────────────────────────────────────────────────────────────────

    /**
     * Same shape as /map/sync, limited to the requester's groups: extensions the client does not
     * have or that changed since its timestamp, and (on page 0) every id the client has that is
     * deleted, unknown, or in a group the requester left.
     */
    fun extensionSync(
        clientEntries: List<UserService.IdTimeStamp>,
        page: Int,
        pageSize: Int,
        requesterId: ObjectId,
    ): GroupExtensionSyncResponse {
        val clientMap = clientEntries.associate { it.id to it.timeStamp }
        val groupIds = chatLookupService.getAccesses(requesterId).filter { it.chat.type == ChatType.GROUP }.map { it.chat.id }
        val allExtensions = groupExtensionLookupService.findActiveByGroups(groupIds)
        val serverIds = allExtensions.map { it.id.toHexString() }.toSet()

        val changed = allExtensions.filter { extension ->
            val clientTs = clientMap[extension.id.toHexString()] ?: return@filter true
            clientTs.toLongOrNull()?.let { extension.updatedAt.toEpochMilliseconds() > it } ?: true
        }.sortedByDescending { it.updatedAt.toEpochMilliseconds() }

        val start = page * pageSize
        return GroupExtensionSyncResponse(
            updatedExtensions = changed.drop(start).take(pageSize).map { it.toGroupExtensionResponse() },
            deletedExtensions = if (page == 0) clientMap.keys.filter { it !in serverIds } else emptyList(),
            moreEntries = (start + pageSize) < changed.size,
        )
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private fun findActive(extensionId: ObjectId): GroupExtension =
        groupExtensionLookupService.findActive(extensionId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Extension not found")

    /**
     * Throws unless [userId] is a member of the GROUP chat [groupId] (extensions exist for GROUP
     * chats only; a DIRECT or deleted chat counts as not a member); returns the chat's members.
     */
    private fun requireMember(groupId: ObjectId, userId: ObjectId, action: String): List<ChatMember> {
        val isGroup = chatLookupService.getChat(groupId)?.type == ChatType.GROUP
        val members = if (isGroup) chatLookupService.getMembers(groupId) else emptyList()
        if (members.none { it.userId == userId }) {
            AppLogger.warn(
                "Unauthorized group extension action - user: ${userLookupService.getUsername(userId)}, action: $action, group: ${chatLookupService.getChatName(groupId)}: Not in group",
                tag = "group_extension_not_member",
            )
            chatError(ChatError.CHAT_NOT_MEMBER)
        }
        return members
    }

    private fun isAdmin(userId: ObjectId, members: List<ChatMember>): Boolean =
        members.any { it.userId == userId && it.role == ChatRole.ADMIN }

    private fun validateSettings(type: GroupExtensionType, settings: ExtensionSettings) {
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
        existing: GroupExtensionItem?,
        members: List<ChatMember>,
        items: List<GroupExtensionItem>,
    ) {
        val errors = data.validate().toMutableList()

        val allowedIds = members.map { it.userId.toHexString() }.toSet() +
            (existing?.data?.referencedUserIds() ?: emptySet())
        val unknownIds = data.referencedUserIds() - allowedIds
        if (unknownIds.isNotEmpty()) errors += "users not in this group: ${unknownIds.joinToString()}"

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
