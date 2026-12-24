@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.chat

import com.lerchenflo.schneaggchatv3server.chat.model.Chat
import com.lerchenflo.schneaggchatv3server.chat.model.ChatMember
import com.lerchenflo.schneaggchatv3server.chat.model.ChatMemberAction
import com.lerchenflo.schneaggchatv3server.chat.model.ChatResponse
import com.lerchenflo.schneaggchatv3server.chat.model.ChatRole
import com.lerchenflo.schneaggchatv3server.chat.model.ChatSettingsRequest
import com.lerchenflo.schneaggchatv3server.chat.model.ChatType
import com.lerchenflo.schneaggchatv3server.chat.model.ForkInfo
import com.lerchenflo.schneaggchatv3server.chat.model.HistoryVisibility
import com.lerchenflo.schneaggchatv3server.chat.model.toChatResponse
import com.lerchenflo.schneaggchatv3server.events.EventsLookupService
import com.lerchenflo.schneaggchatv3server.events.eventmodel.Event
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventParticipationStatus
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventVisibility
import com.lerchenflo.schneaggchatv3server.events.eventmodel.hasEnded
import com.lerchenflo.schneaggchatv3server.events.eventmodel.hasHappened
import com.lerchenflo.schneaggchatv3server.events.eventmodel.hasRoomFor
import com.lerchenflo.schneaggchatv3server.events.eventmodel.isSignupClosed
import com.lerchenflo.schneaggchatv3server.chat.extensions.ChatExtensionLookupService
import com.lerchenflo.schneaggchatv3server.message.MessageLookupService
import com.lerchenflo.schneaggchatv3server.message.messagemodel.SystemEventType
import com.lerchenflo.schneaggchatv3server.message.system.SystemMessageService
import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.UserService
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsService
import com.lerchenflo.schneaggchatv3server.util.*
import org.bson.types.ObjectId
import org.springframework.dao.DuplicateKeyException
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.Update
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Component
import org.springframework.web.multipart.MultipartFile
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Chats of both types (absorbs the old GroupService). GROUP chats are created, changed and deleted
 * here; DIRECT chats only come from a friendship accept and the migration, and are never deleted.
 *
 * A chat or member document is never saved whole after it was created: every change is a targeted
 * update, so a parallel `membershipVersion` increment or mute can not be undone by a stale copy.
 * Every member-set change (join, leave, remove, account deletion) bumps `membershipVersion`.
 */
