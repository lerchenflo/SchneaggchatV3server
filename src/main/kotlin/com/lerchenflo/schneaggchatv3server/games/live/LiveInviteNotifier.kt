package com.lerchenflo.schneaggchatv3server.games.live

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameScheduler
import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import org.bson.types.ObjectId
import org.springframework.stereotype.Component
import kotlin.time.Instant

/** Tells a friend who is not in the live games area about an invite, without the caller waiting for the database or the push service. */
@Component
class LiveInviteNotifier(private val notificationService: NotificationService, private val scheduler: LiveGameScheduler) {

    fun notify(inviteeId: ObjectId, inviterId: ObjectId, lobbyId: ObjectId, gameId: String, message: String, expiresAt: Long) {
        scheduler.background.execute {
            try {
                notificationService.notifyGameInvite(
                    inviteeId, inviterId, lobbyId.toHexString(), gameId, message, Instant.fromEpochMilliseconds(expiresAt),
                )
            } catch (e: Exception) {
                AppLogger.error("Could not send a game invite", user = inviterId, tag = "live_invite_failed", error = e)
            }
        }
    }
}
