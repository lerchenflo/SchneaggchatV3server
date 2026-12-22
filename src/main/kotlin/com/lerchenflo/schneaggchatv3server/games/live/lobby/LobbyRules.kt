package com.lerchenflo.schneaggchatv3server.games.live.lobby

import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.JoinAs
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LobbyPhase
import com.lerchenflo.schneaggchatv3server.games.live.protocol.Visibility
import org.bson.types.ObjectId

/** Who may see and join a lobby (plan section 5.2). */
object LobbyRules {

    private fun isOpenFor(lobby: Lobby, userId: ObjectId, friends: Set<ObjectId>, now: Long): Boolean =
        lobby.validInvite(userId, now) != null || when (lobby.visibility) {
            Visibility.PUBLIC -> true
            Visibility.FRIENDS -> lobby.hostId in friends
            Visibility.PRIVATE -> false
        }

    fun canSee(lobby: Lobby, userId: ObjectId, friends: Set<ObjectId>, now: Long): Boolean = when {
        userId in lobby.members -> true
        lobby.isKicked(userId) -> false
        else -> isOpenFor(lobby, userId, friends, now)
    }

    /** Null when the user may join. */
    fun joinRefusal(lobby: Lobby, userId: ObjectId, friends: Set<ObjectId>, now: Long): ErrorCode? = when {
        userId in lobby.members -> ErrorCode.ALREADY_MEMBER
        lobby.isKicked(userId) -> ErrorCode.KICKED
        !isOpenFor(lobby, userId, friends, now) -> ErrorCode.NOT_ALLOWED
        lobby.isFull -> ErrorCode.LOBBY_FULL
        else -> null
    }

    fun joinAs(lobby: Lobby, userId: ObjectId, friends: Set<ObjectId>, now: Long): JoinAs = when {
        joinRefusal(lobby, userId, friends, now) != null -> JoinAs.NONE
        lobby.phase == LobbyPhase.LOBBY && lobby.hasFreeSeat -> JoinAs.PLAYER
        else -> JoinAs.SPECTATOR
    }
}
