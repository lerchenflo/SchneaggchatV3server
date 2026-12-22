package com.lerchenflo.schneaggchatv3server.events.eventmodel

import com.lerchenflo.schneaggchatv3server.tags.model.TagLevel
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import org.bson.types.ObjectId
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.mapping.Document
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

@TypeAlias("event")
@Document("events")
data class Event(
    @Id val id: ObjectId = ObjectId.get(),

    val creatorId: ObjectId,

    /**
     * Event type: a tag catalog category with forEvents (replaced the EventType enum). The default
     * only keeps documents from before the startup migration loadable.
     */
    val categoryId: String = "other",

    /**
     * Event tags, set by the creator: tags, or categories that match every tag below them.
     * Only these drive the hobby match of the public event push and the "matches your tag" badge, never [categoryId].
     */
    val tagIds: List<String> = emptyList(),

    /** Levels the hobby match of the public event push is for (the badge ignores them). */
    val targetLevels: List<TagLevel> = TagLevel.entries,

    val title: String,
    val description: String,

    val chatId: ObjectId?, //GROUP chat connected to this event, null = event without a chat

    /**
     * The chat this event was detached from while that chat stayed (creator's detach, chat kept).
     * Set only while [chatId] is null, the chat still exists and the creator is still in it, so
     * a later createGroup reconnects that chat instead of making a second one. Cleared on any
     * link, when that chat is deleted and when the creator leaves it.
     */
    val previousChatId: ObjectId? = null,
    val location: LatLong?, //Optional Location
    val startDate: Instant,
    val closeDate: Instant?,

    /**
     * Sign-up deadline, before [startDate], null = none. After it only the creator and the going
     * users can access the event. Default keeps documents stored before this field existed loadable.
     */
    val signupDeadline: Instant? = null,

    /**
     * The [signupDeadline] the sign-up resolution already ran for; a moved deadline makes it stale, so
     * a later deadline gets resolved again. Only written by
     * [com.lerchenflo.schneaggchatv3server.events.EventsLookupService.claimSignupResolution].
     */
    val signupResolvedFor: Instant? = null,

    /**
     * The [signupDeadline] the reminder one day before it was already handled for (sent, or skipped
     * because the deadline was set less than a day ahead). Same staleness rule as [signupResolvedFor].
     */
    val signupReminderSentFor: Instant? = null,

    val invitedUsers: List<ObjectId>,

    /** One entry per user at most - see [EventParticipation]. Default keeps documents written before this field existed loadable. */
    val participations: List<EventParticipation> = emptyList(),

    val visibility: EventVisibility,

    /** Optional cap on how many people can join, null = unlimited. Once reached, only who is in can access the event ([isFull]). */
    val maxUsers: Int? = null,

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

    /**
     * Soft delete: set = the event is gone for every client and every route, only the recap still
     * reads it (see [tookPlace]). Account deletion erases the document instead.
     */
    val deletedAt: Instant? = null,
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

/** How long an event without a close date counts as running after its start (user 2026-12-20). */
val OPEN_END_DURATION: Duration = 8.hours

/** When the event is over: its close date, or - when it has none - [OPEN_END_DURATION] after its start. */
fun Event.endsAt(): Instant = closeDate ?: (startDate + OPEN_END_DURATION)

/**
 * True once the event is over, see [endsAt]. The server's single definition of "ended", mirrored by
 * the client's `Event.hasEnded`. Keep in sync with the query
 * [com.lerchenflo.schneaggchatv3server.events.EventsLookupService.notEnded].
 */
fun Event.hasEnded(now: Instant): Boolean = endsAt() <= now

/**
 * True once the event counts as having happened: past its close date, or - when it has none - past
 * its start, so earlier than [hasEnded]. From then on deleting it is cleanup and no cancellation,
 * and whoever leaves its chat was there (user 2026-12-20).
 */
fun Event.hasHappened(now: Instant): Boolean = (closeDate ?: startDate) <= now

/** True once sign-up is closed: [Event.signupDeadline] is set and has passed. */
fun Event.isSignupClosed(now: Instant): Boolean = signupDeadline?.let { it <= now } ?: false

/**
 * Who holds a place: the [chatMembers] of an event with a chat, everyone who accepted one without.
 * Once the event [hasHappened], everyone going keeps their place also without being in the chat
 * (user 2026-12-20). The app counts the same way.
 */
fun Event.placesTaken(chatMembers: Set<ObjectId>, now: Instant): Set<ObjectId> {
    val accepted = participations.filter { it.status == EventParticipationStatus.ACCEPTED }.map { it.userId }.toSet()
    return when {
        chatId == null -> accepted
        hasHappened(now) -> chatMembers + accepted + creatorId
        else -> chatMembers
    }
}

/** True when [Event.maxUsers] is reached, see [placesTaken]. */
fun Event.isFull(chatMembers: Set<ObjectId>, now: Instant): Boolean =
    maxUsers?.let { placesTaken(chatMembers, now).size >= it } ?: false

/** True when [userId] can enter the chat: the others leave a place free. Also for someone going who comes back. */
fun Event.hasRoomFor(userId: ObjectId, chatMembers: Set<ObjectId>, now: Instant): Boolean =
    maxUsers?.let { (placesTaken(chatMembers, now) - userId).size < it } ?: true

fun Event.hasAccepted(userId: ObjectId): Boolean =
    participations.any { it.userId == userId && it.status == EventParticipationStatus.ACCEPTED }

/** True for the creator (always going) and for users with an ACCEPTED entry. */
fun Event.isGoing(userId: ObjectId): Boolean = userId == creatorId || hasAccepted(userId)

/**
 * True when [userId] still gets the event once sign-up closed: going, or a MAYBE the resolution has
 * not reached yet (it runs up to about a minute after the deadline), so the event does not vanish
 * and come back for them.
 */
fun Event.keepsAccessAfterDeadline(userId: ObjectId): Boolean =
    isGoing(userId) || (signupResolvedFor != signupDeadline &&
        participations.any { it.userId == userId && it.status == EventParticipationStatus.MAYBE })

/** False for an event that was deleted before it [hasHappened]: it counts as cancelled. */
fun Event.tookPlace(): Boolean = deletedAt?.let { hasHappened(it) } ?: true
