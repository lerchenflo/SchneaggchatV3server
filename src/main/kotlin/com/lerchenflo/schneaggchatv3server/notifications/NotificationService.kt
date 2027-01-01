package com.lerchenflo.schneaggchatv3server.notifications

import com.lerchenflo.schneaggchatv3server.events.EventAudience
import com.lerchenflo.schneaggchatv3server.events.EventsLookupService
import com.lerchenflo.schneaggchatv3server.events.eventmodel.Event
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventChangeKind
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventResponse
import com.lerchenflo.schneaggchatv3server.events.eventmodel.toRemovedResponse
import com.lerchenflo.schneaggchatv3server.events.eventmodel.toResponse
import com.lerchenflo.schneaggchatv3server.chat.ChatAccess
import com.lerchenflo.schneaggchatv3server.chat.ChatLookupService
import com.lerchenflo.schneaggchatv3server.chat.model.Chat
import com.lerchenflo.schneaggchatv3server.chat.model.ChatMember
import com.lerchenflo.schneaggchatv3server.chat.model.ChatType
import com.lerchenflo.schneaggchatv3server.chat.model.toChatResponse
import com.lerchenflo.schneaggchatv3server.chat.extensions.model.ChatExtension
import com.lerchenflo.schneaggchatv3server.chat.extensions.model.toChatExtensionResponse
import com.lerchenflo.schneaggchatv3server.message.messagemodel.Message
import com.lerchenflo.schneaggchatv3server.message.messagemodel.previewText
import com.lerchenflo.schneaggchatv3server.message.messagemodel.toMessageResponse
import com.lerchenflo.schneaggchatv3server.notifications.firebase.model.NotificationResponse
import com.lerchenflo.schneaggchatv3server.notifications.push.PushOptions
import com.lerchenflo.schneaggchatv3server.notifications.push.PushProvider
import com.lerchenflo.schneaggchatv3server.notifications.websocket.model.SocketConnectionMessage
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.MapEntry
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.toMapEntryResponse
import com.lerchenflo.schneaggchatv3server.schneaggmap.userlocations.model.FriendLocationPayload
import com.lerchenflo.schneaggchatv3server.schneaggmap.userlocations.model.FriendLocationSnapshot
import com.lerchenflo.schneaggchatv3server.schneaggmap.userlocations.model.SnailTrailPointPayload
import com.lerchenflo.schneaggchatv3server.schneaggmap.MapSightingType
import com.lerchenflo.schneaggchatv3server.user.ProfileAccessService
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import com.lerchenflo.schneaggchatv3server.tags.model.TagNames
import com.lerchenflo.schneaggchatv3server.user.notificationareas.NotificationAreaService
import com.lerchenflo.schneaggchatv3server.user.usermodel.User
import com.lerchenflo.schneaggchatv3server.user.usermodel.toSelfUserResponse
import com.lerchenflo.schneaggchatv3server.user.usermodel.UserResponse
import com.lerchenflo.schneaggchatv3server.user.usermodel.toUserResponseFor
import org.bson.types.ObjectId
import org.springframework.stereotype.Service
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.ExperimentalTime
import kotlin.time.Instant


/**
 * Works out who gets told about a change and what they get. [DeliveryService] then gets it to their
 * devices. Not every update has a push: message edits etc. do not matter to an offline client, it
 * syncs on app start.
 */
//Late is worthless here: a birthday is over after a day, and police move on within an hour.
private val BIRTHDAY_PUSH_TTL_SECONDS = 1.days.inWholeSeconds
private val MAP_SIGHTING_PUSH_TTL_SECONDS = 1.hours.inWholeSeconds
//Rows per messageschange frame (user 2026-12-04)
private const val MESSAGES_PER_FRAME = 200

/** Why a receiver gets the push for a new public event: [tagId] hobby match (null = only near), [areaName] matching named area. */
data class PublicEventMatch(val tagId: String?, val areaName: String?)

