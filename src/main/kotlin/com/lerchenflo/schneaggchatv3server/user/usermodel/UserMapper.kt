package com.lerchenflo.schneaggchatv3server.user.usermodel

import com.lerchenflo.schneaggchatv3server.tags.model.UserTagResponse
import com.lerchenflo.schneaggchatv3server.tags.model.toOwnTagResponses
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.FriendshipStatus
import org.bson.types.ObjectId

/**
 * Builds this user's [UserResponse.SelfUserResponse]. The single construction site for the
 * self-user DTO, used by both /users/sync ([com.lerchenflo.schneaggchatv3server.user.UserService.serializeSyncUser])
 * and the realtime push ([com.lerchenflo.schneaggchatv3server.notifications.NotificationService.notifyUserUpdate]) -
 * building it twice by hand previously let fields (e.g. allowWakeGlobal) silently drop out of the
 * socket push.
 */
fun User.toSelfUserResponse(locationShared: Boolean, updatedAt: Long? = null): UserResponse.SelfUserResponse {
    return UserResponse.SelfUserResponse(
        id = id.toHexString(),
        username = username,
        updatedAt = updatedAt ?: this.updatedAt.toEpochMilliseconds(),
        profilePicUpdatedAt = profilePicUpdatedAt.toEpochMilliseconds(),
        tags = tags.toOwnTagResponses(),
        birthDate = birthDate,
        userDescription = userDescription,
        userStatus = userStatus,
        phoneNumber = phoneNumber,
        email = email,
        emailVerifiedAt = emailVerifiedAt?.toEpochMilliseconds(),
        createdAt = createdAt.toEpochMilliseconds(),
        locationShared = locationShared,
        allowWakeGlobal = allowWakeGlobal,
        settings = settings,
    )
}

/**
 * Builds this user's [UserResponse.FriendUserResponse] for one friend. The single construction site
 * for the friend DTO, for the same reason as [toSelfUserResponse]: the client replaces the whole
 * user row with it, so a field forgotten in one hand-built copy silently resets that value.
 * The sharing / wake flags are the RECIPIENT's own settings towards this user, except
 * [otherUserAllowsViewerToWake]: this user's own setting towards the recipient. Accepted friends
 * always see each other's picture (every visibility value includes friends). [tags] is the friend's
 * view from ProfileAccessService.visibleTags (expired entries out, partner only when mutual).
 */
fun User.toFriendUserResponse(
    tags: List<UserTagResponse>,
    requesterId: ObjectId?,
    nickName: String?,
    shareLocation: Boolean,
    shareSpeedHeading: Boolean,
    shareSnailTrail: Boolean,
    allowWake: Boolean,
    otherUserAllowsViewerToWake: Boolean = false,
    updatedAt: Long? = null,
): UserResponse.FriendUserResponse {
    return UserResponse.FriendUserResponse(
        id = id.toHexString(),
        username = username,
        updatedAt = updatedAt ?: this.updatedAt.toEpochMilliseconds(),
        profilePicUpdatedAt = profilePicUpdatedAt.toEpochMilliseconds(),
        tags = tags,
        requesterId = requesterId?.toHexString(),
        birthDate = birthDate,
        userDescription = userDescription,
        userStatus = userStatus,
        nickName = nickName,
        phoneNumber = phoneNumber,
        shareLocation = shareLocation,
        shareSpeedHeading = shareSpeedHeading,
        shareSnailTrail = shareSnailTrail,
        allowWake = allowWake,
        canWakeThisFriend = allowWakeGlobal && otherUserAllowsViewerToWake,
        lastSeen = lastSeen.toEpochMilliseconds(),
    )
}

/**
 * Builds this user's [UserResponse.SimpleUserResponse] (pending, declined or blocked row).
 * [profilePicVisible] and [tags] (the viewer's view, ProfileAccessService.visibleTags) come from
 * ProfileAccessService; a hidden picture sends a null timestamp.
 */
fun User.toSimpleUserResponse(
    friendShipStatus: FriendshipStatus?,
    requesterId: ObjectId?,
    profilePicVisible: Boolean,
    tags: List<UserTagResponse>,
    updatedAt: Long? = null,
): UserResponse.SimpleUserResponse {
    return UserResponse.SimpleUserResponse(
        id = id.toHexString(),
        username = username,
        updatedAt = updatedAt ?: this.updatedAt.toEpochMilliseconds(),
        profilePicUpdatedAt = profilePicUpdatedAt.toEpochMilliseconds().takeIf { profilePicVisible },
        tags = tags,
        friendShipStatus = friendShipStatus,
        requesterId = requesterId?.toHexString(),
    )
}

/**
 * This user as seen by the viewer whose [interaction] it is - the shape `/users/sync` hands out:
 * the friend row for an accepted friendship, the simple row for anything else, also without a
 * friendship row (null [interaction]: the two only share a chat). `updatedAt` is the
 * newer of the user's and the friendship's last change, so a client that stores it does not get
 * the same row again on its next sync. [profilePicVisible] is the viewer's access to this user's
 * picture (only matters for the simple row), [tags] the viewer's view of the tags (ProfileAccessService).
 */
fun User.toUserResponseFor(
    interaction: FriendsLookupService.UserInteraction?,
    profilePicVisible: Boolean,
    tags: List<UserTagResponse>,
): UserResponse {
    val lastChangedAt = maxOf(
        updatedAt.toEpochMilliseconds(),
        interaction?.lastChanged?.toEpochMilliseconds() ?: 0,
    )

    return if (interaction?.status == FriendshipStatus.ACCEPTED) {
        toFriendUserResponse(
            tags = tags,
            requesterId = interaction.requesterId,
            nickName = interaction.nickName,
            shareLocation = interaction.shareLocation,
            shareSpeedHeading = interaction.shareSpeedHeading,
            shareSnailTrail = interaction.shareSnailTrail,
            allowWake = interaction.allowWake,
            otherUserAllowsViewerToWake = interaction.otherUserAllowsViewerToWake,
            updatedAt = lastChangedAt,
        )
    } else {
        toSimpleUserResponse(
            friendShipStatus = interaction?.status,
            requesterId = interaction?.requesterId,
            profilePicVisible = profilePicVisible,
            tags = tags,
            updatedAt = lastChangedAt,
        )
    }
}

/** This user as a `/users/lookup` entry. [profilePicVisible] comes from ProfileAccessService. */
fun User.toLookedUpUserResponse(profilePicVisible: Boolean): LookedUpUserResponse {
    return LookedUpUserResponse(
        id = id.toHexString(),
        username = username,
        profilePicUpdatedAt = profilePicUpdatedAt.toEpochMilliseconds().takeIf { profilePicVisible },
    )
}
