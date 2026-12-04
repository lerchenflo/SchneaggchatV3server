package com.lerchenflo.schneaggchatv3server.message.system

import com.lerchenflo.schneaggchatv3server.chat.ChatLookupService
import com.lerchenflo.schneaggchatv3server.group.groupextensions.model.GroupExtensionType
import com.lerchenflo.schneaggchatv3server.message.MessageLookupService
import com.lerchenflo.schneaggchatv3server.message.messagemodel.*
import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.SyncCollection
import com.lerchenflo.schneaggchatv3server.util.VersionCounterService
import org.bson.types.ObjectId
import org.springframework.stereotype.Component
import kotlin.time.Clock

/**
 * Writes server-authored `MessageType.SYSTEM` messages for chat changes, friend-request
 * acceptance and wakes - the in-chat equivalent of WhatsApp's "X joined the group" lines.
 *
 * Deliberately does NOT depend on [com.lerchenflo.schneaggchatv3server.message.MessageService] -
 * that service already injects `FriendsService`, so injecting it here (needed to call this from
 * `FriendsService.acceptFriendRequest`) would create a circular Spring bean dependency.
 *
 * Every system message, GROUP or DIRECT, has `senderId = null`; the actor is recorded only in
 * [SystemEvent.actorId]. Who sees it follows from the chat's membership like any other message,
 * and it never counts as a sent message of the actor (RecapService statistics).
 *
 * A write failure here must never break the underlying chat/friend/wake action, so every public
 * method swallows its own exceptions after logging them.
 */
@Component
class SystemMessageService(
    private val messageLookupService: MessageLookupService,
    private val versionCounterService: VersionCounterService,
    private val notificationService: NotificationService,
    private val chatLookupService: ChatLookupService,
) {

    /**
     * Write a system message into [chatId] (both types). Readers are seeded with every current
     * member plus [targets], so nobody ever sees an unread badge for a system event. A caller
     * writes a new member's row before this, so the joiner sees the message (also `SINCE_JOIN`).
     */
    fun chatEvent(
        chatId: ObjectId,
        eventType: SystemEventType,
        actorId: ObjectId,
        targets: List<ObjectId> = emptyList(),
        text: String? = null,
        previousText: String? = null,
        timestamp: Long? = null,
        extensionId: ObjectId? = null,
        extensionType: GroupExtensionType? = null,
        leadMinutes: Int? = null,
    ) {
        runCatching {
            val distinctTargets = targets.distinct()
            val event = SystemEvent(
                eventType = eventType,
                actorId = actorId,
                targets = distinctTargets.map { SystemEventParticipant(it) },
                text = text,
                previousText = previousText,
                timestamp = timestamp,
                extensionId = extensionId,
                extensionType = extensionType,
                leadMinutes = leadMinutes,
            )

            val readerIds = (chatLookupService.getMembers(chatId).map { it.userId } + distinctTargets).distinct()

            emit(chatId = chatId, event = event, readerIds = readerIds)
        }.onFailure { e ->
            AppLogger.error("Failed to write system message ($eventType) for chat $chatId: ${e.message}", tag = "write_chat_system_message_failed")
        }
    }

    /**
     * Write the "you are now friends" message into the DIRECT chat of the two, once a friend
     * request is accepted. The caller gets or creates the chat (and tells both sides) first.
     */
    fun friendshipAccepted(acceptingUserId: ObjectId, requesterId: ObjectId) {
        runCatching {
            val chat = chatLookupService.getDirectChat(acceptingUserId, requesterId)
                ?: error("No direct chat")
            chatEvent(
                chatId = chat.id,
                eventType = SystemEventType.FRIENDSHIP_ACCEPTED,
                actorId = acceptingUserId,
                targets = listOf(requesterId),
            )
        }.onFailure { e ->
            AppLogger.error("Failed to write friendship-accepted system message with ${AppLogger.nameOf(requesterId)}: ${e.message}", user = acceptingUserId, tag = "write_friendship_system_message_failed")
        }
    }

    /** Write a "X woke you up" message into the DIRECT chat a 1:1 wake was sent to. */
    fun wakeSentToUser(senderId: ObjectId, targetId: ObjectId, reason: String) {
        runCatching {
            val chat = chatLookupService.getDirectChat(senderId, targetId)
                ?: error("No direct chat")
            chatEvent(
                chatId = chat.id,
                eventType = SystemEventType.WAKE_SENT,
                actorId = senderId,
                targets = listOf(targetId),
                text = reason,
            )
        }.onFailure { e ->
            AppLogger.error("Failed to write wake system message to ${AppLogger.nameOf(targetId)}: ${e.message}", user = senderId, tag = "write_wake_system_message_failed")
        }
    }

    /** Write a "X woke the group up" message into the GROUP chat a group wake was sent to. */
    fun wakeSentToGroup(chatId: ObjectId, actorId: ObjectId, reason: String) {
        chatEvent(
            chatId = chatId,
            eventType = SystemEventType.WAKE_SENT,
            actorId = actorId,
            text = reason,
        )
    }

    private fun emit(chatId: ObjectId, event: SystemEvent, readerIds: Collection<ObjectId>) {
        val now = Clock.System.now()

        val message = versionCounterService.withVersion(SyncCollection.MESSAGES) { version ->
            messageLookupService.saveMessage(
                Message(
                    chatId = chatId,
                    senderId = null,
                    createdVersion = version,
                    msgType = MessageType.SYSTEM,
                    answerId = null,
                    content = "",
                    systemEvent = event,
                    sendDate = now,
                    lastChanged = now,
                    deleted = false,
                    version = version,
                    readers = readerIds.distinct().map { Reader(userId = it, readAt = now) },
                )
            )
        }

        notificationService.notifySystemMessage(message)
    }
}