@Component
class ChatService(
    private val mongoTemplate: MongoTemplate,
    private val chatLookupService: ChatLookupService,
    private val chatExtensionLookupService: ChatExtensionLookupService,
    private val eventsLookupService: EventsLookupService,
    private val userLookupService: UserLookupService,

    private val notificationService: NotificationService,
    private val systemMessageService: SystemMessageService,
    private val messageLookupService: MessageLookupService,

    private val imageManager: ImageManager,
    private val friendsService: FriendsService,
    private val friendsLookupService: FriendsLookupService,
    private val loggingService: LoggingService,
    private val versionCounterService: VersionCounterService,
) {

    // ---- Writes and notifications used everywhere below ----

    /** A targeted chat update, always with a new `updatedAt`; [membershipChanged] adds `membershipVersion + 1`. */
    private fun updateChat(chatId: ObjectId, update: Update, now: Instant = Clock.System.now(), membershipChanged: Boolean = false) {
        update.set("updatedAt", now)
        if (membershipChanged) update.inc("membershipVersion", 1)
        mongoTemplate.updateFirst(Query(Criteria.where("_id").`is`(chatId)), update, Chat::class.java)
    }

    private fun updateMember(member: ChatMember, update: Update) {
        mongoTemplate.updateFirst(Query(Criteria.where("_id").`is`(member.id)), update, ChatMember::class.java)
    }

    /** `chatchange` with the current state to the members (or only [onlyTo]), `left` to [removedMemberIds]. */
    private fun notifyChat(chatId: ObjectId, removedMemberIds: Collection<ObjectId> = emptyList(), onlyTo: ObjectId? = null) {
        val chat = chatLookupService.getChat(chatId) ?: return
        notificationService.notifyChatUpdate(
            chat = chat,
            members = chatLookupService.getMembers(chatId),
            removedMemberIds = removedMemberIds,
            onlyTo = onlyTo,
        )
    }

    fun getChatResponse(chatId: ObjectId, viewerId: ObjectId): ChatResponse {
        val chat = chatLookupService.getChat(chatId) ?: chatError(ChatError.CHAT_NOT_FOUND)
        return chat.toChatResponse(chatLookupService.getMembers(chatId), viewerId)
    }

    /** F5: only own friends (ACCEPTED friendship, so the user exists) may be added, admins included. */
    private fun requireFriend(adder: ObjectId, added: ObjectId, tag: String) {
        if (adder == added || friendsLookupService.areFriends(adder, added)) return
        AppLogger.warn(
            "Chat add denied - user: ${userLookupService.getUsername(adder)} is not friends with: ${userLookupService.getUsername(added)}",
            tag = tag,
        )
        chatError(ChatError.CHAT_NOT_FRIENDS)
    }


    // ---- Create ----

    /**
     * The parent of a fork. Any member of a GROUP chat may fork it, only with people who are in it:
     * a friend who is not in the parent is refused like a stranger ([ChatError.CHAT_NOT_FRIENDS]).
     */
    private fun requireForkParent(forkerId: ObjectId, parentChatId: ObjectId, members: List<ObjectId>): Chat {
        val parent = chatLookupService.requireMember(forkerId, parentChatId).requireGroup().chat

        val parentMemberIds = chatLookupService.getMembers(parentChatId).map { it.userId }.toSet()
        if (!parentMemberIds.containsAll(members)) {
            AppLogger.warn(
                "Chat fork denied - user: ${userLookupService.getUsername(forkerId)} picked someone who is not in the parent chat",
                tag = "fork_group_member_not_in_parent",
            )
            chatError(ChatError.CHAT_NOT_FRIENDS)
        }
        return parent
    }

    /**
     * [parentChatId] set: the new chat is a fork of that GROUP chat. Being in the parent replaces the
     * friendship ([requireForkParent]). Nothing is written or sent to the parent: people left out must
     * not learn of the fork.
     */
    fun createGroupChat(
        name: String,
        members: List<ObjectId>,
        creatorId: ObjectId,
        description: String,
        profilePic: MultipartFile?,
        createdFromEvent: Boolean,
        membersCanAdd: Boolean,
        historyVisibility: HistoryVisibility = HistoryVisibility.SINCE_JOIN,
        expiresAt: Instant? = null,
        parentChatId: ObjectId? = null,
    ) : Chat {

        val parent = parentChatId?.let { requireForkParent(creatorId, it, members) }

        //Try to add creator (Set prevents duplicate members)
        val memberIds: Set<ObjectId> = members.toSet() + creatorId

        if (!createdFromEvent) {
            require(memberIds.size > 2) { "A group must have at least 3 members" }
            require(ValidationUtils.validateUsername(name)) { "Group name invalid" }
            require(ValidationUtils.validateDescription(description)) { "Description invalid" }
            profilePic?.let {
                require(ValidationUtils.validatePicture(profilePic)) { "Profilepic invalid" }
            }
        }

        //Creator needs to be friends with everyone (fork: everyone is in the parent)
        if (parent == null) {
            memberIds.forEach { member -> requireFriend(creatorId, member, "create_group_member_not_friend") }
        }

        // Decoded before the chat row is written: bytes that are no picture must not leave a chat without members
        val picture = profilePic?.let { imageManager.prepareProfilePic(it) }

        val now = Clock.System.now()
        val chat = chatLookupService.saveChat(
            Chat(
                type = ChatType.GROUP,
                name = name.trim(),
                description = description,
                profilePicUpdatedAt = now,
                expiresAt = expiresAt,
                creatorId = creatorId,
                membersCanAdd = membersCanAdd,
                createdAt = now,
                updatedAt = now,
                historyVisibility = historyVisibility,
                forkInfo = parent?.let {
                    ForkInfo(parentChatId = it.id, parentName = it.name.orEmpty(), forkedAt = now, forkedBy = creatorId)
                },
            )
        )

        picture?.let {
            imageManager.writeProfilePic(
                finalImage = it,
                userId = chat.id.toHexString(),
                group = true
            )
        }

        // Generate unique colors for group members (per-chat uniqueness)
        val colors = ColorGenerator.generateUniqueColorsForGroup(emptySet(), memberIds.size)

        // Before the GROUP_CREATED system message below, so every member sees it (also SINCE_JOIN)
        val joinedAtVersion = versionCounterService.current(SyncCollection.MESSAGES)
        val savedMembers = memberIds.zip(colors).map { (userId, color) ->
            chatLookupService.saveMember(
                ChatMember(
                    chatId = chat.id,
                    userId = userId,
                    joinedAt = now,
                    joinedAtVersion = joinedAtVersion,
                    role = if (userId == creatorId) ChatRole.ADMIN else ChatRole.MEMBER,
                    color = color,
                )
            )
        }

        loggingService.log(
            userId = creatorId,
            logType = LogType.GROUP_CREATED,
        )

        // Members who are not friends now share a group: their picture access may change
        friendsService.onSharedGroupChanged(memberIds, memberIds)

        notificationService.notifyChatUpdate(chat = chat, members = savedMembers)

        systemMessageService.chatEvent(
            chatId = chat.id,
            eventType = SystemEventType.GROUP_CREATED,
            actorId = creatorId,
            text = chat.name,
        )

        return chat
    }


    // ---- Sync ----

    data class ChatSyncResponse(
        /** New or changed since the client's timestamp. */
        val updatedChats: List<ChatResponse>,
        /** Held by the client, still there, but the user is no member any more: keep read-only. */
        val leftChats: List<String>,
        /** Held by the client, deleted or unknown: wipe. */
        val deletedChats: List<String>,
    )

    /** Id + `updatedAt` diff over every chat the user is a member of, both types. */
    fun syncChats(userId: ObjectId, ids: List<UserService.IdTimeStamp>): ChatSyncResponse {
        // Timestamps are transported as strings, so they must be compared as longs - not lexicographically
        val clientChats = ids.associate { it.id to it.timeStamp.toLongOrNull() }

        val accesses = chatLookupService.getAccesses(userId)
        val mine = accesses.map { it.chat.id.toHexString() }.toSet()

        val changed = accesses.filter { access ->
            val clientTs = clientChats[access.chat.id.toHexString()]
            clientTs == null || access.chat.updatedAt.toEpochMilliseconds() > clientTs
        }
        val membersByChat = chatLookupService.getMembersOfChats(changed.map { it.chat.id }).groupBy { it.chatId }

        val (left, deleted) = clientChats.keys
            .filter { it !in mine }
            .partition { id -> ObjectId.isValid(id) && chatLookupService.getChat(ObjectId(id)) != null }

        return ChatSyncResponse(
            updatedChats = changed.map { it.chat.toChatResponse(membersByChat[it.chat.id].orEmpty(), userId) },
            leftChats = left,
            deletedChats = deleted,
        )
    }

    /** One chat as [syncChats] sees it for [userId] right now: the answer of a member change. */
    fun syncChat(userId: ObjectId, chatId: ObjectId): ChatSyncResponse {
        val chat = chatLookupService.getChat(chatId)
        val members = if (chat == null) emptyList() else chatLookupService.getMembers(chatId)
        val isMember = members.any { it.userId == userId }

        return ChatSyncResponse(
            updatedChats = if (chat != null && isMember) listOf(chat.toChatResponse(members, userId)) else emptyList(),
            leftChats = if (chat != null && !isMember) listOf(chatId.toHexString()) else emptyList(),
            deletedChats = if (chat == null) listOf(chatId.toHexString()) else emptyList(),
        )
    }


    // ---- Picture and settings ----

    /** Members of both types; a DIRECT chat has no picture (404). */
    fun getChatProfilePic(userId: ObjectId, chatId: ObjectId): ResponseEntity<ByteArray> {
        chatLookupService.requireMember(userId, chatId)
        return try {
            val imageName = imageManager.getProfilePicFileName(chatId.toHexString(), true)
            val imageBytes = imageManager.loadProfilePicFromFile(imageName)
            ResponseEntity.ok()
                .contentType(MediaType.IMAGE_JPEG)
                .body(imageBytes)
        } catch (e: IllegalArgumentException) {
            ResponseEntity.notFound().build()
        }
    }


    fun changeChatProfilePic(userId: ObjectId, chatId: ObjectId, image: MultipartFile) {
        chatLookupService.requireMember(userId, chatId).requireGroup()
        require(ValidationUtils.validatePicture(image)) { "Image invalid" }

        imageManager.saveProfilePic(
            image = image,
            userId = chatId.toHexString(),
            group = true
        )

        val now = Clock.System.now()
        updateChat(chatId, Update().set("profilePicUpdatedAt", now), now)

        notifyChat(chatId)

        systemMessageService.chatEvent(
            chatId = chatId,
            eventType = SystemEventType.GROUP_PICTURE_CHANGED,
            actorId = userId,
        )
    }

    /**
     * `/chats/settings`, null = unchanged. `muted`: any member, both types, own row. Name and
     * description: any member, GROUP. Delete timer and membersCanAdd: admins, GROUP - one of them
     * from a non-admin rejects the whole request. Everything is checked before the first write. A
     * request that changes nothing writes and sends nothing. A mute change bumps `updatedAt` (the
     * user's other devices learn it through `/chats/sync`) and goes only to the user's own devices.
     * Note: for a chat backed by an event, the creator's next event save overwrites membersCanAdd,
     * and an edit of the event's dates or delete delay re-syncs the timer to the event's own setting.
     */
    fun updateChatSettings(userId: ObjectId, chatId: ObjectId, request: ChatSettingsRequest) {
        val access = chatLookupService.requireMember(userId, chatId)

        val clearExpiry = request.clearExpiresAt == true
        val adminFieldSent = request.expiresAt != null || clearExpiry || request.membersCanAdd != null
        val groupFieldSent = adminFieldSent || request.name != null || request.description != null
        if (groupFieldSent) access.requireGroup()
        if (adminFieldSent) access.requireAdmin()

        request.name?.let { require(ValidationUtils.validateUsername(it)) { "Group name invalid" } }
        request.description?.let { require(ValidationUtils.validateDescription(it)) { "Description invalid" } }
        require(!(clearExpiry && request.expiresAt != null)) { "Set or clear the delete timer, not both" }
        val now = Clock.System.now()
        val requestedExpiry = request.expiresAt?.let { Instant.fromEpochMilliseconds(it) }
        requestedExpiry?.let { require(it > now) { "Expiry date must be in the future" } }

        val chat = access.chat
        val update = Update()
        val nameChanged = request.name != null && request.name != chat.name
        val descriptionChanged = request.description != null && request.description != chat.description
        if (nameChanged) update.set("name", request.name)
        if (descriptionChanged) update.set("description", request.description)
        val newExpiry = if (clearExpiry) null else requestedExpiry ?: chat.expiresAt
        val expiryChanged = newExpiry != chat.expiresAt
        if (expiryChanged) update.set("expiresAt", newExpiry)
        val canAddChanged = request.membersCanAdd != null && request.membersCanAdd != chat.membersCanAdd
        if (canAddChanged) update.set("membersCanAdd", request.membersCanAdd)

        val chatChanged = nameChanged || descriptionChanged || expiryChanged || canAddChanged
        val muteChanged = request.muted != null && request.muted != access.member.muted
        if (!chatChanged && !muteChanged) return

        if (muteChanged) updateMember(access.member, Update().set("muted", request.muted))
        updateChat(chatId, update, now)

        if (chatChanged) notifyChat(chatId) else notifyChat(chatId, onlyTo = userId)

        if (nameChanged) {
            systemMessageService.chatEvent(
                chatId = chatId,
                eventType = SystemEventType.GROUP_NAME_CHANGED,
                actorId = userId,
                text = request.name,
                previousText = chat.name,
            )
        }
        if (descriptionChanged) {
            systemMessageService.chatEvent(
                chatId = chatId,
                eventType = SystemEventType.GROUP_DESCRIPTION_CHANGED,
                actorId = userId,
            )
        }
    }

    /**
     * Internal: sets [Chat.membersCanAdd] without a permission check, for an event edit by its
     * creator. A chat that is gone (deleted meanwhile) or already has the value is left alone.
     */
    fun setMembersCanAdd(chatId: ObjectId, membersCanAdd: Boolean) {
        val chat = chatLookupService.getChat(chatId) ?: return
        if (chat.membersCanAdd == membersCanAdd) return

        updateChat(chatId, Update().set("membersCanAdd", membersCanAdd))
        notifyChat(chatId)
    }

    /**
     * Keep a chat's expiry in sync with the event it belongs to (event startDate, or closeDate
     * if set, plus the event's creator-chosen [com.lerchenflo.schneaggchatv3server.events.eventmodel.GroupDeleteDelay])
     */
    fun setChatExpiresAt(chatId: ObjectId, expiresAt: Instant?) {
        val chat = chatLookupService.getChat(chatId) ?: chatError(ChatError.CHAT_NOT_FOUND)
        if (chat.expiresAt == expiresAt) return

        updateChat(chatId, Update().set("expiresAt", expiresAt))
        notifyChat(chatId)
    }


    // ---- Members ----

    /** Under the chat's lock ([ChatLocks]): two member changes at the same moment end as one after the other. */
    fun performUserAction(userAction: ChatMemberAction, requestingUser: ObjectId, targetUserId: ObjectId, chatId: ObjectId) =
        synchronized(ChatLocks.of(chatId)) { changeMembers(userAction, requestingUser, targetUserId, chatId) }

    private fun changeMembers(userAction: ChatMemberAction, requestingUser: ObjectId, targetUserId: ObjectId, chatId: ObjectId) {
        val access = chatLookupService.requireMember(requestingUser, chatId).requireGroup()
        val chat = access.chat
        val members = chatLookupService.getMembers(chatId)
        val isAdmin = access.member.role == ChatRole.ADMIN
        val target = members.firstOrNull { it.userId == targetUserId }

        val now = Clock.System.now()

        // Captured while running the mutation below, then emitted once at the very end - after
        // the chat has been notified, so a client (e.g. one just ADD_USER'd) always learns the
        // chat exists before it receives a system message addressed to it.
        var pendingEvent: SystemEventType? = null

        // Same idea for the connected event's participation change, emitted after the chat update
        // so the added member knows the chat before they are told they are attending its event, and
        // a leaving member no longer counts when the event's free places are checked.
        var pendingEventUpdate: Event? = null

        // A member who left or got removed is no longer in the chat response, but still has to
        // learn it on every device of theirs (chatchange with left = true).
        var removedMemberId: ObjectId? = null

        when (userAction) {
            ChatMemberAction.ADD_USER -> {
                if (!isAdmin && chat.membersCanAdd != true) chatError(ChatError.CHAT_ADMIN_ONLY)
                requireFriend(requestingUser, targetUserId, "add_group_user_not_friend")

                val connectedEvent = eventsLookupService.findByChatId(chatId)

                // In an event's chat a member does not add anyone: the friend is only invited to
                // the event and joins it (and with that the chat) themselves. The chat is untouched.
                if (!isAdmin && connectedEvent != null) {
                    inviteToEvent(connectedEvent, inviterId = requestingUser, inviteeId = targetUserId)
                    return
                }

                // The same cap /events/join enforces, an admin can not get around it
                addMember(chatId = chatId, memberId = targetUserId, timeStamp = now, event = connectedEvent)

                // Being in an event's chat is what counts as accepting that event, so an admin
                // putting someone in has to write that accept as well - the mirror image of the
                // take-back in REMOVE_USER below.
                connectedEvent?.let { event ->
                    // An uninvited member cannot even sync the event they now attend, so the add
                    // is also the invite for an invite-only event.
                    val invited = if (event.visibility == EventVisibility.INVITED_FRIENDS_ONLY) {
                        eventsLookupService.addInvitedUser(event.id, targetUserId)
                    } else {
                        null
                    }

                    pendingEventUpdate = eventsLookupService.upsertParticipation(
                        eventId = event.id,
                        userId = targetUserId,
                        status = EventParticipationStatus.ACCEPTED
                    ) ?: invited
                }

                pendingEvent = SystemEventType.GROUP_MEMBER_ADDED
            }
            ChatMemberAction.REMOVE_USER -> {
                requireAllowed(target != null) { "User is not in this group" }

                // If someone else is removing the user, they must be admin
                if (requestingUser != targetUserId && !isAdmin) chatError(ChatError.CHAT_ADMIN_ONLY)

                // Being in an event's chat is what counts as accepting that event, so leaving it
                // (or being removed) has to take the accept back - otherwise the member shows as
                // going forever, with no way to correct it once the dismiss button is gone.
                // Walking out is a decision, so it reads as DISMISSED; being removed by an admin is
                // not the user's own choice, so that only drops back to SEEN.
                // Runs before the last-member deleteChat path below, which re-reads the event.
                val statusAfterRemoval = if (requestingUser == targetUserId) {
                    EventParticipationStatus.DISMISSED
                } else {
                    EventParticipationStatus.SEEN
                }
                // The creator counts as going for as long as the event exists, so their own entry
                // is never taken back - leaving the chat is not cancelling the event.
                // Once the event happened the accept and the place stay too: whoever was there was there,
                // leaving the chat then is only tidying up (the recap counts the accepts).
                eventsLookupService.findByChatId(chatId)?.takeIf { !it.hasHappened(now) }?.let { event ->
                    val updated = if (targetUserId == event.creatorId) null
                        else eventsLookupService.setParticipationIfPresent(event.id, targetUserId, statusAfterRemoval)
                    // Sent even without a changed answer, and only once the member is out of the chat:
                    // the free place can open a full event for others again
                    pendingEventUpdate = updated ?: event
                }

                // If user is leaving and is the last admin, promote someone
                if (requestingUser == targetUserId && members.none { it.role == ChatRole.ADMIN && it.userId != requestingUser }) {
                    val remaining = members.filter { it.userId != requestingUser }
                    if (remaining.isEmpty()) {
                        // Last person leaving - delete the chat and all members
                        deleteChat(chatId, deletedBy = requestingUser)
                        return // no system message - no chat left
                    }
                    promoteLongestMember(remaining)
                }

                chatLookupService.removeMember(chatId, targetUserId)
                updateChat(chatId, Update(), now, membershipChanged = true)
                removedMemberId = targetUserId

                friendsService.onSharedGroupChanged(listOf(targetUserId), members.map { it.userId })

                // A reconnect would put the event into a chat its creator is no longer in
                forgetPreviousChat(chatId, creatorId = targetUserId)

                pendingEvent = if (requestingUser == targetUserId) {
                    SystemEventType.GROUP_MEMBER_LEFT
                } else {
                    SystemEventType.GROUP_MEMBER_REMOVED
                }
            }

            ChatMemberAction.MAKE_ADMIN -> {
                if (!isAdmin) chatError(ChatError.CHAT_ADMIN_ONLY)
                requireAllowed(target != null) { "User is not in this group" }
                requireAllowed(target.role != ChatRole.ADMIN) { "User is already admin" }

                updateMember(target, Update().set("role", ChatRole.ADMIN))
                updateChat(chatId, Update(), now)

                pendingEvent = SystemEventType.GROUP_ADMIN_GRANTED
            }
            ChatMemberAction.REMOVE_ADMIN -> {
                if (!isAdmin) chatError(ChatError.CHAT_ADMIN_ONLY)
                requireAllowed(target != null) { "User is not in this group" }
                requireAllowed(target.role == ChatRole.ADMIN) { "User is not an admin" }
                requireAllowed(members.count { it.role == ChatRole.ADMIN } > 1) { "Cannot remove the last admin. Promote someone else first." }

                updateMember(target, Update().set("role", ChatRole.MEMBER))
                updateChat(chatId, Update(), now)

                pendingEvent = SystemEventType.GROUP_ADMIN_REVOKED
            }
        }

        notifyChat(chatId, removedMemberIds = listOfNotNull(removedMemberId))

        pendingEventUpdate?.let { event ->
            notificationService.notifyEventUpdate(
                event = event,
                newEntry = false,
                deleted = false
            )
        }

        pendingEvent?.let { eventType ->
            // GROUP_MEMBER_LEFT has no separate target - the actor is the subject of their own event.
            val targets = if (eventType == SystemEventType.GROUP_MEMBER_LEFT) emptyList() else listOf(targetUserId)
            systemMessageService.chatEvent(
                chatId = chatId,
                eventType = eventType,
                actorId = requestingUser,
                targets = targets,
            )
        }
    }

    /**
     * Account deletion: takes [userId] out of every GROUP chat by the rules of a normal leave in
     * [performUserAction]. The longest member takes over from the last admin, and a chat left
     * without members is deleted. DIRECT chats keep both rows (the partner keeps a read-only chat).
     * No system message, because the user's messages and name are gone right after. A failure in one
     * chat must not stop the account deletion halfway.
     */
    fun leaveAllGroupChats(userId: ObjectId) {
        chatLookupService.getAccesses(userId).filter { it.chat.type == ChatType.GROUP }.forEach { access ->
            val chatId = access.chat.id
            runCatching {
                // One chat at a time: never two chat locks at once (see ChatLocks)
                synchronized(ChatLocks.of(chatId)) {
                    val remaining = chatLookupService.getMembers(chatId).filter { it.userId != userId }

                    if (remaining.isEmpty()) {
                        deleteChat(chatId, deletedBy = userId)
                    } else {
                        if (remaining.none { it.role == ChatRole.ADMIN }) promoteLongestMember(remaining)

                        // No onSharedGroupChanged: the account and its rows are gone right after
                        chatLookupService.removeMember(chatId, userId)
                        updateChat(chatId, Update(), membershipChanged = true)
                        notifyChat(chatId)
                    }
                }
            }.onFailure { AppLogger.warn("Leaving chat $chatId on account deletion failed: ${it.message}", user = userId) }
        }
    }

    /** The member with the earliest joinedAt takes over when a chat loses its last admin. */
    private fun promoteLongestMember(members: List<ChatMember>) {
        updateMember(members.minBy { it.joinedAt }, Update().set("role", ChatRole.ADMIN))
    }

    /**
     * A member's ADD_USER in an event's chat: [inviteeId] only goes on the event's invite list,
     * whatever the visibility, and joins through `/events/join` later. No chat change, no
     * participation, no system message. Somebody already in the chat, already invited or the
     * creator is a no-op. Refused once the event can't be joined any more: the invitee would not even
     * see it. The invitee gets the visible invite push (naming [inviterId]) while the event has not
     * ended, everyone else only the silent event update.
     */
    private fun inviteToEvent(event: Event, inviterId: ObjectId, inviteeId: ObjectId) {
        if (inviteeId == event.creatorId || inviteeId in event.invitedUsers) return
        if (event.chatId != null && chatLookupService.isMember(inviteeId, event.chatId)) return

        requireAllowed(!event.isSignupClosed(Clock.System.now())) { "Sign-up is closed" }
        requireAllowed(!eventsLookupService.isFull(event)) { "Event is full" }

        val invited = eventsLookupService.addInvitedUser(event.id, inviteeId) ?: return // invited meanwhile, or gone

        notificationService.notifyEventInvite(
            event = invited,
            inviteeId = inviteeId,
            inviterId = inviterId,
            alert = !invited.hasEnded(Clock.System.now()),
        )
    }

    /**
     * Adds [memberId] to a GROUP chat (admin add, event join): the member row with `joinedAtVersion`
     * = the current message version, then `membershipVersion + 1`. The caller writes the system
     * message about the join afterwards, so the new member sees it (also with SINCE_JOIN).
     * [event] is the chat's event when its user limit applies; it is checked under the chat's lock,
     * so two joins at the same moment can not both take the last place.
     */
    fun addMember(chatId: ObjectId, memberId: ObjectId, timeStamp: Instant = Clock.System.now(), event: Event? = null) {
        synchronized(ChatLocks.of(chatId)) {
            // No new members for a deleted chat (a join can race the chat's delete)
            val chat = chatLookupService.getChat(chatId) ?: chatError(ChatError.CHAT_NOT_FOUND)
            if (chat.type != ChatType.GROUP) chatError(ChatError.CHAT_DIRECT_NOT_ALLOWED)

            val members = chatLookupService.getMembers(chatId)
            requireAllowed(members.none { it.userId == memberId }) { "User is already in this group" }
            requireAllowed(event == null || event.hasRoomFor(memberId, members.map { it.userId }.toSet(), timeStamp)) { "Event is full" }

            val newColor = ColorGenerator.generateUniqueColorsForGroup(members.mapNotNull { it.color }.toSet(), 1).first()

            try {
                chatLookupService.saveMember(ChatMember(
                    chatId = chatId,
                    userId = memberId,
                    joinedAt = timeStamp,
                    joinedAtVersion = versionCounterService.current(SyncCollection.MESSAGES),
                    role = ChatRole.MEMBER,
                    color = newColor,
                ))
            } catch (e: DuplicateKeyException) {
                throw UserMistakeException("User is already in this group")
            }
            updateChat(chatId, Update(), timeStamp, membershipChanged = true)

            friendsService.onSharedGroupChanged(listOf(memberId), members.map { it.userId })
        }
    }

    /**
     * Bump a chat's updatedAt so its sync entry moves to the top for members, for callers that
     * change something the chat response carries outside this service.
     */
    fun touchChat(chatId: ObjectId, timeStamp: Instant = Clock.System.now()) {
        chatLookupService.getChat(chatId) ?: chatError(ChatError.CHAT_NOT_FOUND)
        updateChat(chatId, Update(), timeStamp)
    }


    // ---- Delete ----

    /**
     * User-facing: delete the whole GROUP chat for every member. Admins only, same as the delete
     * timer. A connected event is detached and survives without a chat - deleting the event as well
     * stays with its creator in the event screen.
     */
    fun deleteChatAsAdmin(userId: ObjectId, chatId: ObjectId) {
        chatLookupService.requireMember(userId, chatId).requireAdmin()
        deleteChat(chatId, deletedBy = userId, deleteConnectedEvent = false)
    }

    /**
     * Soft-delete a GROUP chat and all of its members. The single point every chat deletion goes
     * through, so members are always cleaned up and clients are always notified. The chat's
     * messages with their media and its extensions are hard-deleted. A connected event (if any) is
     * detached (chatId set to null) unless [deleteConnectedEvent] is set, then it is deleted too.
     * DIRECT chats are never deleted. Under the chat's lock ([ChatLocks]), so no join slips in.
     */
    fun deleteChat(chatId: ObjectId, deletedBy: ObjectId? = null, deleteConnectedEvent: Boolean = false) =
        synchronized(ChatLocks.of(chatId)) { deleteChatLocked(chatId, deletedBy, deleteConnectedEvent) }

    private fun deleteChatLocked(chatId: ObjectId, deletedBy: ObjectId?, deleteConnectedEvent: Boolean) {
        val chat = chatLookupService.getChat(chatId) ?: return
        if (chat.type != ChatType.GROUP) return
        val members = chatLookupService.getMembers(chatId)

        members.forEach { chatLookupService.removeMember(chatId, it.userId) }
        val memberIds = members.map { it.userId }
        friendsService.onSharedGroupChanged(memberIds, memberIds)

        updateChat(chatId, Update().set("deleted", true), membershipChanged = true)

        imageManager.deleteProfilePic(chatId.toHexString(), group = true)

        // After the members are gone, so no send can slip in behind the purge
        messageLookupService.deleteAllChatMessages(chatId)
        // Clients drop them as unknown ids on the next /chatextensions/sync (and on the chatchange below)
        chatExtensionLookupService.deleteAllChatExtensions(chatId)

        loggingService.log(deletedBy, LogType.GROUP_DELETED)

        notificationService.notifyChatUpdate(chat = chat, members = members, deleted = true)

        eventsLookupService.findByChatId(chatId)?.let { event ->
            if (deleteConnectedEvent) {
                eventsLookupService.deleteEvent(event)
                notificationService.notifyEventUpdate(
                    event = event,
                    newEntry = false,
                    deleted = true
                )
            } else {
                // Atomic, so an edit of the event running at the same moment can not undo it
                eventsLookupService.detachChat(event.id, chatId, previousChatId = null, updatedBy = deletedBy)?.let { detached ->
                    notificationService.notifyEventUpdate(
                        event = detached,
                        newEntry = false,
                        deleted = false
                    )
                }
            }
        }

        // A chat that is gone can not be reconnected to the event it was detached from
        forgetPreviousChat(chatId)
    }

    /**
     * Clears [chatId] as the chat an event can be reconnected to ([Event.previousChatId]), for
     * every event that remembers it, or only those of [creatorId] when set.
     */
    private fun forgetPreviousChat(chatId: ObjectId, creatorId: ObjectId? = null) {
        eventsLookupService.findByPreviousChatId(chatId)
            .filter { creatorId == null || it.creatorId == creatorId }
            .forEach { event ->
                eventsLookupService.clearPreviousChat(event.id, chatId)?.let { updated ->
                    notificationService.notifyEventUpdate(
                        event = updated,
                        newEntry = false,
                        deleted = false
                    )
                }
            }
    }

    /**
     * Permanently deletes every GROUP chat whose [Chat.expiresAt] has passed. The timer of an event
     * chat normally fires after the event (close date, or start date, plus the creator's delay),
     * so the event goes with the chat. When the timer sits ahead of the event's own end (one hour
     * after the start of an event without a close date, moved by hand, or the dates were edited
     * apart), the chat still goes but the event is only detached - an event that is not over yet
     * must never be deleted as a side effect of its chat's timer.
     */
    fun deleteExpiredChats() {
        val now = Clock.System.now()

        chatLookupService.getExpiredChats(now).forEach { chat ->
            val eventEnded = eventsLookupService.findByChatId(chat.id)?.hasEnded(now) ?: true
            deleteChat(chat.id, deletedBy = null, deleteConnectedEvent = eventEnded)
        }
    }
}
