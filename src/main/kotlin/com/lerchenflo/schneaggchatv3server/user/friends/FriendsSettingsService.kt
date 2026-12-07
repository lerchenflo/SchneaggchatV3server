package com.lerchenflo.schneaggchatv3server.user.friends

import com.lerchenflo.schneaggchatv3server.repository.FriendshipSettingsRepository
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.FriendshipSetting
import org.bson.types.ObjectId
import org.springframework.stereotype.Component

@Component
class FriendsSettingsService(
    //private val friendsLookupService: FriendsLookupService,

    private val friendshipSettingsRepository: FriendshipSettingsRepository

) {

    fun getFriendshipSetting(friendshipId: ObjectId, userId: ObjectId): FriendshipSetting? {
        return friendshipSettingsRepository.findByFriendshipIdAndUserId(friendshipId, userId)
    }

    fun saveFriendshipSetting(friendshipSetting: FriendshipSetting) : FriendshipSetting {
        return friendshipSettingsRepository.save(friendshipSetting)
    }

    /** Deletes the settings of both sides. */
    fun deleteFriendshipSettings(friendshipId: ObjectId) {
        friendshipSettingsRepository.deleteByFriendshipId(friendshipId)
    }

}