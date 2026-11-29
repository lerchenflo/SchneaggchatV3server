package com.lerchenflo.schneaggchatv3server.user.usermodel

import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.FriendshipStatus
import org.bson.types.ObjectId

/**
 * Who may see a part of a user's profile, chosen by the owner per part: the picture in
 * [PersonalUserSettings.profilePicVisibility], the hobbies (with levels and notes) in
 * [PersonalUserSettings.hobbyVisibility]. Sent and stored by its name.
 */
enum class ProfileVisibility {
    /** Every logged-in user, strangers included (search results, unknown-user popup). Default of the hobbies. */
    PUBLIC,

    /** Accepted friends and everyone who shares a group with the owner (event groups count). Default of the picture. */
    FRIENDS_AND_GROUPS,

    /** Accepted friends only. */
    FRIENDS,
}

/**
 * Whether a viewer may see the part of the owner's profile this setting is for. The viewer is never the
 * owner here - the owner always sees their own profile, callers check that first.
 *
 * [friendshipStatus] and [requesterId] describe the friendship row between the two (null when there
 * is none). [sharesGroup] is only called when the answer depends on it.
 *
 * - A pending request is one-sided: its receiver sees the sender's part whatever the sender chose,
 *   the sender sees the receiver's only when the receiver's setting allows it.
 * - A declined or blocked row unlocks nothing; a public setting or a shared group still shows it.
 */
fun ProfileVisibility.allows(
    ownerId: ObjectId,
    friendshipStatus: FriendshipStatus?,
    requesterId: ObjectId?,
    sharesGroup: () -> Boolean,
): Boolean {
    if (friendshipStatus == FriendshipStatus.PENDING && requesterId == ownerId) return true

    return when (this) {
        ProfileVisibility.PUBLIC -> true
        ProfileVisibility.FRIENDS -> friendshipStatus == FriendshipStatus.ACCEPTED
        ProfileVisibility.FRIENDS_AND_GROUPS -> friendshipStatus == FriendshipStatus.ACCEPTED || sharesGroup()
    }
}
