package com.lerchenflo.schneaggchatv3server.events.eventmodel

import com.lerchenflo.schneaggchatv3server.hobbies.model.HobbyLevel
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import org.bson.types.ObjectId
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.mapping.Document
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

@TypeAlias("event")
@Document("events")
data class Event(
    @Id val id: ObjectId = ObjectId.get(),

    val creatorId: ObjectId,

    /**
     * Event type: a hobby catalog category with forEvents (replaced the EventType enum). The default
     * only keeps documents from before the startup migration loadable.
     */
    val categoryId: String = "other",

    /**
     * Hobby tags, set by the creator: hobbies, or categories that match every hobby below them.
     * Only these drive the hobby push and the "matches your hobby" badge, never [categoryId].
     */
    val hobbyIds: List<String> = emptyList(),

    /** Levels the hobby push is for (the badge ignores them). */
    val targetLevels: List<HobbyLevel> = HobbyLevel.entries,

    val title: String,
    val description: String,

    val groupId: ObjectId?, //Group connected to this event, null = event without a group chat

    /**
     * The chat this event was detached from while that chat stayed (creator's detach, chat kept).
     * Set only while [groupId] is null, the chat still exists and the creator is still in it, so
     * a later createGroup reconnects that chat instead of making a second one. Cleared on any
     * link, when that chat is deleted and when the creator leaves it.
     */
    val previousGroupId: ObjectId? = null,
    val location: LatLong?, //Optional Location
    val startDate: Instant,
    val closeDate: Instant?,

    val invitedUsers: List<ObjectId>,

    /** One entry per user at most - see [EventParticipation]. Default keeps documents written before this field existed loadable. */
    val participations: List<EventParticipation> = emptyList(),

    val visibility: EventVisibility,

    val maxUsers: Int? = null, // Optional cap on how many people can join, null = unlimited

    /** Entry fee in euro cents (1250 = 12,50 €), 0 = free. Default keeps events stored before this field existed loadable as free. */
    val entryFeeCents: Long = 0L,

    val groupDeleteDelay: GroupDeleteDelay = GroupDeleteDelay.ONE_DAY, // default matches the previous hardcoded behavior, for events persisted before this field existed

    /** Reminder lead times in minutes before [startDate], longest first. Picked by the creator, empty = none. */
    val reminderMinutes: List<Int> = emptyList(),

    /**
     * Reminders already handled (sent, or skipped because they were past when set). Keyed by lead
     * time AND start date, so moving the start makes the old entries stale: every reminder is due
     * again for the new start. Only written through [com.lerchenflo.schneaggchatv3server.events.EventsLookupService.claimReminders]
     * and carried over by an edit.
     */
    val sentReminders: List<SentReminder> = emptyList(),

    val createdAt: Instant,
    val updatedAt: Instant,
    val updatedBy: ObjectId,
)

/** One handled reminder of an [Event], see [Event.sentReminders]. */
data class SentReminder(
    val leadMinutes: Int,
    val startDate: Instant,
)

/** When the reminder with [leadMinutes] is due for the current start. */
fun Event.reminderDueAt(leadMinutes: Int): Instant = startDate - leadMinutes.minutes

/** True when the reminder with [leadMinutes] was already sent or skipped for the current start. */
fun Event.isReminderHandled(leadMinutes: Int): Boolean =
    sentReminders.any { it.leadMinutes == leadMinutes && it.startDate == startDate }

/**
 * True once the event is over: past its close date, or - when it has none - past its start.
 * The server's single definition of "ended", mirrored by the client's `Event.hasEnded`. Keep in
 * sync with the query in [com.lerchenflo.schneaggchatv3server.events.EventsLookupService.getActiveEvents].
 */
fun Event.hasEnded(now: Instant): Boolean = (closeDate ?: startDate) <= now