@Service
class NotificationService(
    private val deliveryService: DeliveryService,

    private val userLookupService: UserLookupService,
    private val chatLookupService: ChatLookupService,
    private val friendsLookupService: FriendsLookupService,
    private val profileAccessService: ProfileAccessService,
    private val notificationAreaService: NotificationAreaService,
    private val eventsLookupService: EventsLookupService,
) {

    
    /**
     * The members of [chat] who may see at least one of [messages] right now, each with the rows
     * they may see. Visibility as everywhere else ([ChatAccess.canSee]): FULL, or created after the
     * member's join. Callers pass only a chat that is not deleted (a deleted chat has no recipients).
     */
    private fun recipientsOf(chat: Chat, messages: List<Message>): List<Pair<ChatMember, List<Message>>> {
        return chatLookupService.getMembers(chat.id).map { member ->
            val access = ChatAccess(chat, member)
            member to messages.filter { access.canSee(it) }
        }.filter { (_, visible) -> visible.isNotEmpty() }
    }

    /**
     * Tell every member who can see [message] about a change, the changing user's own devices
     * included (F12: their other devices; the acting device merges its own row by version).
     * Push only for a new message (every member but the sender who did not mute the chat) and for
     * an added reaction (only the message's sender, unless muted). Everyone else gets the live update.
     * @param newMessage is this a new message. The sender's own devices always get `newMessage = false`
     * in the frame: with `true` the sending phone downloads its own picture or voice message again
     * (and app 3.1.0 shows a banner for it).
     * @param deleted did this message just get deleted (the row is the tombstone)
     * @param changingUserId user who made the change
     * @param addedReaction the reaction this change added
     */
    fun notifyMessageUpdate(message: Message, newMessage: Boolean, deleted: Boolean, changingUserId: ObjectId, addedReaction: String? = null) {
        val chat = chatLookupService.getChat(message.chatId) ?: return
        val recipients = recipientsOf(chat, listOf(message)).map { it.first }

        val push = when {
            newMessage -> newMessageNotification(message, chat)
            addedReaction != null -> reactionNotification(message, chat, changingUserId, addedReaction)
            else -> null
        }
        val mutedIds = recipients.filter { it.muted }.map { it.userId }.toSet()

        deliveryService.sendAll(recipients.map { it.userId }) { recipient ->
            val socket = SocketConnectionMessage.MessageChange(
                message = message.toMessageResponse(recipient),
                deleted = deleted,
                newMessage = newMessage && recipient != changingUserId,
            )

            when {
                push == null || recipient == changingUserId || recipient in mutedIds -> Delivery.Live(socket)
                newMessage -> Delivery.Alert(socket, push, id = message.id.toHexString(), awaitAck = true)
                recipient == message.senderId -> Delivery.Alert(socket, push)
                else -> Delivery.Live(socket)
            }
        }
    }

    /**
     * Many changed rows of one chat at once (read receipts, account deletion tombstones): every
     * member gets the rows they can see as `messageschange` frames of at most
     * [MESSAGES_PER_FRAME] full rows, [changingUserId]'s own devices included like everyone's (F12, F16). Socket
     * only: an offline device gets the rows with its next `/messages/sync`.
     */
    fun notifyMessagesChanged(chatId: ObjectId, messages: List<Message>, changingUserId: ObjectId) {
        if (messages.isEmpty()) return
        val chat = chatLookupService.getChat(chatId) ?: return
        recipientsOf(chat, messages).forEach { (member, visible) ->
            visible.chunked(MESSAGES_PER_FRAME).forEach { chunk ->
                deliveryService.send(
                    member.userId,
                    Delivery.Live(SocketConnectionMessage.MessagesChange(chunk.map { it.toMessageResponse(member.userId) })),
                )
            }
        }
    }

    private fun chatNameOf(chat: Chat): String = if (chat.type == ChatType.GROUP) chat.name.orEmpty() else ""

    private fun newMessageNotification(message: Message, chat: Chat) = NotificationResponse.MessageNotificationResponse(
        msgId = message.id.toHexString(),
        senderName = message.senderId?.let { userLookupService.getUsername(it) }.orEmpty(),
        messageType = message.msgType,
        chatId = chat.id.toHexString(),
        chatType = chat.type,
        chatName = chatNameOf(chat),
        content = message.previewText(),
        senderId = message.senderId?.toHexString().orEmpty(),
        sendDate = message.sendDate.toEpochMilliseconds(),
        answerId = message.answerId?.toHexString() ?: "",
    )

    private fun reactionNotification(message: Message, chat: Chat, reactorId: ObjectId, reaction: String) = NotificationResponse.MessageNotificationResponse(
        msgId = message.id.toHexString(),
        senderName = userLookupService.getUsername(reactorId),
        messageType = message.msgType,
        chatId = chat.id.toHexString(),
        chatType = chat.type,
        chatName = chatNameOf(chat),
        content = reaction,
        senderId = reactorId.toHexString(),
        reaction = true,
    )

    /**
     * Push a server-authored `MessageType.SYSTEM` message (chat change, friend accepted, wake -
     * see [com.lerchenflo.schneaggchatv3server.message.system.SystemMessageService]) live over the
     * socket to every member, the actor included: a system message has no HTTP response body to
     * carry it back to whoever performed the action. Socket only, no FCM/APNs fallback - offline
     * clients pick it up on their next `/messages/sync`.
     */
    fun notifySystemMessage(message: Message) {
        val chat = chatLookupService.getChat(message.chatId) ?: return
        val recipients = recipientsOf(chat, listOf(message)).map { it.first.userId }

        deliveryService.sendAll(recipients) { recipientId ->
            Delivery.Live(
                SocketConnectionMessage.MessageChange(
                    message = message.toMessageResponse(recipientId),
                    newMessage = true,
                    deleted = false,
                )
            )
        }
    }

    /**
     * Push a change of [user] to every device of the user themselves and of everyone with a
     * friendship row towards them, each in the shape `/users/sync` would give them: friends get the
     * friend row with their own settings towards [user], pending / blocked counterparts the simple
     * row (it carries the username and the picture timestamp too, null when [user]'s picture setting
     * hides it from that counterpart).
     */
    fun notifyUserUpdate(user: User, deleted: Boolean) {
        notifyOwnUserUpdate(user, deleted)

        // Loaded once for all counterparts, and only if one of them needs the group check
        val coMembers by lazy { profileAccessService.coMemberIds(user.id) }
        val tagContext = profileAccessService.tagViewContext(listOf(user))

        friendsLookupService.getCounterpartInteractions(user.id).forEach { (counterpartId, interaction) ->
            val profilePicVisible = profileAccessService.canSee(counterpartId, user, interaction) {
                counterpartId in coMembers
            }
            val tags = profileAccessService.visibleTags(counterpartId, user, interaction, tagContext) {
                counterpartId in coMembers
            }
            deliveryService.send(
                counterpartId,
                Delivery.Live(
                    SocketConnectionMessage.UserChange(
                        user = user.toUserResponseFor(interaction, profilePicVisible, tags),
                        deleted = deleted
                    )
                ),
            )
        }
    }

    /**
     * Push [user]'s own row ([UserResponse.SelfUserResponse]) to every device of [user] only - for
     * changes no friend sees, like the derived `locationShared` flag.
     */
    fun notifyOwnUserUpdate(user: User, deleted: Boolean = false) {
        deliveryService.send(
            user.id,
            Delivery.Live(
                SocketConnectionMessage.UserChange(
                    user = user.toSelfUserResponse(
                        locationShared = friendsLookupService.hasActiveLocationSharing(user.id),
                    ),
                    deleted = deleted
                )
            ),
        )
    }

    /**
     * Push [recipientId]'s current view of [otherUserId] to every device of [recipientId], read
     * from the database the way `/users/sync` builds it ([ProfileAccessService.findUserRow]): the
     * friend row for an accepted friendship, the simple row for a pending one or when the two only
     * share a chat (friend removed, the DIRECT chat stays), and a deleted
     * [SocketConnectionMessage.UserChange] once neither is left.
     *
     * Call it for each side whose view changed after every friendship mutation - the acting user
     * included, because the client no longer syncs after its own change and its other devices
     * would not learn about it at all.
     */
    fun notifyRelationChange(recipientId: ObjectId, otherUserId: ObjectId) {
        val row = profileAccessService.findUserRow(viewerId = recipientId, userId = otherUserId)

        val socketMessage = SocketConnectionMessage.UserChange(
            //No row left, so no user data either: the client only reads the id of a deleted user.
            //requesterId must still be non-null - the client declares it so and would drop the
            //whole message as unparsable.
            user = row ?: UserResponse.SimpleUserResponse(
                id = otherUserId.toHexString(),
                username = "",
                updatedAt = 0,
                profilePicUpdatedAt = null,
                tags = emptyList(),
                friendShipStatus = null,
                requesterId = recipientId.toHexString(),
            ),
            deleted = row == null
        )

        deliveryService.send(recipientId, Delivery.Live(socketMessage))
    }

    /**
     * Fan out a friend's online/offline status edge to all of their connected friends.
     * No FCM/APNs fallback - this is a live-only event, offline friends catch up via `/sync`'s lastSeen field.
     * @param userId the user whose connection state just changed
     * @param online true if this was their first connection, false if their last connection just closed
     * @param lastSeen only populated when going offline
     */
    @OptIn(ExperimentalTime::class)
    fun notifyFriendOnlineStatusChange(userId: ObjectId, online: Boolean, lastSeen: Instant? = null) {
        val message = SocketConnectionMessage.FriendOnlineStatusChange(
            userId = userId.toHexString(),
            online = online,
            lastSeen = lastSeen?.toEpochMilliseconds()
        )

        deliveryService.sendAll(friendsLookupService.getFriends(userId)) { Delivery.Live(message) }
    }

    /**
     * Push the session that just connected a one-time snapshot of which friends are currently online.
     */
    fun sendInitialFriendOnlineSnapshot(userId: ObjectId, sessionId: String) {
        val onlineFriendIds = friendsLookupService.getFriends(userId)
            .filter { deliveryService.isConnected(it) }
            .map { it.toHexString() }

        deliveryService.sendToSession(sessionId, SocketConnectionMessage.FriendOnlineStatusSnapshot(onlineFriendIds))
    }

    /**
     * `chatchange` with [chat] (built per receiver, see [toChatResponse]) to every member in
     * [members], or only to [onlyTo] (a private change like mute: only that user's devices).
     * [deleted]: the chat is gone, [members] is the member list from before the delete.
     * [removedMemberIds]: users who just left or got removed. They are no longer in [members], but
     * every device of theirs has to learn it (`left = true`). Socket only - offline devices catch
     * up with `/chats/sync`.
     */
    fun notifyChatUpdate(
        chat: Chat,
        members: List<ChatMember>,
        deleted: Boolean = false,
        removedMemberIds: Collection<ObjectId> = emptyList(),
        onlyTo: ObjectId? = null,
    ) {
        val recipients = if (onlyTo != null) listOf(onlyTo) else members.map { it.userId }

        deliveryService.sendAll(recipients) { recipient ->
            Delivery.Live(SocketConnectionMessage.ChatChange(chat = chat.toChatResponse(members, recipient), deleted = deleted, left = false))
        }
        if (onlyTo != null) return
        deliveryService.sendAll(removedMemberIds.filter { removed -> members.none { it.userId == removed } }) { recipient ->
            Delivery.Live(SocketConnectionMessage.ChatChange(chat = chat.toChatResponse(members, recipient), deleted = false, left = true))
        }
    }

    /**
     * Send a changed chat extension to every member of its chat, the writer included (a second
     * device of the writer needs it too). Socket only - offline members catch up with
     * /chatextensions/sync.
     */
    fun notifyChatExtensionUpdate(extension: ChatExtension, deleted: Boolean) {
        val response = extension.toChatExtensionResponse()
        deliveryService.sendAll(chatLookupService.getMembers(extension.chatId).map { it.userId }) {
            Delivery.Live(SocketConnectionMessage.ChatExtensionChange(extension = response, deleted = deleted))
        }
    }

    /**
     * Sends [event] to everyone who hears live about it and has access, and only its removal to who has
     * not (any more): sign-up closed, event full, visibility or invites changed. [previous] (the event
     * before an edit) adds whoever heard about it before. [alsoNotify] adds users on top (the former
     * maybes of a sign-up resolution). With [deleted] everyone gets the removal.
     */
    fun notifyEventUpdate(
        event: Event,
        newEntry: Boolean,
        deleted: Boolean,
        previous: Event? = null,
        alsoNotify: Collection<ObjectId> = emptyList(),
    ) {
        val before = previous?.let { eventAudience(it) }
        val audience = eventAudience(event, also = before?.let { it.withAccess + it.withoutAccess }.orEmpty() + alsoNotify)

        val socketMessage = SocketConnectionMessage.EventChange(
            event = event.toResponse(),
            newEntry = newEntry,
            deleted = false
        )

        // Firebase + APNs push for brand-new events only
        val notification = if (newEntry) {
            NotificationResponse.EventNotificationResponse(
                eventId = event.id.toHexString(),
                eventTitle = event.title,
                creatorId = event.creatorId.toHexString(),
                // The push keeps a name: it is shown before the app can look anything up
                creatorName = userLookupService.getUsername(event.creatorId),
            )
        } else null

        // The creator hears about it too: somebody else answering is a change they did not make themselves
        if (!deleted) {
            deliveryService.sendAll(audience.withAccess) { user ->
                // Push for whoever the socket can not reach. The creator is skipped - they already know.
                if (notification != null && user != event.creatorId) {
                    Delivery.Alert(socketMessage, notification)
                } else {
                    Delivery.Live(socketMessage)
                }
            }
        }

        // Nobody has a brand-new event yet, so there is nothing to remove
        if (newEntry) return
        val removal = SocketConnectionMessage.EventChange(event = event.toRemovedResponse(), newEntry = false, deleted = true)
        val lostIt = if (deleted) audience.withAccess + audience.withoutAccess else audience.withoutAccess
        deliveryService.sendAll(lostIt) { Delivery.Live(removal) }
    }

    /**
     * Push for a new public event: one per receiver in [matches]. Connected devices get the
     * [SocketConnectionMessage.PublicEvent] with the event, the others the `public_event` push with
     * the names of the matching tag from [tagNames]. The caller picks the receivers (hobby, area,
     * setting, audience).
     */
    fun notifyPublicEvent(eventResponse: EventResponse, matches: Map<ObjectId, PublicEventMatch>, tagNames: Map<String, TagNames>) {
        if (matches.isEmpty()) return

        // The push keeps a name: it is shown before the app can look anything up
        val creatorName = userLookupService.getUsername(ObjectId(eventResponse.creatorId))

        deliveryService.sendAll(matches.keys) { receiver ->
            val match = matches.getValue(receiver)
            val names = match.tagId?.let { tagNames[it] }
            Delivery.Alert(
                socket = SocketConnectionMessage.PublicEvent(event = eventResponse, tagId = match.tagId, areaName = match.areaName),
                push = NotificationResponse.PublicEventNotificationResponse(
                    eventId = eventResponse.id,
                    eventTitle = eventResponse.title,
                    creatorId = eventResponse.creatorId,
                    creatorName = creatorName,
                    startDate = eventResponse.startDate,
                    tagId = match.tagId,
                    tagNameEn = names?.nameEn,
                    tagNameDe = names?.nameDe,
                    tagNameIt = names?.nameIt,
                    tagNameDeAt = names?.nameDeAt,
                    areaName = match.areaName,
                ),
            )
        }
    }

    /**
     * A group member invited [inviteeId] to an event through its group. Everyone who can see the
     * event gets the silent update; the invitee gets it as a new entry naming [inviterId], plus -
     * when [alert] - the visible invite push for devices the socket can not reach.
     */
    fun notifyEventInvite(event: Event, inviteeId: ObjectId, inviterId: ObjectId, alert: Boolean) {
        val toNotify = eventAudience(event).withAccess + inviteeId
        val eventResponse = event.toResponse()

        val update = SocketConnectionMessage.EventChange(event = eventResponse, newEntry = false, deleted = false)
        val invite = SocketConnectionMessage.EventChange(
            event = eventResponse,
            newEntry = true,
            deleted = false,
            inviterId = inviterId.toHexString(),
        )
        val push = NotificationResponse.EventNotificationResponse(
            eventId = eventResponse.id,
            eventTitle = eventResponse.title,
            creatorId = eventResponse.creatorId,
            creatorName = userLookupService.getUsername(event.creatorId),
            inviterId = inviterId.toHexString(),
            inviterName = userLookupService.getUsername(inviterId),
        )

        deliveryService.sendAll(toNotify) { user ->
            when {
                user != inviteeId -> Delivery.Live(update)
                alert -> Delivery.Alert(invite, push)
                else -> Delivery.Live(invite)
            }
        }
    }

    /**
     * [inviterId] invites [inviteeId], who is not in the live games area, to a game lobby. Useless
     * after [expiresAt], so the push is not kept any longer.
     */
    fun notifyGameInvite(inviteeId: ObjectId, inviterId: ObjectId, lobbyId: String, gameId: String, message: String, expiresAt: Instant) {
        val inviterName = userLookupService.getUsername(inviterId)
        val expiresAtMillis = expiresAt.toEpochMilliseconds()
        deliveryService.send(
            inviteeId,
            Delivery.Alert(
                socket = SocketConnectionMessage.GameInvite(lobbyId, gameId, inviterId.toHexString(), inviterName, message, expiresAtMillis),
                push = NotificationResponse.GameInviteNotificationResponse(
                    lobbyId, gameId, inviterId.toHexString(), inviterName, message, expiresAtMillis,
                ),
                options = PushOptions(ttlSeconds = (expiresAt - Clock.System.now()).inWholeSeconds.coerceAtLeast(0)),
            ),
        )
    }

    private fun eventAudience(event: Event, also: Collection<ObjectId> = emptyList()): EventAudience =
        eventsLookupService.audienceOf(event, creatorFriends = friendsLookupService.getFriends(event.creatorId).toSet(), also = also)

    /**
     * Tells [recipients] that an event starts in [leadMinutes], or with [signupDeadline] that its
     * sign-up closes then: socket for connected devices, push for the others.
     */
    fun notifyEventReminder(
        recipients: Collection<ObjectId>,
        eventId: String,
        eventTitle: String,
        startDate: Instant,
        leadMinutes: Int,
        signupDeadline: Instant? = null,
    ) {
        val socket = SocketConnectionMessage.EventReminder(
            eventId = eventId,
            eventTitle = eventTitle,
            startDate = startDate.toEpochMilliseconds(),
            leadMinutes = leadMinutes,
            signupDeadline = signupDeadline?.toEpochMilliseconds(),
        )
        val push = NotificationResponse.EventReminderNotificationResponse(
            eventId = eventId,
            eventTitle = eventTitle,
            startDate = startDate.toEpochMilliseconds(),
            leadMinutes = leadMinutes,
            signupDeadline = signupDeadline?.toEpochMilliseconds(),
        )
        // A sign-up reminder is worthless once sign-up closed
        val options = PushOptions(ttlSeconds = secondsUntil(signupDeadline ?: startDate))
        deliveryService.sendAll(recipients.distinct()) { Delivery.Alert(socket, push, options = options) }
    }

    /**
     * Tells [recipients] that an event moved, got a new location or was cancelled. Comes on top of
     * the [SocketConnectionMessage.EventChange] that carries the event data. The push expires at
     * [endDate]: news about an event that is over is worthless.
     */
    fun notifyEventChangeAlert(
        recipients: Collection<ObjectId>,
        eventId: String,
        eventTitle: String,
        changes: List<EventChangeKind>,
        startDate: Instant,
        endDate: Instant,
        actorId: ObjectId,
    ) {
        if (recipients.isEmpty() || changes.isEmpty()) return
        val socket = SocketConnectionMessage.EventUpdateAlert(
            eventId = eventId,
            eventTitle = eventTitle,
            changes = changes,
            startDate = startDate.toEpochMilliseconds(),
            actorId = actorId.toHexString(),
        )
        // The push keeps a name: it is shown before the app can look anything up
        val push = NotificationResponse.EventUpdateNotificationResponse(
            eventId = eventId,
            eventTitle = eventTitle,
            changes = changes,
            startDate = startDate.toEpochMilliseconds(),
            actorName = userLookupService.getUsername(actorId),
        )
        val options = PushOptions(ttlSeconds = secondsUntil(endDate))
        deliveryService.sendAll(recipients.distinct()) { Delivery.Alert(socket, push, options = options) }
    }

    private fun secondsUntil(time: Instant): Long =
        (time - Clock.System.now()).inWholeSeconds.coerceAtLeast(0)

    fun notifyBirthday(birthdayUserId: ObjectId, recipientId: ObjectId, ownBirthday: Boolean) {
        val name = userLookupService.getUsername(birthdayUserId)
        val notification = NotificationResponse.BirthdayNotificationResponse(
            birthdayUserId = birthdayUserId.toHexString(),
            birthdayUserName = name,
            ownBirthday = ownBirthday,
        )
        deliveryService.send(recipientId, Delivery.PushOnly(notification, PushOptions(ttlSeconds = BIRTHDAY_PUSH_TTL_SECONDS)))
    }

    /** Wake is Android only, and a wake that arrives late is worse than none, so TTL 0. */
    fun notifyWake(recipientId: ObjectId, notification: NotificationResponse.WakeNotificationResponse) {
        deliveryService.send(
            recipientId,
            Delivery.PushOnly(notification, PushOptions(ttlSeconds = 0, providers = setOf(PushProvider.FCM))),
        )
    }

    /** Devices a wake can reach. The count is shown to the sender and sent in the wake payload. */
    fun wakeableDeviceCount(userId: ObjectId): Int = deliveryService.pushDeviceCount(userId, PushProvider.FCM)

    fun notifyMapUpdate(entry: MapEntry, newEntry: Boolean, deleted: Boolean, excludeUserId: ObjectId?) {
        deliveryService.broadcast(
            SocketConnectionMessage.MapChange(
                mapEntry = entry.toMapEntryResponse(),
                newEntry = newEntry,
                deleted = deleted,
            ),
            excludeUserId = excludeUserId //Do not exclude the editor, he also needs the update
        )
    }

    /** The tag catalog changed: every connected session pulls `/tags/sync`. Offline devices pull at app start. */
    fun notifyTagCatalogChange(newVersion: Long) {
        deliveryService.broadcast(SocketConnectionMessage.TagCatalogChange(newVersion), excludeUserId = null)
    }

    /**
     * Police or a mobile radar was seen. Goes to every user with `mapSightingPush` whose RADAR areas
     * reach the entry (no RADAR area = from everywhere), with the matching area's name. Every device
     * with a push token gets it, also with the app open; devices without one (desktop) only get the
     * map update from [notifyMapUpdate].
     */
    fun notifyMapSighting(entry: MapEntry, sighting: MapSightingType, excludeUserId: ObjectId) {
        val push = NotificationResponse.MapSightingNotificationResponse(
            entryId = entry.id.toHexString(),
            entryName = entry.name,
            sightingType = sighting,
        )
        val areaNames = notificationAreaService.sightingReceivers(entry.coordinates)
            .filter { it.userId != excludeUserId }
            .associate { it.userId to it.areaName }
        deliveryService.sendAll(areaNames.keys) { userId ->
            Delivery.PushOnly(push.copy(areaName = areaNames[userId]), PushOptions(ttlSeconds = MAP_SIGHTING_PUSH_TTL_SECONDS))
        }
    }

    /** Is the user currently connected via a WebSocket? Lets callers skip work for offline users. */
    fun isUserConnected(userId: ObjectId): Boolean = deliveryService.isConnected(userId)

    /** Push one friend's live position to [recipientId] (~every 5s; no snail trail, no FCM fallback). */
    fun notifyFriendLocationChange(recipientId: ObjectId, friend: FriendLocationPayload) {
        deliveryService.send(recipientId, Delivery.Live(SocketConnectionMessage.FriendLocationChange(friend = friend)))
    }

    /** Push the full set of currently-visible friend positions + trails to one session (initial load). */
    fun notifyLocationSnapshot(sessionId: String, friends: List<FriendLocationSnapshot>) {
        deliveryService.sendToSession(sessionId, SocketConnectionMessage.FriendLocationsSnapshot(friends = friends))
    }

    /** Push one new snail-trail point of [ownerUserId] to [recipientId] (~once/minute when moving). */
    fun notifySnailTrailPointAdded(recipientId: ObjectId, ownerUserId: String, point: SnailTrailPointPayload) {
        deliveryService.send(recipientId, Delivery.Live(SocketConnectionMessage.SnailTrailPointAdded(userId = ownerUserId, point = point)))
    }

    fun notifyFriendRequest(requestingUser: ObjectId, receivingUser: ObjectId, accepted: Boolean) {
        // Only the push carries the name: it is shown before the app can look anything up
        val requestingUserName = userLookupService.getUsername(requestingUser)

        deliveryService.send(
            receivingUser,
            Delivery.Alert(
                socket = SocketConnectionMessage.FriendRequest(
                    requestingUser = requestingUser.toHexString(),
                    accepted = accepted,
                ),
                push = NotificationResponse.FriendRequestNotificationResponse(
                    requesterId = requestingUser.toHexString(),
                    requesterName = requestingUserName,
                    accepted = accepted,
                ),
            ),
        )
    }

}
