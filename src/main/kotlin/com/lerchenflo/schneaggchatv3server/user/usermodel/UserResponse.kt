package com.lerchenflo.schneaggchatv3server.user.usermodel

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.lerchenflo.schneaggchatv3server.tags.model.UserTagResponse
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.FriendshipStatus


/**
 * Response to use when syncing users
 */
@JsonTypeInfo(
    use = JsonTypeInfo.Id.NAME,
    include = JsonTypeInfo.As.PROPERTY,
    property = "_class"
)
@JsonSubTypes(
    JsonSubTypes.Type(value = UserResponse.SimpleUserResponse::class, name = "simple"),
    JsonSubTypes.Type(value = UserResponse.FriendUserResponse::class, name = "friend"),
    JsonSubTypes.Type(value = UserResponse.SelfUserResponse::class, name = "self")
)
sealed interface UserResponse {

    //Common data which every response contains
    val id: String
    val username: String
    val updatedAt: Long

    // Null when the requester may not see this user's picture (owner's ProfileVisibility).
    // Never null on the own user.
    val profilePicUpdatedAt: Long?

    // Tags in the owner's order, only the groups the owner's tagVisibility (or the group default) shows
    // to the requester; expired looking-for entries and a one-sided partner left out. The own user gets
    // everything (expired entries and own partnerId included).
    val tags: List<UserTagResponse>

    //Response for a user (Not yourself and not your friend)
    data class SimpleUserResponse(
        override val id: String,
        override val username: String,
        override val updatedAt: Long,
        override val profilePicUpdatedAt: Long?,
        override val tags: List<UserTagResponse>,

        //Custom to simpleuserresponse:
        val friendShipStatus: FriendshipStatus?,
        val requesterId: String?,

        ) : UserResponse

    //Response for a friend (He accepted your request)
    data class FriendUserResponse(
        override val id: String,
        override val username: String,
        override val updatedAt: Long,
        override val profilePicUpdatedAt: Long?,
        override val tags: List<UserTagResponse>,

        val requesterId: String?, //Who requested the friendship

        //Custom to friend response:
        val birthDate: String,
        val userDescription: String,
        val userStatus: String,

        val nickName: String?,

        //Optional phone number, shared with accepted friends
        val phoneNumber: String? = null,

        //What the recipient of this response shares with this friend on the map
        val shareLocation: Boolean = false,
        val shareSpeedHeading: Boolean = false,
        //Whether the recipient shares their snail trail (full 24h history) with this friend
        val shareSnailTrail: Boolean = false,

        //Whether the recipient allows this friend to wake them (alarm ringtone). Opt-in.
        val allowWake: Boolean = false,
        //The other direction: whether the recipient may wake this friend. Display only, WakeService
        //checks again. The friend's master switch and per-friend setting are never sent on their own.
        val canWakeThisFriend: Boolean = false,

        //Last time this friend's final WebSocket session disconnected. Null if never seen offline yet.
        val lastSeen: Long? = null,

        ) : UserResponse

    //Response for yourself (You request your own data)
    data class SelfUserResponse(
        override val id: String,
        override val username: String,
        override val updatedAt: Long,
        override val profilePicUpdatedAt: Long,
        override val tags: List<UserTagResponse>,

        //Custom to friend response
        val birthDate: String,
        val userDescription: String,
        val userStatus: String,

        //Optional phone number, only visible to yourself and accepted friends
        val phoneNumber: String? = null,

        //Custom to own user response:
        val email: String,
        val emailVerifiedAt: Long?,
        val createdAt: Long,

        //Auto-derived: does this user share their location with at least one accepted friend
        val locationShared: Boolean = false,

        //Master switch: may anyone wake this user at all. Opt-in.
        val allowWakeGlobal: Boolean = false,

        //Per-user app settings (theme, language, pinned chats, ...), synced across devices
        val settings: PersonalUserSettings = PersonalUserSettings(),

    ) : UserResponse
}

/**
 * Response to use when showing the new friends screen
 */
data class NewFriendsUserResponse(
    val id: String,
    val username: String,
    val commonFriendCount: Int,
    // Null when the requester may not see this user's picture, as on UserResponse.
    val profilePicUpdatedAt: Long? = null,
    // This user's tags as the requester may see them, as on UserResponse
    val tags: List<UserTagResponse>,
)

/**
 * Reply of `/users/lookup`. In-app data carries user ids instead of names; the client resolves the
 * ids it has no user row for here. Every requested id is in exactly one of the two lists.
 */
data class UserLookupResponse(
    val users: List<LookedUpUserResponse>,
    /** Deleted accounts and ids that never existed - the server can not tell them apart. */
    val deletedUserIds: List<String>,
)

data class LookedUpUserResponse(
    val id: String,
    /** The plain username, never a nickname (the client has its own nicknames). */
    val username: String,
    // Null when the requester may not see this user's picture, as on UserResponse.
    val profilePicUpdatedAt: Long?,
)
