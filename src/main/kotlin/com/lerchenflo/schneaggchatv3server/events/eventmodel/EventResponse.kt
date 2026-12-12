package com.lerchenflo.schneaggchatv3server.events.eventmodel

import com.lerchenflo.schneaggchatv3server.tags.model.TagLevel
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong

data class EventResponse(
    val id: String,
    val creatorId: String,
    val categoryId: String,
    val tagIds: List<String>,
    val targetLevels: List<TagLevel>,
    val title: String,
    val description: String,
    val chatId: String?,
    /** Chat a createGroup on this event reconnects instead of creating a new one, see Event.previousChatId. Null = none. */
    val previousChatId: String? = null,
    val location: LatLong?,
    val startDate: Long,
    val closeDate: Long?,
    /** Sign-up deadline in epoch millis, null = none. */
    val signupDeadline: Long? = null,
    /** User ids. Names are resolved on the client (its user rows, else `/users/lookup`), as for every user id here. */
    val invitedUsers: List<String>,
    val participations: List<EventParticipationResponse> = emptyList(),
    val visibility: EventVisibility,
    val maxUsers: Int? = null,
    /** Entry fee in euro cents (1250 = 12,50 €), 0 = free. */
    val entryFeeCents: Long,
    val groupDeleteDelay: GroupDeleteDelay,
    /** Reminder lead times in minutes before [startDate], longest first. Empty = none. */
    val reminderMinutes: List<Int>,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val updatedBy: String,
)

data class EventSyncResponse(
    val updatedEvents: List<EventResponse>,
    val deletedEvents: List<String>,
    val moreEntries: Boolean,
)
