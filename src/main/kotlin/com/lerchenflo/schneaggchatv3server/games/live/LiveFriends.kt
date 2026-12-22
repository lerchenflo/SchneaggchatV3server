package com.lerchenflo.schneaggchatv3server.games.live

import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import org.bson.types.ObjectId
import org.springframework.stereotype.Component

@Component
class LiveFriends(private val friendsLookupService: FriendsLookupService) {
    fun of(userId: ObjectId): Set<ObjectId> = friendsLookupService.getFriends(userId).toSet()
}
