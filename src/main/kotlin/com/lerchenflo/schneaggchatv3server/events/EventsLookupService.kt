@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.events

import com.lerchenflo.schneaggchatv3server.events.eventmodel.Event
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventParticipation
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventParticipationStatus
import com.lerchenflo.schneaggchatv3server.events.eventmodel.SentReminder
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventVisibility
import com.lerchenflo.schneaggchatv3server.events.eventmodel.hasEnded
import com.lerchenflo.schneaggchatv3server.events.eventmodel.isSignupClosed
import com.lerchenflo.schneaggchatv3server.events.eventmodel.keepsAccessAfterDeadline
import com.lerchenflo.schneaggchatv3server.repository.EventRepository
import org.bson.types.ObjectId
import org.springframework.data.mongodb.core.FindAndModifyOptions
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.Update
import org.springframework.stereotype.Service
import kotlin.jvm.optionals.getOrNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@Service
class EventsLookupService(
    private val eventRepository: EventRepository,
    private val mongoTemplate: MongoTemplate,
) {
    /** The event [eventId] while it is not soft-deleted: the base of every write to an event. */
    private fun live(eventId: ObjectId): Criteria =
        Criteria.where("_id").`is`(eventId).and("deletedAt").`is`(null)

    /**
     * Events that have not started yet and have at least one reminder. The scheduler picks the due
     * reminders from these in memory: there are few future events, and the due time depends on
     * each event's own lead times.
     */
    fun getUpcomingEventsWithReminders(now: Instant): List<Event> {
        val query = Query(
            Criteria.where("deletedAt").`is`(null)
                .and("reminderMinutes.0").exists(true)
                .and("startDate.epochSeconds").gt(now.epochSeconds)
        )
        return mongoTemplate.find(query, Event::class.java)
    }

    /**
     * Marks the reminders [leadMinutes] of [event] as handled for its current start, in one atomic
     * write. Only succeeds while the start is still the one [event] was read with and
     * [claimedLead] is not handled yet, so two scheduler runs (or a run and an edit that moved the
     * start) can never send the same reminder twice.
     *
     * @return true when this caller claimed the reminder and must send it.
     */
    fun claimReminders(event: Event, claimedLead: Int, leadMinutes: Collection<Int>): Boolean {
        val entries = leadMinutes.distinct().map { SentReminder(leadMinutes = it, startDate = event.startDate) }
        val query = Query(
            live(event.id)
                .and("startDate.epochSeconds").`is`(event.startDate.epochSeconds)
                .and("startDate.nanosecondsOfSecond").`is`(event.startDate.nanosecondsOfSecond)
                .and("sentReminders").not().elemMatch(
                    Criteria.where("leadMinutes").`is`(claimedLead)
                        .and("startDate.epochSeconds").`is`(event.startDate.epochSeconds)
                        .and("startDate.nanosecondsOfSecond").`is`(event.startDate.nanosecondsOfSecond)
                )
        )
        val update = Update().addToSet("sentReminders").each(*entries.toTypedArray())
        return mongoTemplate.updateFirst(query, update, Event::class.java).modifiedCount > 0
    }

    /**
     * Every event that has not ended yet - see [hasEnded]: still before its close date, or, when it
     * has none, before its start. Filtering on the start date alone would report a running event
     * as deleted to every client the moment it starts (worst for multi-day events), while its
     * group chat lives on until the close date plus the creator's delete delay.
     */
    fun getActiveEvents(): List<Event> {
        val now = Clock.System.now()
        val query = Query(
            Criteria.where("deletedAt").`is`(null).orOperator(
                Criteria.where("closeDate").gt(now),
                Criteria.where("closeDate").`is`(null).and("startDate").gt(now),
            )
        )
        return mongoTemplate.find(query, Event::class.java)
    }

    /**
     * Recap only: every event [userId] created or accepted that started by [now], soft-deleted ones
     * included (the caller drops the cancelled ones, see [com.lerchenflo.schneaggchatv3server.events.eventmodel.tookPlace]).
     */
    fun findStartedGoing(userId: ObjectId, now: Instant): List<Event> {
        val query = Query(
            Criteria.where("startDate.epochSeconds").lte(now.epochSeconds).orOperator(
                Criteria.where("creatorId").`is`(userId),
                Criteria.where("participations").elemMatch(
                    Criteria.where("userId").`is`(userId)
                        .and("status").`is`(EventParticipationStatus.ACCEPTED.name)
                ),
            )
        )
        return mongoTemplate.find(query, Event::class.java)
    }

    /**
     * Who gets [event]: the visibility rule, and once sign-up is closed only the creator and the going
     * users (every visibility). [friends] are the accepted friends of [requesterId].
     */
    fun canAccess(requesterId: ObjectId, event: Event, friends: List<ObjectId>): Boolean =
        canSeeByVisibility(requesterId, event, friends) &&
            (!event.isSignupClosed(Clock.System.now()) || event.keepsAccessAfterDeadline(requesterId))

    /** The visibility rule alone, without the sign-up deadline. */
    fun canSeeByVisibility(requesterId: ObjectId, event: Event, friends: List<ObjectId>): Boolean {
        if (event.creatorId == requesterId) return true
        return when (event.visibility) {
            EventVisibility.PUBLIC -> true //Public events all get synched
            //The creator's friends, plus whoever got invited (a group member may invite their own friends)
            EventVisibility.FRIENDS_ONLY -> event.creatorId in friends || requesterId in event.invitedUsers
            EventVisibility.INVITED_FRIENDS_ONLY -> requesterId in event.invitedUsers //Only explicitly invited users can access
        }
    }

    /** Null for a soft-deleted event too. */
    fun findById(eventId: ObjectId): Event? {
        return eventRepository.findById(eventId).getOrNull()?.takeIf { it.deletedAt == null }
    }

    fun findById(eventId: String): Event? {
        return findById(ObjectId(eventId))
    }

    fun findByChatId(chatId: ObjectId): Event? {
        return eventRepository.findByChatId(chatId)
    }

    fun findByPreviousChatId(chatId: ObjectId): List<Event> {
        return eventRepository.findByPreviousChatId(chatId)
    }

    fun save(event: Event): Event {
        return eventRepository.save(event)
    }

    /** Every event tagged with [tagId], ended ones included (admin merge / delete rewrite them all). */
    fun findWithTag(tagId: String): List<Event> =
        mongoTemplate.find(Query(Criteria.where("tagIds").`is`(tagId)), Event::class.java)

    /** Writes only the event tags and [updatedAt] (admin merge / delete), so the event sync hands the event out again. */
    fun setTagIds(eventId: ObjectId, tagIds: List<String>, updatedAt: Instant) {
        mongoTemplate.updateFirst(
            Query(Criteria.where("_id").`is`(eventId)),
            Update().set("tagIds", tagIds).set("updatedAt", updatedAt),
            Event::class.java,
        )
    }

    /**
     * Writes the creator-editable fields of [edited] onto the stored event. Never a whole-document
     * save: the group link (`chatId`, `previousChatId`) and the `participations` are left as they
     * are in the database, so an edit can not write back a group that was detached or deleted
     * meanwhile, nor drop a response that came in while the edit ran.
     *
     * @return the updated event, or null when the event no longer exists.
     */
    fun updateContent(edited: Event): Event? {
        return mongoTemplate.findAndModify(
            Query(live(edited.id)),
            Update()
                .set("categoryId", edited.categoryId)
                .set("tagIds", edited.tagIds)
                .set("targetLevels", edited.targetLevels)
                .set("title", edited.title)
                .set("description", edited.description)
                .set("location", edited.location)
                .set("startDate", edited.startDate)
                .set("closeDate", edited.closeDate)
                .set("signupDeadline", edited.signupDeadline)
                .set("invitedUsers", edited.invitedUsers)
                .set("visibility", edited.visibility)
                .set("maxUsers", edited.maxUsers)
                .set("entryFeeCents", edited.entryFeeCents)
                .set("groupDeleteDelay", edited.groupDeleteDelay)
                .set("reminderMinutes", edited.reminderMinutes)
                .set("sentReminders", edited.sentReminders)
                .set("updatedAt", edited.updatedAt)
                .set("updatedBy", edited.updatedBy)
                // Only set to mark a new deadline's 1-day reminder as skipped, in the same write as the
                // deadline, so the scheduler never sees it open. Otherwise left as it is: the scheduler
                // may have just claimed it.
                .apply { edited.signupReminderSentFor?.let { set("signupReminderSentFor", it) } },
            FindAndModifyOptions.options().returnNew(true),
            Event::class.java
        )
    }

    /**
     * Connects [chatId] to the event, but only while the event has no group: of two saves that
     * try to give the same event a chat at the same moment, only one wins. Clears `previousChatId`.
     *
     * @return the updated event, or null when the event is gone or already has a group.
     */
    fun linkChat(eventId: ObjectId, chatId: ObjectId, updatedBy: ObjectId): Event? {
        return mongoTemplate.findAndModify(
            Query(live(eventId).and("chatId").`is`(null)),
            Update()
                .set("chatId", chatId)
                .set("previousChatId", null)
                .set("updatedAt", Clock.System.now())
                .set("updatedBy", updatedBy),
            FindAndModifyOptions.options().returnNew(true),
            Event::class.java
        )
    }

    /**
     * Takes [chatId] off the event, only while the event is still linked to it. [previousChatId]
     * is what the event remembers for a later reconnect (null = nothing). [updatedBy] null keeps
     * the stored value (system deletes have no user).
     *
     * @return the updated event, or null when the event is gone or not linked to [chatId].
     */
    fun detachChat(eventId: ObjectId, chatId: ObjectId, previousChatId: ObjectId?, updatedBy: ObjectId?): Event? {
        val update = Update()
            .set("chatId", null)
            .set("previousChatId", previousChatId)
            .set("updatedAt", Clock.System.now())
        updatedBy?.let { update.set("updatedBy", it) }
        return mongoTemplate.findAndModify(
            Query(live(eventId).and("chatId").`is`(chatId)),
            update,
            FindAndModifyOptions.options().returnNew(true),
            Event::class.java
        )
    }

    /**
     * Forgets [chatId] as the chat the event can be reconnected to (that chat was deleted, or
     * the creator left it).
     *
     * @return the updated event, or null when the event no longer remembers [chatId].
     */
    fun clearPreviousChat(eventId: ObjectId, chatId: ObjectId): Event? {
        return mongoTemplate.findAndModify(
            Query(live(eventId).and("previousChatId").`is`(chatId)),
            Update()
                .set("previousChatId", null)
                .set("updatedAt", Clock.System.now()),
            FindAndModifyOptions.options().returnNew(true),
            Event::class.java
        )
    }

    /**
     * Soft delete: every read and write of this service then treats the event as gone. It also
     * loses its chat links, so neither the chat nor a reconnect finds it any more.
     */
    fun deleteEvent(event: Event) {
        val now = Clock.System.now()
        mongoTemplate.updateFirst(
            Query(live(event.id)),
            Update()
                .set("deletedAt", now)
                .set("chatId", null)
                .set("previousChatId", null)
                .set("updatedAt", now),
            Event::class.java
        )
    }

    /** Removes the document for good. Only for account deletion. */
    fun eraseEvent(event: Event) {
        eventRepository.delete(event)
    }

    /** Every event [userId] created, soft-deleted ones included (account deletion). */
    fun findByCreator(userId: ObjectId): List<Event> =
        mongoTemplate.find(Query(Criteria.where("creatorId").`is`(userId)), Event::class.java)

    /**
     * Account deletion: takes [userId] off every other event's invite list and participations,
     * soft-deleted events included.
     * @return the changed events that are not deleted, for the event update to their audience.
     */
    fun removeUserFromEvents(userId: ObjectId): List<Event> {
        val query = Query(
            Criteria().orOperator(
                Criteria.where("invitedUsers").`is`(userId),
                Criteria.where("participations.userId").`is`(userId),
            )
        )
        val ids = mongoTemplate.find(query, Event::class.java).map { it.id }
        if (ids.isEmpty()) return emptyList()

        mongoTemplate.updateMulti(
            Query(Criteria.where("_id").`in`(ids)),
            Update()
                .pull("invitedUsers", userId)
                .pull("participations", Query(Criteria.where("userId").`is`(userId)).queryObject)
                .set("updatedAt", Clock.System.now()),
            Event::class.java
        )
        return mongoTemplate.find(Query(Criteria.where("_id").`in`(ids).and("deletedAt").`is`(null)), Event::class.java)
    }

    /**
     * Events whose sign-up deadline passed and that have not ended. Whether the resolution already ran
     * for the current deadline is checked by the caller and by [claimSignupResolution].
     */
    fun getEventsDueForSignupResolution(now: Instant): List<Event> {
        val query = Query(
            Criteria.where("deletedAt").`is`(null).and("signupDeadline.epochSeconds").lte(now.epochSeconds).orOperator(
                Criteria.where("closeDate.epochSeconds").gt(now.epochSeconds),
                Criteria.where("closeDate").`is`(null).and("startDate.epochSeconds").gt(now.epochSeconds),
            )
        )
        return mongoTemplate.find(query, Event::class.java)
    }

    /**
     * Marks the sign-up resolution of [event]'s current deadline as done, in one atomic write. Only
     * succeeds while the deadline is still the one [event] was read with and was not resolved yet, so
     * two scheduler runs (or a run and an edit that moved the deadline) never resolve it twice.
     *
     * @return the event as it is now, to resolve from, or null when there is nothing to claim.
     */
    fun claimSignupResolution(event: Event): Event? = claimForDeadline(event, "signupResolvedFor")

    /**
     * Events whose sign-up deadline is at most a day ahead and not passed yet. Whether the reminder
     * was already handled for the current deadline is checked by the caller and by [claimSignupReminder].
     */
    fun getEventsDueForSignupReminder(now: Instant): List<Event> {
        val query = Query(
            Criteria.where("deletedAt").`is`(null)
                .and("signupDeadline.epochSeconds").gt(now.epochSeconds).lte((now + 1.days).epochSeconds)
        )
        return mongoTemplate.find(query, Event::class.java)
    }

    /**
     * Marks the reminder one day before [event]'s current deadline as sent, with the same rules as
     * [claimSignupResolution], so it goes out once per deadline value.
     *
     * @return the event as it is now, to pick the recipients from, or null when there is nothing to claim.
     */
    fun claimSignupReminder(event: Event): Event? = claimForDeadline(event, "signupReminderSentFor")

    /** Sets the marker [field] to [event]'s deadline while that deadline is unchanged and the marker does not hold it yet. */
    private fun claimForDeadline(event: Event, field: String): Event? {
        val deadline = event.signupDeadline ?: return null
        val query = Query(
            live(event.id)
                .and("signupDeadline.epochSeconds").`is`(deadline.epochSeconds)
                .and("signupDeadline.nanosecondsOfSecond").`is`(deadline.nanosecondsOfSecond)
                .norOperator(
                    Criteria.where("$field.epochSeconds").`is`(deadline.epochSeconds)
                        .and("$field.nanosecondsOfSecond").`is`(deadline.nanosecondsOfSecond)
                )
        )
        return mongoTemplate.findAndModify(
            query,
            Update().set(field, deadline),
            FindAndModifyOptions.options().returnNew(true),
            Event::class.java
        )
    }

    /**
     * Sets [userId]'s answer to [status], but only while it is still one of [from]; with SEEN in [from]
     * a user without any entry counts too and gets one. So an answer that changed meanwhile (an admin
     * add, a dismiss) is never overwritten.
     *
     * @return the updated event, or null when the answer was no longer one of [from].
     */
    fun changeParticipationIf(eventId: ObjectId, userId: ObjectId, from: Set<EventParticipationStatus>, status: EventParticipationStatus): Event? {
        val now = Clock.System.now()
        val returnNew = FindAndModifyOptions.options().returnNew(true)
        val changed = mongoTemplate.findAndModify(
            Query(
                live(eventId).and("participations").elemMatch(
                    Criteria.where("userId").`is`(userId).and("status").`in`(from.map { it.name })
                )
            ),
            Update()
                .set("participations.\$.status", status)
                .set("participations.\$.updatedAt", now)
                .set("updatedAt", now),
            returnNew,
            Event::class.java
        )
        if (changed != null || EventParticipationStatus.SEEN !in from) return changed
        return mongoTemplate.findAndModify(
            Query(live(eventId).and("participations.userId").ne(userId)),
            Update()
                .push("participations", EventParticipation(userId = userId, status = status, updatedAt = now))
                .set("updatedAt", now),
            returnNew,
            Event::class.java
        )
    }

    fun findParticipation(event: Event, userId: ObjectId): EventParticipation? {
        return event.participations.firstOrNull { it.userId == userId }
    }

    /**
     * Rewrites [userId]'s existing entry without ever creating one, so a user who never responded
     * stays unseen. Used to take an accept back when someone leaves or is removed from an event's
     * group, since being in that group is what counted as the accept.
     *
     * @return the updated event, or null when the user had no entry to change.
     */
    fun setParticipationIfPresent(eventId: ObjectId, userId: ObjectId, status: EventParticipationStatus): Event? {
        val now = Clock.System.now()
        return mongoTemplate.findAndModify(
            Query(live(eventId).and("participations.userId").`is`(userId)),
            Update()
                .set("participations.\$.status", status)
                .set("participations.\$.updatedAt", now)
                .set("updatedAt", now),
            FindAndModifyOptions.options().returnNew(true),
            Event::class.java
        )
    }

    /**
     * Adds [userId] to the event's `invitedUsers`, so someone who was put into an
     * INVITED_FRIENDS_ONLY event's group by an admin can actually access the event they now count
     * as attending. Uses addToSet under a filter that requires the user to still be absent, so
     * concurrent calls can never duplicate an entry.
     *
     * @return the updated event, or null when the user was already invited.
     */
    fun addInvitedUser(eventId: ObjectId, userId: ObjectId): Event? {
        val now = Clock.System.now()
        return mongoTemplate.findAndModify(
            Query(live(eventId).and("invitedUsers").ne(userId)),
            Update()
                .addToSet("invitedUsers", userId)
                .set("updatedAt", now),
            FindAndModifyOptions.options().returnNew(true),
            Event::class.java
        )
    }

    /**
     * Writes [userId]'s entry in the event's `participations` array and bumps `updatedAt` so the existing
     * IdTimeStamp sync and the EventChange push carry the change. The only place that array is
     * written.
     *
     * Never a load-modify-save: [Event] has no `@Version`, so a whole-document write would let two
     * users responding at the same time overwrite each other. Instead either the user's existing
     * element is updated in place through the positional operator, or a new one is pushed under a
     * filter that requires the user to still be absent - so a duplicate entry for one user is
     * impossible even under concurrent requests.
     *
     * SEEN never downgrades an existing entry: it only ever inserts, and returns null when the user
     * already responded (no write, no push).
     *
     * @return the updated event, or null when nothing was written.
     */
    fun upsertParticipation(eventId: ObjectId, userId: ObjectId, status: EventParticipationStatus): Event? {
        val now = Clock.System.now()
        val returnNew = FindAndModifyOptions.options().returnNew(true)

        val insertQuery = Query(
            live(eventId).and("participations.userId").ne(userId)
        )
        val insert = Update()
            .push("participations", EventParticipation(userId = userId, status = status, updatedAt = now))
            .set("updatedAt", now)

        if (status == EventParticipationStatus.SEEN) {
            return mongoTemplate.findAndModify(insertQuery, insert, returnNew, Event::class.java)
        }

        val replaceQuery = Query(
            live(eventId).and("participations.userId").`is`(userId)
        )
        val replace = Update()
            .set("participations.\$.status", status)
            .set("participations.\$.updatedAt", now)
            .set("updatedAt", now)

        // The user usually already has an entry (opening the event marks SEEN first), so try the
        // in-place update before the insert. Each branch retries the other once: between the two
        // calls a concurrent request of the same user may have inserted the element.
        return mongoTemplate.findAndModify(replaceQuery, replace, returnNew, Event::class.java)
            ?: mongoTemplate.findAndModify(insertQuery, insert, returnNew, Event::class.java)
            ?: mongoTemplate.findAndModify(replaceQuery, replace, returnNew, Event::class.java)
    }
}
