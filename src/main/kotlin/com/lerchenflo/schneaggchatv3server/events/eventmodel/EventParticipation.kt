@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.events.eventmodel

import org.bson.types.ObjectId
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

enum class EventParticipationStatus {
    SEEN,
    ACCEPTED,
    DISMISSED,
    //Not decided yet: counts nowhere as going (no maxUsers slot, no group chat, no reminders). Apps before 3.1.2 can not read it
    MAYBE,
}

/**
 * One user's response to an event, embedded in [Event.participations] - at most one entry per user.
 * [updatedAt] is always stamped by the server, never taken from the request.
 */
data class EventParticipation(
    val userId: ObjectId,
    val status: EventParticipationStatus,
    val updatedAt: Instant,
)

data class EventParticipationResponse(
    val userId: String,
    val status: EventParticipationStatus,
    val updatedAt: Long,
)
