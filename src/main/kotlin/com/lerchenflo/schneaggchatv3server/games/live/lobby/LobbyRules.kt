package com.lerchenflo.schneaggchatv3server.games.live.lobby

import com.lerchenflo.schneaggchatv3server.games.live.LiveContacts
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.JoinAs
import com.lerchenflo.schneaggchatv3server.games.live.protocol.Visibility
import org.bson.types.ObjectId

/** Who may see and join a lobby (plan section 5.2). */
object LobbyRules {

    private fun isOpenFor(lobby: Lobby, userId: ObjectId, contacts: LiveContacts, now: Long): Boolean =
        lobby.validInvite(userId, now) != null || when (lobby.visibility) {
            Visibility.PUBLIC -> true
            Visibility.FRIENDS -> lobby.hostId in contacts.friends
            Visibility.PRIVATE -> false
        }

    fun canSee(lobby: Lobby, userId: ObjectId, contacts: LiveContacts, now: Long): Boolean = when {
        userId in lobby.members -> true
        lobby.hostId in contacts.blocked || lobby.isKicked(userId) -> false
        else -> isOpenFor(lobby, userId, contacts, now)
    }

    /** Strangers in the lobby learn nothing about who else was asked. */
    fun visibleInvites(lobby: Lobby, viewerId: ObjectId, contacts: LiveContacts): List<LobbyInvite> =
        if (lobby.wasInvited(viewerId)) lobby.invites.values.toList()
        else lobby.invites.values.filter { it.invitedBy == viewerId || it.userId in contacts.friends }

    /** Null when the user may join. */
    fun joinRefusal(lobby: Lobby, userId: ObjectId, contacts: LiveContacts, features: Set<String>, now: Long): ErrorCode? = when {
        userId in lobby.members -> ErrorCode.ALREADY_MEMBER
        // Same answer as for an unknown lobby: nobody learns about the block
        lobby.hostId in contacts.blocked -> ErrorCode.LOBBY_NOT_FOUND
        lobby.isKicked(userId) -> ErrorCode.KICKED
        !isOpenFor(lobby, userId, contacts, now) -> ErrorCode.NOT_ALLOWED
        lobby.isFull || lobby.isTooBigFor(features) -> ErrorCode.LOBBY_FULL
        else -> null
    }

    fun joinAs(lobby: Lobby, userId: ObjectId, contacts: LiveContacts, features: Set<String>, now: Long): JoinAs = when {
        joinRefusal(lobby, userId, contacts, features, now) != null -> JoinAs.NONE
        lobby.wouldPlay(userId) -> JoinAs.PLAYER
        else -> JoinAs.SPECTATOR
    }
}
