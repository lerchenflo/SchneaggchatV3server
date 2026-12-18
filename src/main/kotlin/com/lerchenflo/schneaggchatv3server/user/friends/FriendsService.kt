package com.lerchenflo.schneaggchatv3server.user.friends

import com.lerchenflo.schneaggchatv3server.tags.TagService
import com.lerchenflo.schneaggchatv3server.message.system.SystemMessageService
import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.Friendship
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.FriendshipSetting
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.FriendshipStatus
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.LogType
import com.lerchenflo.schneaggchatv3server.util.LoggingService
import com.lerchenflo.schneaggchatv3server.util.requireOrLog
import com.lerchenflo.schneaggchatv3server.chat.ChatLookupService
import org.bson.types.ObjectId
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException
import kotlin.time.Clock

@Component
class FriendsService(
    private val friendsLookupService: FriendsLookupService,
    private val userLookupService: UserLookupService,
    private val loggingService: LoggingService,
    private val notificationService: NotificationService,
    private val friendsSettingsService: FriendsSettingsService,
    private val systemMessageService: SystemMessageService,
    private val chatLookupService: ChatLookupService,
    private val tagService: TagService,
) {

    /**
     * Send a friend request from one user to another
     * @return The created Friendship or existing one if already exists
     * @throws IllegalArgumentException if users try to friend themselves
     */
    fun sendFriendRequest(fromUserId: ObjectId, toUserId: ObjectId): Friendship {
        require(fromUserId != toUserId) { "Users cannot send friend requests to themselves" }
        // A request towards an id without a user would leave a pending row nobody can ever answer
        if (userLookupService.findById(toUserId) == null) throw ResponseStatusException(HttpStatus.NOT_FOUND, "User not found")

        // Check if friendship already exists (in any direction)
        val existing = friendsLookupService.findFriendship(fromUserId, toUserId)

        loggingService.log(
            userId = fromUserId,
            logType = LogType.FRIEND_REQUEST_SENT,
        )

        if (existing != null) return answerExisting(existing, fromUserId, toUserId)

        // Create new friendship request
        val friendship = Friendship(
            userId1 = minOf(fromUserId, toUserId),
            userId2 = maxOf(fromUserId, toUserId),
            requesterId = fromUserId,
            status = FriendshipStatus.PENDING
        )

        // Both users can send at the same moment: the unique index keeps one row, and the other
        // request is answered like the second one of two in a row (it accepts the first)
        val saved = friendsLookupService.insertIfNew(friendship)
            ?: return answerExisting(
                friendsLookupService.findFriendship(fromUserId, toUserId)
                    ?: throw ResponseStatusException(HttpStatus.CONFLICT, "The friendship changed at the same moment"),
                fromUserId,
                toUserId,
            )

        notifyNewFriendRequest(fromUserId, toUserId)

        return saved
    }

    /** A request towards a user who already has a row with the sender. */
    private fun answerExisting(existing: Friendship, fromUserId: ObjectId, toUserId: ObjectId): Friendship =
        when (existing.status) {
            FriendshipStatus.ACCEPTED -> {
                // Already friends. Nothing changes, but the requesting device evidently has a
                // stale view - push it the real one.
                notificationService.notifyRelationChange(recipientId = fromUserId, otherUserId = toUserId)
                existing
            }
            FriendshipStatus.PENDING -> {
                // If the other user already sent a request, auto-accept
                if (existing.requesterId == toUserId) {
                    acceptFriendRequest(existing, acceptingUserId = fromUserId)
                } else {
                    // Request already sent - same stale-view case as above
                    notificationService.notifyRelationChange(recipientId = fromUserId, otherUserId = toUserId)
                    existing
                }
            }
            FriendshipStatus.DECLINED -> {
                // Resend request - update existing record. The requester must become the
                // sender: keeping the old one would let the user who declined send a request
                // and then "accept" it themselves on their next addfriend call.
                val resent = existing.copy(
                    requesterId = fromUserId,
                    status = FriendshipStatus.PENDING,
                    updatedAt = Clock.System.now(),
                )
                friendsLookupService.saveFriendship(resent).also {
                    notifyNewFriendRequest(fromUserId, toUserId)
                }
            }
            // A client error, not a server one (an IllegalStateException would end as a 500)
            FriendshipStatus.BLOCKED ->
                throw ResponseStatusException(HttpStatus.FORBIDDEN, "Cannot send friend request - user is blocked")
        }

    /**
     * Pushes a just-saved pending request to both users. Runs after the save: the receiver's
     * client runs a sync as soon as the FriendRequest event arrives, and must find the request.
     */
    private fun notifyNewFriendRequest(fromUserId: ObjectId, toUserId: ObjectId) {
        notificationService.notifyRelationChange(recipientId = fromUserId, otherUserId = toUserId)
        notificationService.notifyRelationChange(recipientId = toUserId, otherUserId = fromUserId)

        notificationService.notifyFriendRequest(
            requestingUser = fromUserId,
            receivingUser = toUserId,
            accepted = false
        )
    }

    /**
     * Accept a pending friend request
     * @param friendship the pending row as the caller read it. Not read again here: another device of
     * the user can accept in between, and that must end in the accepted row below, not in an error.
     */
    private fun acceptFriendRequest(friendship: Friendship, acceptingUserId: ObjectId): Friendship {
        val requesterId = friendship.requesterId

        // One step from PENDING: of two accepts at the same moment (two devices) only one goes on to
        // the chat and the system message; the other answers with the accepted row
        val saved = friendsLookupService.acceptIfPending(friendship.id)
            ?: return friendsLookupService.findFriendship(acceptingUserId, requesterId)
                ?.takeIf { it.status == FriendshipStatus.ACCEPTED }
                ?.also { notificationService.notifyRelationChange(recipientId = acceptingUserId, otherUserId = requesterId) }
                ?: throw ResponseStatusException(HttpStatus.CONFLICT, "The friendship changed at the same moment")

        AppLogger.info("New friendship saved")

        //After the save, like notifyNewFriendRequest: the requester's client syncs on FriendRequest
        notificationService.notifyRelationChange(recipientId = acceptingUserId, otherUserId = requesterId)
        notificationService.notifyRelationChange(recipientId = requesterId, otherUserId = acceptingUserId)

        notificationService.notifyFriendRequest(
            requestingUser = acceptingUserId,
            receivingUser = requesterId,
            accepted = true,
        )

        // The DIRECT chat (new, or the old one after unfriend / block), told to both sides before
        // the system message goes into it
        val chat = chatLookupService.getOrCreateDirectChat(acceptingUserId, requesterId)
        notificationService.notifyChatUpdate(chat = chat, members = chatLookupService.getMembers(chat.id))

        systemMessageService.friendshipAccepted(
            acceptingUserId = acceptingUserId,
            requesterId = requesterId,
        )

        return saved
    }

    /**
     * Decline a pending friend request (received), or cancel one the caller sent: the row is deleted.
     * Without a pending request (already declined or cancelled, so a resent offline deny) nothing
     * changes and nothing is sent.
     * @param decliningUserId the user which declines the request
     * @param requesterId the other user of the request
     * @throws ResponseStatusException 409 when the two are friends (accepted in the meantime)
     */
    fun declineFriendRequest(decliningUserId: ObjectId, requesterId: ObjectId) {
        val friendship = friendsLookupService.findFriendship(decliningUserId, requesterId)
        if (friendship?.status != FriendshipStatus.PENDING) return refuseUnlessNoRequest(friendship)

        //You can only deny friend requests from the other user, or cancel your own
        requireOrLog(
            "decline_friend_request_not_involved",
            friendship.requesterId == requesterId /* Decline request from others*/
                || friendship.requesterId == decliningUserId /* Decline your own request (you requested and you decline)*/,
            { "Unauthorized friend request action - user: ${userLookupService.getUsername(decliningUserId)}, action: DECLINE, requester: ${userLookupService.getUsername(requesterId)}: Not the recipient" }
        ) { "Only the recipient can decline a friend request" }

        // Only while still pending: an accept at the same moment keeps the friendship
        if (!friendsLookupService.deleteIfPending(friendship.id)) {
            val now = friendsLookupService.findFriendship(decliningUserId, requesterId)
            if (now?.status == FriendshipStatus.PENDING) {
                throw ResponseStatusException(HttpStatus.CONFLICT, "The friendship changed at the same moment")
            }
            return refuseUnlessNoRequest(now)
        }
        friendsSettingsService.deleteFriendshipSettings(friendship.id)
        touchBoth(decliningUserId, requesterId)

        //No friendship left: the other user is deleted, or a simple row while the two share a chat
        notificationService.notifyRelationChange(recipientId = decliningUserId, otherUserId = requesterId)
        notificationService.notifyRelationChange(recipientId = requesterId, otherUserId = decliningUserId)
    }

    /** A deny that found no pending row: none left (or an old DECLINED one) is a no-op, friends and a block are refused. */
    private fun refuseUnlessNoRequest(friendship: Friendship?) {
        when (friendship?.status) {
            null, FriendshipStatus.DECLINED, FriendshipStatus.PENDING -> Unit
            FriendshipStatus.ACCEPTED -> throw ResponseStatusException(HttpStatus.CONFLICT, "Already friends")
            FriendshipStatus.BLOCKED -> throw IllegalArgumentException("Cannot decline - friendship status is BLOCKED")
        }
    }

    /**
     * Remove/unfriend a user
     */
    fun removeFriend(userId: ObjectId, friendId: ObjectId) {
        val friendship = friendsLookupService.findFriendship(userId, friendId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Friendship not found")

        deleteFriendship(friendship)
        touchBoth(userId, friendId)
        // A partner must be a friend: the shown link breaks on both sides
        tagService.breakPartnerLink(userId, friendId)

        //No friendship left: the other user is deleted, or a simple row while the two share a chat
        notificationService.notifyRelationChange(recipientId = userId, otherUserId = friendId)
        notificationService.notifyRelationChange(recipientId = friendId, otherUserId = userId)
    }

    /**
     * The friendship row between the two is gone, and with it its timestamp. While they share a chat
     * `/users/sync` goes on with the users' own `updatedAt`, so it has to move: otherwise a device
     * that was offline keeps the old friend or request row.
     */
    private fun touchBoth(userA: ObjectId, userB: ObjectId) {
        val now = Clock.System.now()
        userLookupService.touchUpdatedAt(userA, now)
        userLookupService.touchUpdatedAt(userB, now)
    }

    /**
     * Block a user - prevents any future friend requests
     */
    fun blockUser(blockingUserId: ObjectId, blockedUserId: ObjectId): Friendship {
        val existing = friendsLookupService.findFriendship(blockingUserId, blockedUserId)

        val friendship = existing?.copy(
            status = FriendshipStatus.BLOCKED,
            requesterId = blockingUserId,
            updatedAt = Clock.System.now()
        ) ?: Friendship(
            userId1 = minOf(blockingUserId, blockedUserId),
            userId2 = maxOf(blockingUserId, blockedUserId),
            requesterId = blockingUserId,
            status = FriendshipStatus.BLOCKED
        )

        return friendsLookupService.saveFriendship(friendship).also {
            // A partner must be a friend: the shown link breaks on both sides
            tagService.breakPartnerLink(blockingUserId, blockedUserId)
        }
    }

    /**
     * Unblock a user
     */
    fun unblockUser(unblockingUserId: ObjectId, blockedUserId: ObjectId): Boolean {
        val friendship = friendsLookupService.findFriendship(unblockingUserId, blockedUserId)
            ?: return false

        require(friendship.status == FriendshipStatus.BLOCKED) {
            "User is not blocked"
        }

        deleteFriendship(friendship)
        return true
    }


    fun deleteFriendship(friendship: Friendship) {
        friendsSettingsService.deleteFriendshipSettings(friendship.id)

        friendsLookupService.deleteFriendshipEntry(friendship)
    }

    /**
     * Set what the requesting user shares with a specific friend on the live map. This is a full
     * replacement of that friend's per-friend map-sharing state, so the client sends every field.
     * @param userId the user changing their own sharing settings
     * @param friendId the friend these settings apply to
     * @param share whether userId shares their location with friendId
     * @param shareSpeedHeading whether userId shares live speed + heading with friendId
     * @param shareSnailTrail whether userId shares their snail trail (full 24h history) with friendId
     * @return whether the own row of [userId] changed too (its derived `locationShared` flipped)
     * @throws ResponseStatusException NOT_FOUND if there is no friendship between the two users
     * @throws IllegalArgumentException if the friendship is not currently ACCEPTED
     */
    fun setLocationSharing(
        userId: ObjectId,
        friendId: ObjectId,
        share: Boolean,
        shareSpeedHeading: Boolean = false,
        shareSnailTrail: Boolean = false,
    ): Boolean {
        (val id, val status) = friendsLookupService.findFriendship(userId, friendId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Friendship not found")

        require(status == FriendshipStatus.ACCEPTED) {
            "Cannot change location sharing - friendship status is $status"
        }

        val existingSetting = friendsSettingsService.getFriendshipSetting(id, userId)
            ?: FriendshipSetting(friendshipId = id, userId = userId)

        val updatedSetting = existingSetting.copy(
            shareLocation = share,
            shareSpeedHeading = shareSpeedHeading,
            shareSnailTrail = shareSnailTrail,
            updatedAt = Clock.System.now(),
        )

        //No-op if nothing actually changed (ignoring the bumped updatedAt)
        if (updatedSetting.copy(updatedAt = existingSetting.updatedAt) == existingSetting) return false

        val sharedBefore = friendsLookupService.hasActiveLocationSharing(userId)
        friendsSettingsService.saveFriendshipSetting(updatedSetting)

        //Only the changing user's own devices need the new flags - the friend's row on their side
        //does not carry what the changing user shares with them.
        notificationService.notifyRelationChange(recipientId = userId, otherUserId = friendId)

        //The own row's locationShared is derived from all friendships, so it flips with the first
        //friend shared with and the last one stopped
        val ownRowChanged = friendsLookupService.hasActiveLocationSharing(userId) != sharedBefore
        if (ownRowChanged) {
            userLookupService.findById(userId)?.let { notificationService.notifyOwnUserUpdate(it) }
        }
        return ownRowChanged
    }

    /**
     * Set whether [friendId] is allowed to wake [userId] (play an alarm on their devices).
     * The setting is owned by [userId] - it grants the friend a permission over them, so only the
     * user being woken can ever change it.
     * @throws ResponseStatusException NOT_FOUND if there is no friendship between the two users
     * @throws IllegalArgumentException if the friendship is not currently ACCEPTED
     */
    fun setWakePermission(
        userId: ObjectId,
        friendId: ObjectId,
        allowWake: Boolean,
    ) {
        val friendship = friendsLookupService.findFriendship(userId, friendId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Friendship not found")

        require(friendship.status == FriendshipStatus.ACCEPTED) {
            "Cannot change wake permission - friendship status is ${friendship.status}"
        }

        val existingSetting = friendsSettingsService.getFriendshipSetting(friendship.id, userId)
            ?: FriendshipSetting(friendshipId = friendship.id, userId = userId)

        if (existingSetting.allowWake == allowWake) return

        friendsSettingsService.saveFriendshipSetting(
            existingSetting.copy(
                allowWake = allowWake,
                updatedAt = Clock.System.now(),
            )
        )

        //The friend sees the result as canWakeThisFriend. With the master switch off it stays false,
        //so they get nothing; switching it on sends the row to all friends (UserService.setWakeGlobal).
        val friendViewChanged = userLookupService.findById(userId)?.allowWakeGlobal == true

        //The friend's sync only looks at their own setting row, so bump the friendship for them
        if (friendViewChanged) friendsLookupService.touchFriendship(friendship.id)

        notificationService.notifyRelationChange(recipientId = userId, otherUserId = friendId)
        if (friendViewChanged) notificationService.notifyRelationChange(recipientId = friendId, otherUserId = userId)
    }

    /**
     * [changedUserIds] joined or left a group whose other members are [otherUserIds] (or the group
     * was created or deleted: then both are all of its members). With "friends and groups", a
     * shared group decides picture access for a pending, declined or blocked friendship, so each
     * such row between the two sides is bumped (next /users/sync) and pushed to both sides, like a
     * friendship change. Accepted friends always see each other's picture and are left alone. A row
     * is also bumped when the two still share another group - a harmless extra resend.
     */
    fun onSharedGroupChanged(changedUserIds: Collection<ObjectId>, otherUserIds: Collection<ObjectId>) {
        val others = otherUserIds.toSet()
        val handled = mutableSetOf<ObjectId>()

        changedUserIds.toSet().forEach { userId ->
            friendsLookupService.getNonAcceptedRowsBetween(userId, others - userId)
                .filter { handled.add(it.id) }
                .forEach { row ->
                    friendsLookupService.touchFriendship(row.id)
                    notificationService.notifyRelationChange(recipientId = row.userId1, otherUserId = row.userId2)
                    notificationService.notifyRelationChange(recipientId = row.userId2, otherUserId = row.userId1)
                }
        }
    }

}
