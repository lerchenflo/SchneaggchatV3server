package com.lerchenflo.schneaggchatv3server.events.eventmodel

import com.lerchenflo.schneaggchatv3server.tags.model.TagLevel
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong

data class EventRequest(
    val eventId: String?,
    /** A catalog category with forEvents. */
    val categoryId: String,
    /** Optional, 0..10 event tags: tags, or categories with forProfile. Not sent = no tags. */
    val tagIds: List<String> = emptyList(),
    /** Optional: levels the hobby match of the public event push is for. Not sent or empty = all levels. */
    val targetLevels: List<TagLevel> = emptyList(),
    val title: String,
    val description: String,
    val location: LatLong?,
    val startDate: Long,
    val closeDate: Long?,
    /** Sign-up deadline in epoch millis, before [startDate], null or not sent = none. May be in the past (closes sign-up at once). */
    val signupDeadline: Long? = null,
    val invitedUsers: List<String>,
    val visibility: EventVisibility,
    val maxUsers: Int?,
    /** Entry fee in euro cents, 0 = free. */
    val entryFeeCents: Long,
    val groupDeleteDelay: GroupDeleteDelay,
    val createGroup: Boolean = true,
    /** Reminder lead times in minutes before the start. Null (field not sent) keeps the stored ones. */
    val reminderMinutes: List<Int>? = null,
    /**
     * Written to the event's group (Group.membersCanAdd) on every save, also on a chat linked by
     * this save. Ignored while the event has no group.
     */
    val membersCanAdd: Boolean,
)



