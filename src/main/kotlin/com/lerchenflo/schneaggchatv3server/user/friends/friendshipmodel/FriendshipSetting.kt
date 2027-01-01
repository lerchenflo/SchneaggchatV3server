@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel

import org.bson.types.ObjectId
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.index.CompoundIndex
import org.springframework.data.mongodb.core.index.Indexed
import org.springframework.data.mongodb.core.mapping.Document
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * What one user set for the other one of a [Friendship], one row per friendship and user.
 */
@TypeAlias("friendshipsetting")
@Document("users_friendship_settings")
@CompoundIndex(name = "friendshipId_userId_unique_idx", def = "{'friendshipId': 1, 'userId': 1}", unique = true)
data class FriendshipSetting(
    @Id val id: ObjectId = ObjectId.get(),

    @Indexed val friendshipId: ObjectId, // Which friendship does this setting belong to

    @Indexed val userId: ObjectId, // Which user of the friendship does this setting belong to


    var shareLocation: Boolean = false, //Does this user share this property with the other user
    var shareLastSeen: Boolean = false, //Does this user share this property with the other user
    var shareSpeedHeading: Boolean = false, //Does this user share live speed + heading with the other user
    var shareSnailTrail: Boolean = false, //Does this user share their snail trail (full 24h history) with the other user
    var nickName: String? = null, //Nickname from this user for the other user
    var muted: Boolean = false, //Did this user mute the other
    var allowWake: Boolean = false, //May the other user wake this user (alarm ringtone). Opt-in.


    var createdAt: Instant = Clock.System.now(),
    var updatedAt: Instant = Clock.System.now()
)

//Snail trail history is capped by the 24h location TTL -> at most 24 hours of trail.
const val MAX_SNAIL_TRAIL_HOURS = 24