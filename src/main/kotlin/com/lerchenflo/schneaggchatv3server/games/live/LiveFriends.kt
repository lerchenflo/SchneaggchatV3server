package com.lerchenflo.schneaggchatv3server.games.live

import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.Friendship
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.FriendshipStatus
import org.bson.types.ObjectId
import org.springframework.stereotype.Component

/** [blocked]: whoever blocked this user or was blocked by them. */
data class LiveContacts(val friends: Set<ObjectId> = emptySet(), val blocked: Set<ObjectId> = emptySet())

@Component
class LiveFriends(private val friendsLookupService: FriendsLookupService) {

    fun of(userId: ObjectId): LiveContacts {
        val friendships = friendsLookupService.getFriendships(userId)
        return LiveContacts(friendships.others(userId, FriendshipStatus.ACCEPTED), friendships.others(userId, FriendshipStatus.BLOCKED))
    }

    private fun List<Friendship>.others(userId: ObjectId, status: FriendshipStatus): Set<ObjectId> =
        filter { it.status == status }.map { if (it.userId1 == userId) it.userId2 else it.userId1 }.toSet()
}
