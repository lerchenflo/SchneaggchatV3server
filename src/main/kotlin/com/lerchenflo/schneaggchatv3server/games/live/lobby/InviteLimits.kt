package com.lerchenflo.schneaggchatv3server.games.live.lobby

import com.lerchenflo.schneaggchatv3server.games.live.LiveLimits
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import org.bson.types.ObjectId

/**
 * Who invited whom lately, across all lobbies, so nobody floods a friend from ever new lobbies. Not
 * thread-safe: [LobbyManager] guards it with its lock.
 */
class InviteLimits {

    private class Sent(val inviterId: ObjectId, val inviteeId: ObjectId, val asNotification: Boolean, val at: Long)

    private val sent = ArrayDeque<Sent>()

    /** Null when the invite may go out. */
    fun refusal(inviterId: ObjectId, inviteeId: ObjectId, asNotification: Boolean, now: Long): ErrorCode? {
        val sameKind = sent.filter { it.inviterId == inviterId && it.asNotification == asNotification }
        val cooldown = if (asNotification) LiveLimits.NOTIFICATION_COOLDOWN_MS else LiveLimits.INVITE_COOLDOWN_MS
        return when {
            sameKind.any { it.inviteeId == inviteeId && now - it.at < cooldown } -> ErrorCode.ALREADY_INVITED
            asNotification && sameKind.count { now - it.at < HOUR_MS } >= LiveLimits.NOTIFICATIONS_PER_HOUR -> ErrorCode.TOO_MANY_INVITES
            else -> null
        }
    }

    fun record(inviterId: ObjectId, inviteeId: ObjectId, asNotification: Boolean, now: Long) {
        sent += Sent(inviterId, inviteeId, asNotification, now)
    }

    fun forgetOld(now: Long) {
        sent.removeAll { now - it.at >= if (it.asNotification) HOUR_MS else LiveLimits.INVITE_COOLDOWN_MS }
    }

    private companion object {
        const val HOUR_MS = 60 * 60_000L
    }
}
