@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.events

import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.FriendshipStatus
import com.lerchenflo.schneaggchatv3server.notifications.PublicEventMatch
import com.lerchenflo.schneaggchatv3server.tags.TagLookupService
import com.lerchenflo.schneaggchatv3server.tags.TagService
import com.lerchenflo.schneaggchatv3server.tags.model.TagNames
import com.lerchenflo.schneaggchatv3server.user.notificationareas.NotificationAreaRules
import com.lerchenflo.schneaggchatv3server.user.notificationareas.NotificationAreaService
import com.lerchenflo.schneaggchatv3server.user.usermodel.AreaFeature
import com.lerchenflo.schneaggchatv3server.tags.model.TagLevel
import com.lerchenflo.schneaggchatv3server.events.eventmodel.Event
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventChangeKind
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventJoinRequest
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventJoinResponse
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventRequest
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventParticipation
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventParticipationRequest
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventParticipationStatus
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventResponse
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventSyncResponse
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventVisibility
import com.lerchenflo.schneaggchatv3server.events.eventmodel.SentReminder
import com.lerchenflo.schneaggchatv3server.events.eventmodel.endsAt
import com.lerchenflo.schneaggchatv3server.events.eventmodel.hasEnded
import com.lerchenflo.schneaggchatv3server.events.eventmodel.hasHappened
import com.lerchenflo.schneaggchatv3server.events.eventmodel.isReminderHandled
import com.lerchenflo.schneaggchatv3server.events.eventmodel.isSignupClosed
import com.lerchenflo.schneaggchatv3server.events.eventmodel.reminderDueAt
import com.lerchenflo.schneaggchatv3server.events.eventmodel.toDurationOrNull
import com.lerchenflo.schneaggchatv3server.events.eventmodel.toResponse
import com.lerchenflo.schneaggchatv3server.chat.ChatLookupService
import com.lerchenflo.schneaggchatv3server.chat.ChatService
import com.lerchenflo.schneaggchatv3server.chat.model.HistoryVisibility
import com.lerchenflo.schneaggchatv3server.message.messagemodel.SystemEventType
import com.lerchenflo.schneaggchatv3server.message.system.SystemMessageService
import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.UserService.IdTimeStamp
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.refuse
import com.lerchenflo.schneaggchatv3server.util.requireAllowed
import com.lerchenflo.schneaggchatv3server.util.requireOrLog
import org.bson.types.ObjectId
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.server.ResponseStatusException
import kotlin.reflect.KProperty1
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** How long before the sign-up deadline its reminder goes out. */
private val SIGNUP_REMINDER_LEAD = 1.days

/** Every creator-editable field of an event: exactly what [EventsLookupService.updateContent] writes. */
private val CONTENT_FIELDS: List<KProperty1<Event, *>> = listOf(
    Event::categoryId, Event::tagIds, Event::targetLevels, Event::title, Event::description,
    Event::location, Event::startDate, Event::closeDate, Event::signupDeadline, Event::invitedUsers, Event::visibility,
    Event::maxUsers, Event::entryFeeCents, Event::groupDeleteDelay, Event::reminderMinutes,
)

/**
 * Changes without the generic EVENT_CHANGED chat message: start and location get their own
 * message, who gets the public event push and the creator's reminders are no news for the chat.
 */
private val CHAT_SILENT_FIELDS: Set<KProperty1<Event, *>> =
    setOf(Event::startDate, Event::location, Event::targetLevels, Event::reminderMinutes)

@Service
class EventService(
    private val eventsLookupService: EventsLookupService,
    private val userLookupService: UserLookupService,
    private val friendsLookupService: FriendsLookupService,
    private val chatService: ChatService,
    private val chatLookupService: ChatLookupService,
    private val notificationService: NotificationService,
    private val systemMessageService: SystemMessageService,
    private val tagService: TagService,
    private val tagLookupService: TagLookupService,
    private val notificationAreaService: NotificationAreaService,
) {

    fun eventIdSync(
        idTimeStamps: List<IdTimeStamp>,
        requesterId: ObjectId,
        page: Int,
        pageSize: Int,
    ) : EventSyncResponse {

        //Create map of id and timestamp for the users entrys
        val clientEvents = idTimeStamps.associate {
            it.id to it.timeStamp
        }

        //Get all this users friends for the privacy sync of the events
        val friends = friendsLookupService.getFriends(requesterId)

        val serverEvents = eventsLookupService.getActiveEvents()

        //Filter for all events this user can sync
        val availableEvents = eventsLookupService.accessibleEvents(requesterId = requesterId, events = serverEvents, friends = friends)

        //Remove all events the user has but are not available anymore
        val availableEventIds = availableEvents.map { it.id.toHexString() }.toSet()
        val eventsToRemove = clientEvents
            .filter { it.key !in availableEventIds } //Remove all events i can not access anymore (ended, friend removed, closed or full)

        val eventsToUpdate = availableEvents
            .filter { event ->
                clientEvents[event.id.toHexString()]?.toLongOrNull()?.let { clientTimestamp ->
                    event.updatedAt.toEpochMilliseconds() > clientTimestamp
                } ?: true
            }

        val start = page * pageSize
        val pagedEntries = eventsToUpdate
            .sortedByDescending { it.updatedAt.toEpochMilliseconds() }
            .drop(start).take(pageSize)

        val paged = pagedEntries.map { it.toResponse() }
        val moreEntries = (start + pageSize) < eventsToUpdate.size

        val deletedEntries = if (page == 0) eventsToRemove.keys.toList() else emptyList()


        return EventSyncResponse(
            updatedEvents = paged,
            deletedEvents = deletedEntries,
            moreEntries = moreEntries
        )
    }


    fun upsertEvent(upsertingUser: ObjectId, eventRequest: EventRequest, profilePic: MultipartFile? = null): EventResponse {
        val existing = eventRequest.eventId?.let { eventId ->
            eventsLookupService.findById(eventId)
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Existing event not found")
        }

        if (existing != null) {
            requireOrLog(
                "edit_event_not_creator",
                upsertingUser == existing.creatorId,
                { "Unauthorized event action - user: ${userLookupService.getUsername(upsertingUser)}, eventId: ${existing.id.toHexString()}, creator: ${userLookupService.getUsername(existing.creatorId)}" }
            ) { "You can not edit this event, you are not the creator" }
        }

        val now = Clock.System.now()

        val startDate = Instant.fromEpochMilliseconds(eventRequest.startDate)
        val closeDate = eventRequest.closeDate?.let { Instant.fromEpochMilliseconds(it) }
        //Apps before 3.1.2 do not send it, so their edit removes it (hard cut, user 2026-12-12)
        val signupDeadline = eventRequest.signupDeadline?.let { Instant.fromEpochMilliseconds(it) }
        //Checked on every save, so moving the start before a stored deadline is refused too.
        //A past deadline is allowed: it closes sign-up at once
        require(signupDeadline == null || signupDeadline < startDate) { "Sign-up deadline must be before the start" }
        //A new or moved deadline less than a day ahead gets no reminder (decisions 9 and 14): marked as
        //handled. An unchanged deadline keeps its open reminder, the scheduler sends it.
        val signupReminderSkipped = signupDeadline
            ?.takeIf { it != existing?.signupDeadline && it - SIGNUP_REMINDER_LEAD <= now }
        //Group expiry stays in sync with the event: closeDate (or startDate if there's no closeDate) plus the
        //creator-chosen delay. NEVER means the group must not auto-expire.
        val groupExpiresAt = eventRequest.groupDeleteDelay.toDurationOrNull()?.let { (closeDate ?: startDate) + it }
        //A chat whose timer is already over would be deleted within a minute, a reconnected one with all its messages
        val getsGroup = eventRequest.createGroup && existing?.chatId == null
        requireAllowed(!getsGroup || groupExpiresAt == null || groupExpiresAt > now) { "The group's delete timer is already over" }

        // Parsed before any group is created, so a bad id fails the request without leaving a chat behind
        val invitedUsers = eventRequest.invitedUsers.map { ObjectId(it) }
        val tagIds = eventRequest.tagIds.distinct()
        val targetLevels = eventRequest.targetLevels.distinct().ifEmpty { TagLevel.entries }
        tagService.requireValidEventTags(eventRequest.categoryId, tagIds)

        val reminderMinutes = eventRequest.reminderMinutes?.distinct()?.sortedDescending()
            ?: existing?.reminderMinutes
            ?: emptyList()

        val event = Event(
            id = existing?.id ?: ObjectId.get(),
            creatorId = existing?.creatorId ?: upsertingUser,
            categoryId = eventRequest.categoryId,
            tagIds = tagIds,
            targetLevels = targetLevels,
            title = eventRequest.title,
            description = eventRequest.description,
            chatId = existing?.chatId,
            previousChatId = existing?.previousChatId,
            location = eventRequest.location,
            startDate = startDate,
            closeDate = closeDate,
            signupDeadline = signupDeadline,
            signupReminderSentFor = signupReminderSkipped,
            invitedUsers = invitedUsers,
            participations = existing?.participations
                ?: listOf(EventParticipation(userId = upsertingUser, status = EventParticipationStatus.ACCEPTED, updatedAt = now)),
            visibility = eventRequest.visibility,
            maxUsers = eventRequest.maxUsers,
            entryFeeCents = eventRequest.entryFeeCents,
            groupDeleteDelay = eventRequest.groupDeleteDelay,
            reminderMinutes = reminderMinutes,
            sentReminders = sentRemindersAfterSave(existing, startDate, reminderMinutes, now),
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            updatedBy = upsertingUser,
        )

        if (existing == null) {
            return createEvent(event, eventRequest, profilePic, groupExpiresAt)
        }

        // Re-sync the group's timer only when the creator changed something it is derived from
        // (dates or delay). A title-only edit must not silently overwrite a timer a group admin
        // set by hand in the chat, but a real change of the delay - including away from NEVER, or
        // after an admin cleared the timer - has to arm or move it again. The old "only if a timer
        // is currently set" rule could never re-arm a cleared or NEVER timer.
        if (existing.chatId != null) {
            val timerInputsChanged = existing.startDate != startDate
                    || existing.closeDate != closeDate
                    || existing.groupDeleteDelay != eventRequest.groupDeleteDelay
            if (timerInputsChanged && chatLookupService.getChat(existing.chatId) != null) {
                chatService.setChatExpiresAt(existing.chatId, groupExpiresAt)
            }
        }

        // Only the edited fields are written: a group detached or deleted while this edit ran,
        // or a response that came in meanwhile, must not be overwritten with the copy read above
        val updated = eventsLookupService.updateContent(event)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Existing event not found")

        // After the content write, so a reconnect's added invites are not overwritten by it
        val linked = existing.chatId == null && eventRequest.createGroup &&
            linkGroup(updated, upsertingUser, eventRequest, profilePic, groupExpiresAt)

        val saved = if (linked) eventsLookupService.findById(existing.id) ?: updated else updated
        val response = saved.toResponse()

        // The creator decides it with the event, also for a chat they are no admin of (any more).
        // A chat created by linkGroup already has it, a reconnected one takes it over here.
        response.chatId?.let { chatService.setMembersCanAdd(ObjectId(it), eventRequest.membersCanAdd) }

        // Content-diff so a no-op resubmission triggers neither the client notification nor the
        // group system message - only a real change (or a newly linked chat) should notify anyone.
        val changedFields = CONTENT_FIELDS.filter { it.get(existing) != it.get(event) }
        val contentChanged = changedFields.isNotEmpty()

        if (contentChanged || linked) {
            notificationService.notifyEventUpdate(
                event = saved,
                newEntry = false,
                deleted = false,
                previous = existing,
            )
        }

        val changes = buildList {
            if (existing.startDate != event.startDate) add(EventChangeKind.START)
            if (existing.location != event.location) add(EventChangeKind.LOCATION)
        }

        // Only for an actual update on an event that already had a group - a chat linked just now
        // already got GROUP_CREATED (new chat) or EVENT_GROUP_RELINKED (reconnected chat) in
        // linkGroup. And only if the event's content actually changed - a no-op resubmission must
        // not spam the group chat.
        // Start and location get their own message each, every other field the generic one. The
        // reminders are left out: they are the creator's settings, no news for the chat.
        if (existing.chatId != null && contentChanged) {
            val otherFieldsChanged = changedFields.any { it !in CHAT_SILENT_FIELDS }

            if (EventChangeKind.START in changes) {
                systemMessageService.chatEvent(
                    chatId = existing.chatId,
                    eventType = SystemEventType.EVENT_START_CHANGED,
                    actorId = upsertingUser,
                    text = event.title,
                    timestamp = event.startDate.toEpochMilliseconds(),
                )
            }
            if (EventChangeKind.LOCATION in changes) {
                systemMessageService.chatEvent(
                    chatId = existing.chatId,
                    eventType = SystemEventType.EVENT_LOCATION_CHANGED,
                    actorId = upsertingUser,
                    text = event.title,
                )
            }
            if (otherFieldsChanged) {
                systemMessageService.chatEvent(
                    chatId = existing.chatId,
                    eventType = SystemEventType.EVENT_CHANGED,
                    actorId = upsertingUser,
                    text = event.title,
                )
            }
        }

        if (changes.isNotEmpty() && !event.hasEnded(now)) {
            notificationService.notifyEventChangeAlert(
                recipients = changeAlertRecipients(event) - upsertingUser,
                eventId = response.id,
                eventTitle = event.title,
                changes = changes,
                startDate = event.startDate,
                endDate = event.endsAt(),
                actorId = upsertingUser,
            )
        }

        return response
    }

    /**
     * Saves a brand-new event, with a new group chat of its own when asked. The chat has to exist
     * first (its id goes into the event), so should the event save fail, the chat is deleted again -
     * otherwise every retry would leave one more chat without an event behind.
     */
    private fun createEvent(event: Event, eventRequest: EventRequest, profilePic: MultipartFile?, groupExpiresAt: Instant?): EventResponse {
        val groupId = if (eventRequest.createGroup) {
            createEventGroup(event.creatorId, eventRequest, profilePic, groupExpiresAt)
        } else null

        val saved = try {
            eventsLookupService.save(event.copy(chatId = groupId))
        } catch (e: Exception) {
            groupId?.let { orphan ->
                runCatching { chatService.deleteChat(orphan, deletedBy = event.creatorId) }
                    .onFailure { AppLogger.error("Removing the chat of a failed event save failed: ${it.message}", tag = "event_orphan_group_cleanup_failed", error = it) }
            }
            throw e
        }

        val response = saved.toResponse()
        notificationService.notifyEventUpdate(
            event = saved,
            newEntry = true,
            deleted = false
        )
        // The event is saved: a failing push must not fail the request (a client retry would
        // create the event twice)
        runCatching { sendPublicEventPush(saved, response) }
            .onFailure { AppLogger.error("Public event push failed: ${it.message}", tag = "event_public_push_failed", error = it) }
        return response
    }

    /**
     * One push for a newly created PUBLIC event (never on an edit, no rate limit), to the union of:
     * - hobby matches: users with a tagged tag, or one below a tagged group, at one of the event's
     *   target levels (a tag of a group without levels matches any), `publicEventPush` HOBBIES or ALL,
     *   whose EVENTS areas reach the event's location (no EVENTS area or no location = yes);
     * - near: when the event has a location, users with `publicEventPush` ALL and an enabled EVENTS
     *   area that contains it.
     * Not the creator, nobody with a blocked row with the creator, and not the event's normal
     * audience (invited users and the creator's friends), who already got the `event` push.
     * None at all when nobody can join from the start (a limit of 1, a deadline in the past).
     */
    private fun sendPublicEventPush(event: Event, response: EventResponse) {
        if (event.visibility != EventVisibility.PUBLIC || !eventsLookupService.canBeJoined(event)) return
        val audience = buildSet {
            addAll(event.invitedUsers.toSet())
            addAll(this@EventService.friendsLookupService.getFriends(event.creatorId))
            add(event.creatorId)
        }

        val matchIds = if (event.tagIds.isEmpty()) emptySet() else tagService.expandToSubtrees(event.tagIds.toSet())
        val hobby = if (matchIds.isEmpty()) emptyMap() else userLookupService.findTagPushReceivers(matchIds, event.targetLevels)
            .filter { it.id !in audience && NotificationAreaRules.reaches(it.settings.notificationAreas, AreaFeature.EVENTS, event.location) }
            .mapNotNull { user ->
                val matching = user.tags.filter { it.tagId in matchIds && (it.level == null || it.level in event.targetLevels) }
                val tag = matching.firstOrNull { it.favourite } ?: matching.firstOrNull()
                tag?.let {
                    user.id to PublicEventMatch(
                        tagId = it.tagId,
                        areaName = NotificationAreaRules.matchingAreaName(user.settings.notificationAreas, AreaFeature.EVENTS, event.location),
                    )
                }
            }
            .toMap()
        val near = event.location?.let { notificationAreaService.nearbyEventReceivers(it) }.orEmpty()
            .filter { it.userId !in audience && it.userId !in hobby }
            .associate { it.userId to PublicEventMatch(tagId = null, areaName = it.areaName) }

        val candidates = hobby + near
        if (candidates.isEmpty()) return
        val blocked = friendsLookupService.getRowsBetween(event.creatorId, candidates.keys)
            .filter { it.status == FriendshipStatus.BLOCKED }
            .map { if (it.userId1 == event.creatorId) it.userId2 else it.userId1 }
            .toSet()
        val receivers = candidates - blocked

        val catalog = tagLookupService.loadCatalog()
        val tagNames = receivers.values.mapNotNull { it.tagId }.distinct()
            .mapNotNull { id -> catalog[id]?.let { id to TagNames(it.nameEn, it.nameDe, it.nameIt, it.nameDeAt) } }
            .toMap()
        notificationService.notifyPublicEvent(response, receivers, tagNames)
    }

    private fun createEventGroup(creatorId: ObjectId, eventRequest: EventRequest, profilePic: MultipartFile?, groupExpiresAt: Instant?): ObjectId =
        chatService.createGroupChat(
            name = eventRequest.title.trim(), //Full title, the client marks event groups with an icon
            members = emptyList(), //only creator
            creatorId = creatorId,
            description = eventRequest.description.take(200),
            profilePic = profilePic,
            createdFromEvent = true,
            membersCanAdd = eventRequest.membersCanAdd,
            historyVisibility = HistoryVisibility.FULL, //Whoever joins the event reads the whole chat
            expiresAt = groupExpiresAt
        ).id

    /**
     * Gives a groupless [event] a group chat on edit: the chat it was detached from
     * ([Event.previousChatId]) while that chat still exists and the creator is still in it, else a
     * new one. The link is only written while the event is still groupless, so two saves at the
     * same moment can not each attach a chat; a new chat that lost that race is deleted again.
     *
     * Everyone who accepted the event goes straight into the chat, so they stay part of it
     * instead of having to join again (no friendship check, same as a regular join). A
     * reconnected chat also takes its members back as going - being in an event's group is what
     * counts as accepting it, and for an invite-only event that needs the invite too - and its
     * timer follows the event again.
     *
     * @return true when this call linked a chat.
     */
    private fun linkGroup(event: Event, upsertingUser: ObjectId, eventRequest: EventRequest, profilePic: MultipartFile?, groupExpiresAt: Instant?): Boolean {
        val oldGroupId = event.previousChatId?.takeIf { chatLookupService.isMember(event.creatorId, it) }
        val groupId = oldGroupId ?: createEventGroup(event.creatorId, eventRequest, profilePic, groupExpiresAt)

        val linked = eventsLookupService.linkChat(event.id, groupId, updatedBy = upsertingUser)
        if (linked == null) {
            // Another save gave the event a chat first (or the event is gone) - that one stays
            if (oldGroupId == null) chatService.deleteChat(groupId, deletedBy = upsertingUser)
            return false
        }

        // The old chat may have been deleted between the check above and the link. deleteGroup
        // marks the group deleted before it looks for its event, so either it found and detached
        // the event, or the group shows as deleted here.
        if (oldGroupId != null && chatLookupService.getChat(oldGroupId) == null) {
            eventsLookupService.detachChat(event.id, oldGroupId, previousChatId = null, updatedBy = null)
            return false
        }

        val members = chatLookupService.getMembers(groupId).map { it.userId }.toSet()

        val acceptedOutside = linked.participations
            .filter { it.status == EventParticipationStatus.ACCEPTED && it.userId != linked.creatorId && it.userId !in members }
            .map { it.userId }
            .distinct()
        acceptedOutside.forEach { userId ->
            try {
                chatService.addMember(chatId = groupId, memberId = userId)
            } catch (_: IllegalArgumentException) {
                // joined the chat at the same moment - already where they belong
            }
        }

        if (oldGroupId != null) {
            val acceptedIds = linked.participations
                .filter { it.status == EventParticipationStatus.ACCEPTED }
                .map { it.userId }
                .toSet()
            members.filter { it != linked.creatorId && it !in acceptedIds }.forEach { memberId ->
                if (linked.visibility == EventVisibility.INVITED_FRIENDS_ONLY) {
                    eventsLookupService.addInvitedUser(linked.id, memberId)
                }
                eventsLookupService.upsertParticipation(linked.id, memberId, EventParticipationStatus.ACCEPTED)
            }

            chatService.setChatExpiresAt(groupId, groupExpiresAt)

            systemMessageService.chatEvent(
                chatId = groupId,
                eventType = SystemEventType.EVENT_GROUP_RELINKED,
                actorId = upsertingUser,
                text = linked.title,
            )
        }

        if (acceptedOutside.isNotEmpty()) {
            chatService.touchChat(groupId)
            notifyChat(groupId)
        }

        return true
    }

    /**
     * The handled reminders an edit keeps: those of the new start (all others are stale once the
     * start moved). On top, a reminder that is new - a new lead time, a moved start or a new
     * event - and already past is marked handled, so it is never sent late. A reminder that was
     * set before and just became due stays open: the scheduler sends it on its next run.
     *
     * Re-reads the stored entries so a reminder the scheduler claimed while this edit ran is kept.
     */
    private fun sentRemindersAfterSave(existing: Event?, startDate: Instant, reminderMinutes: List<Int>, now: Instant): List<SentReminder> {
        val stored = existing?.let { eventsLookupService.findById(it.id)?.sentReminders ?: it.sentReminders }.orEmpty()
        val kept = stored.filter { it.startDate == startDate }.distinct()

        val alreadySet = existing?.takeIf { it.startDate == startDate }?.reminderMinutes.orEmpty().toSet()
        val skipped = reminderMinutes
            .filter { lead -> lead !in alreadySet && kept.none { it.leadMinutes == lead } }
            .filter { lead -> startDate - lead.minutes <= now }
            .map { SentReminder(leadMinutes = it, startDate = startDate) }

        return kept + skipped
    }

    /**
     * Going users plus, while the event can still be joined, invited users who did not answer at all
     * (no SEEN, no DISMISSED entry). After that those no longer have the event.
     */
    private fun changeAlertRecipients(event: Event): Set<ObjectId> {
        val going = event.participations.filter { it.status == EventParticipationStatus.ACCEPTED }.map { it.userId }.toSet()
        if (!eventsLookupService.canBeJoined(event)) return going
        val answered = event.participations.map { it.userId }.toSet()
        return going + event.invitedUsers.filter { it !in answered }
    }

    /** Going users plus the creator. */
    private fun reminderRecipients(event: Event): Set<ObjectId> =
        (event.participations.filter { it.status == EventParticipationStatus.ACCEPTED }.map { it.userId } + event.creatorId).toSet()

    /** Sends every due start reminder and sign-up reminder. */
    fun sendDueReminders(now: Instant = Clock.System.now()) {
        sendDueStartReminders(now)
        sendDueSignupReminders(now)
    }

    /**
     * Sends every due reminder of the upcoming events, see [Event.reminderMinutes]. When several
     * reminders of one event are due at once (the server was down), only the one with the
     * shortest lead time is sent and the others are marked handled with it. An event with a group
     * chat also gets an [SystemEventType.EVENT_REMINDER] system message there, once per sent reminder.
     */
    private fun sendDueStartReminders(now: Instant) {
        eventsLookupService.getUpcomingEventsWithReminders(now).forEach { event ->
            runCatching {
                val due = event.reminderMinutes.filter { event.reminderDueAt(it) <= now && !event.isReminderHandled(it) }
                if (due.isEmpty()) return@forEach

                val lead = due.min()
                if (!eventsLookupService.claimReminders(event, claimedLead = lead, leadMinutes = due)) return@forEach

                notificationService.notifyEventReminder(
                    recipients = reminderRecipients(event),
                    eventId = event.id.toHexString(),
                    eventTitle = event.title,
                    startDate = event.startDate,
                    leadMinutes = lead,
                )

                // Seen by every group member; silent, the reminder push above is the notification
                event.chatId?.let { groupId ->
                    systemMessageService.chatEvent(
                        chatId = groupId,
                        eventType = SystemEventType.EVENT_REMINDER,
                        actorId = event.creatorId,
                        text = event.title,
                        timestamp = event.startDate.toEpochMilliseconds(),
                        leadMinutes = lead,
                    )
                }
            }.onFailure { e ->
                AppLogger.error("Event reminder for ${event.id.toHexString()} failed: ${e.message}", tag = "send_event_reminder_failed", error = e)
            }
        }
    }

    /**
     * Sends the reminder one day before the sign-up deadline, once per deadline value, see
     * [signupReminderRecipients]. A deadline set less than a day ahead was marked handled on save and
     * gets none. Late after a server downtime, but never after the deadline. No group chat message:
     * the members are going already.
     */
    private fun sendDueSignupReminders(now: Instant) {
        eventsLookupService.getEventsDueForSignupReminder(now).forEach { candidate ->
            runCatching {
                val deadline = candidate.signupDeadline ?: return@forEach
                if (deadline <= now || deadline - SIGNUP_REMINDER_LEAD > now || candidate.signupReminderSentFor == deadline) return@forEach
                val event = eventsLookupService.claimSignupReminder(candidate) ?: return@forEach

                notificationService.notifyEventReminder(
                    recipients = signupReminderRecipients(event),
                    eventId = event.id.toHexString(),
                    eventTitle = event.title,
                    startDate = event.startDate,
                    leadMinutes = SIGNUP_REMINDER_LEAD.inWholeMinutes.toInt(),
                    signupDeadline = deadline,
                )
            }.onFailure { e ->
                AppLogger.error("Sign-up reminder for ${candidate.id.toHexString()} failed: ${e.message}", tag = "send_signup_reminder_failed", error = e)
            }
        }
    }

    /**
     * Who still has to decide: every MAYBE (invited or not) and the invitees who did not answer (no
     * entry or SEEN). Not the creator, and not members of the event's group chat: they count as going.
     * Nobody while the event is full: there is no place to decide about.
     */
    private fun signupReminderRecipients(event: Event): Set<ObjectId> {
        if (eventsLookupService.isFull(event)) return emptySet()
        val members = event.chatId?.let { id -> chatLookupService.getMembers(id).map { it.userId }.toSet() }.orEmpty()
        val answered = event.participations.filter { it.status != EventParticipationStatus.SEEN }.map { it.userId }.toSet()
        val maybes = event.participations.filter { it.status == EventParticipationStatus.MAYBE }.map { it.userId }
        return (maybes + event.invitedUsers.filter { it !in answered })
            .filter { it != event.creatorId && it !in members }
            .toSet()
    }

    /**
     * Resolves every passed sign-up deadline once per deadline value: the MAYBEs become going in the
     * order they answered (earliest first) until the event is full, by the same count as "Event is full"
     * (group event: they are added to its chat); the other MAYBEs and the invitees who never answered
     * (no entry or SEEN) become DISMISSED. The former MAYBEs get a SIGNED_UP or NOT_SIGNED_UP alert.
     */
    fun resolveSignups(now: Instant = Clock.System.now()) {
        eventsLookupService.getEventsDueForSignupResolution(now).forEach { candidate ->
            runCatching {
                if (!candidate.isSignupClosed(now) || candidate.signupResolvedFor == candidate.signupDeadline) return@forEach
                val event = eventsLookupService.claimSignupResolution(candidate) ?: return@forEach
                resolveSignup(event)
            }.onFailure { e ->
                AppLogger.error("Sign-up resolution for ${candidate.id.toHexString()} failed: ${e.message}", tag = "event_signup_resolution_failed", error = e)
            }
        }
    }

    private fun resolveSignup(event: Event) {
        val groupId = event.chatId
        //Group members always count as going; this also repairs members without an entry (joined before participations existed)
        val members = groupId?.let { id -> chatLookupService.getMembers(id).map { it.userId }.toSet() }.orEmpty()
        var going = event.participations.count { it.status == EventParticipationStatus.ACCEPTED }
        var changed = false
        val signedUp = mutableListOf<ObjectId>()
        val notSignedUp = mutableListOf<ObjectId>()

        val maybes = event.participations
            .filter { it.status == EventParticipationStatus.MAYBE && it.userId != event.creatorId }
            .sortedBy { it.updatedAt }
            .map { it.userId }
        for (userId in maybes) {
            val gotPlace = if (groupId != null) addToEventGroup(groupId, userId, event) else event.maxUsers?.let { going < it } ?: true
            val status = if (gotPlace) EventParticipationStatus.ACCEPTED else EventParticipationStatus.DISMISSED
            //Skipped when the answer changed meanwhile (stepped out at the same moment)
            eventsLookupService.changeParticipationIf(event.id, userId, setOf(EventParticipationStatus.MAYBE), status) ?: continue
            changed = true
            if (gotPlace) {
                going++
                signedUp += userId
            } else {
                notSignedUp += userId
            }
        }

        val answered = event.participations.filter { it.status != EventParticipationStatus.SEEN }.map { it.userId }.toSet()
        event.invitedUsers.filter { it != event.creatorId && it !in answered }.forEach { userId ->
            val status = if (userId in members) EventParticipationStatus.ACCEPTED else EventParticipationStatus.DISMISSED
            if (eventsLookupService.changeParticipationIf(event.id, userId, setOf(EventParticipationStatus.SEEN), status) != null) changed = true
        }

        if (!changed) return
        val resolved = eventsLookupService.findById(event.id) ?: return
        notificationService.notifyEventUpdate(event = resolved, newEntry = false, deleted = false, alsoNotify = signedUp + notSignedUp)
        for ([recipients, kind] in listOf(signedUp to EventChangeKind.SIGNED_UP, notSignedUp to EventChangeKind.NOT_SIGNED_UP)) {
            //Nobody triggered it, so the alert names the creator
            notificationService.notifyEventChangeAlert(
                recipients = recipients,
                eventId = resolved.id.toHexString(),
                eventTitle = resolved.title,
                changes = listOf(kind),
                startDate = resolved.startDate,
                endDate = resolved.endsAt(),
                actorId = resolved.creatorId,
            )
        }
    }

    /**
     * Puts [userId] into the group [groupId] of [event] for the sign-up resolution, like a join.
     * @return true when they are in it now, false when the group is full.
     */
    private fun addToEventGroup(groupId: ObjectId, userId: ObjectId, event: Event): Boolean {
        if (chatLookupService.isMember(userId, groupId)) return true
        try {
            chatService.addMember(chatId = groupId, memberId = userId, event = event)
        } catch (e: IllegalArgumentException) {
            //Full, unless an admin added them at the same moment
            return chatLookupService.isMember(userId, groupId)
        }
        chatService.touchChat(groupId)
        notifyChat(groupId)
        systemMessageService.chatEvent(
            chatId = groupId,
            eventType = SystemEventType.GROUP_MEMBER_JOINED_EVENT,
            actorId = userId,
        )
        return true
    }

    /**
     * Break the event <-> group link. Both flags false = detach only: the event survives with
     * groupId = null and the group survives (keeping its expiresAt). The event remembers that chat
     * as previousGroupId, so a later createGroup reconnects it. Each true flag deletes that side.
     */
    fun detachEvent(requestingUser: ObjectId, eventId: String, deleteGroup: Boolean, deleteEvent: Boolean) {
        val event = eventsLookupService.findById(eventId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Event not found")

        requireOrLog(
            "detach_event_not_creator",
            requestingUser == event.creatorId,
            { "Unauthorized event action - user: ${userLookupService.getUsername(requestingUser)}, eventId: ${event.id.toHexString()}, creator: ${userLookupService.getUsername(event.creatorId)}" }
        ) { "You can not change this event, you are not the creator" }

        val groupId = event.chatId
        val now = Clock.System.now()

        if (deleteEvent) {
            eventsLookupService.deleteEvent(event)
            notificationService.notifyEventUpdate(
                event = event,
                newEntry = false,
                deleted = true
            )

            // Deleting an event that happened is cleanup, not a cancellation
            if (!event.hasHappened(now)) {
                notificationService.notifyEventChangeAlert(
                    recipients = changeAlertRecipients(event) - requestingUser,
                    eventId = event.id.toHexString(),
                    eventTitle = event.title,
                    changes = listOf(EventChangeKind.CANCELLED),
                    startDate = event.startDate,
                    endDate = event.endsAt(),
                    actorId = requestingUser,
                )
                if (groupId != null && !deleteGroup) {
                    systemMessageService.chatEvent(
                        chatId = groupId,
                        eventType = SystemEventType.EVENT_CANCELLED,
                        actorId = requestingUser,
                        text = event.title,
                    )
                }
            }
        } else if (groupId != null) {
            // A kept chat is remembered (while the creator is still in it), so turning the group
            // on again in the event reconnects this chat instead of making a second one
            val keptChat = groupId.takeIf { !deleteGroup && chatLookupService.isMember(requestingUser, it) }
            eventsLookupService.detachChat(
                eventId = event.id,
                chatId = groupId,
                previousChatId = keptChat,
                updatedBy = requestingUser,
            )?.let { detached ->
                notificationService.notifyEventUpdate(
                    event = detached,
                    newEntry = false,
                    deleted = false
                )
                if (!deleteGroup) {
                    systemMessageService.chatEvent(
                        chatId = groupId,
                        eventType = SystemEventType.EVENT_DETACHED,
                        actorId = requestingUser,
                        text = event.title,
                    )
                }
            }
        }

        if (deleteGroup && groupId != null) {
            // The event side is already handled above, so the group must not cascade into it
            chatService.deleteChat(groupId, deletedBy = requestingUser, deleteConnectedEvent = false)
        }
    }

    fun joinEvent(joiningUser: ObjectId, eventJoinRequest: EventJoinRequest): EventJoinResponse {

        val event = eventsLookupService.findById(eventJoinRequest.eventId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Event not found")

        //Check if can access event (the deadline is checked below, with its own answer)
        requireOrLog(
            "join_event_no_access",
            eventsLookupService.canSeeByVisibility(joiningUser, event, friendsLookupService.getFriends(joiningUser)),
            { "Unauthorized event action - user: ${userLookupService.getUsername(joiningUser)}, eventId: ${event.id.toHexString()}: Cannot access event" }
        ) { "You can not access this event" }

        val groupId = event.chatId
            ?: refuse(HttpStatus.BAD_REQUEST, "This event has no group to join")

        // A retried join that already went through is a no-op: same answer, no second system message or push
        if (chatLookupService.isMember(joiningUser, groupId)) {
            return EventJoinResponse(
                chat = chatService.getChatResponse(groupId, joiningUser),
                event = event.toResponse()
            )
        }

        //After the deadline nobody signs up any more. An admin can still add someone to the group chat
        requireAllowed(!event.isSignupClosed(Clock.System.now())) { "Sign-up is closed" }

        //Add to group, under the optional participant cap (checked under the chat's lock)
        try {
            chatService.addMember(
                chatId = groupId,
                memberId = joiningUser,
                event = event,
            )
        } catch (e: IllegalArgumentException) {
            // The same join from a second device at the same moment went in first: same answer as a retry
            if (!chatLookupService.isMember(joiningUser, groupId)) throw e
            return EventJoinResponse(
                chat = chatService.getChatResponse(groupId, joiningUser),
                event = event.toResponse()
            )
        }
        chatService.touchChat(groupId)
        notifyChat(groupId)

        systemMessageService.chatEvent(
            chatId = groupId,
            eventType = SystemEventType.GROUP_MEMBER_JOINED_EVENT,
            actorId = joiningUser,
        )

        //Joining the group is the accept for a group event - the participation list must not disagree with it
        val updatedEvent = eventsLookupService.upsertParticipation(
            eventId = event.id,
            userId = joiningUser,
            status = EventParticipationStatus.ACCEPTED
        )
        val eventResponse = (updatedEvent ?: event).toResponse()

        if (updatedEvent != null) {
            notificationService.notifyEventUpdate(
                event = updatedEvent,
                newEntry = false,
                deleted = false
            )
        }

        return EventJoinResponse(
            chat = chatService.getChatResponse(groupId, joiningUser),
            event = eventResponse
        )

    }



    /**
     * Records how [requestingUser] responded to an event: SEEN when they opened it, ACCEPTED,
     * MAYBE or DISMISSED when they answered it. Returns the current event either way, so a caller whose
     * write was a no-op (SEEN on an event they already responded to) still gets fresh state. Null when the
     * answer is saved but the user does not get the event any more (full or sign-up closed, and not going).
     */
    fun setParticipation(requestingUser: ObjectId, request: EventParticipationRequest): EventResponse? {
        val event = eventsLookupService.findById(request.eventId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Event not found")
        val friends = friendsLookupService.getFriends(requestingUser)

        requireOrLog(
            "set_event_participation_no_access",
            eventsLookupService.canSeeByVisibility(requesterId = requestingUser, event = event, friends = friends),
            { "Unauthorized event action - user: ${userLookupService.getUsername(requestingUser)}, eventId: ${event.id.toHexString()}: Cannot access event" }
        ) { "You can not access this event" }

        //After the deadline nobody signs up or answers maybe any more; stepping out (DISMISSED) and SEEN stay
        val signingUp = request.status == EventParticipationStatus.ACCEPTED || request.status == EventParticipationStatus.MAYBE
        requireAllowed(!(signingUp && event.isSignupClosed(Clock.System.now()))) { "Sign-up is closed" }

        //Being in the event group IS the accept, so the group member list decides for a group event:
        //a member can not dismiss it or answer maybe (they have to leave the group), and anything weaker
        //than ACCEPTED becomes ACCEPTED. That second rule also repairs members who joined before
        //participations existed - their first open writes the entry they should have had.
        val isGroupMember = event.chatId != null && chatLookupService.isMember(requestingUser, event.chatId)

        //The creator counts as going for as long as the event exists, so a stored maybe would contradict that
        requireAllowed(!(request.status == EventParticipationStatus.MAYBE && event.creatorId == requestingUser)) {
            "You created this event, you are always going"
        }

        //Refused explicitly: a member already marked ACCEPTED keeps the requested status below,
        //so without this a MAYBE would be stored for someone who is in the group
        val notGoing = request.status == EventParticipationStatus.DISMISSED || request.status == EventParticipationStatus.MAYBE
        requireAllowed(!(isGroupMember && notGoing)) {
            "You joined this event, leave the group chat first"
        }

        //Left as the requested status when the member is already marked ACCEPTED, so a repeated
        //SEEN stays the silent no-op it is for everyone else instead of rewriting the entry
        val alreadyAccepted = eventsLookupService.findParticipation(event, requestingUser)
            ?.status == EventParticipationStatus.ACCEPTED
        val status = if (isGroupMember && !alreadyAccepted) EventParticipationStatus.ACCEPTED else request.status

        //Going and maybe are refused on a full event like a join, also with a group: an accept without
        //joining would show the full event to someone without a place. Whoever holds a place keeps it,
        //and a maybe that is already stored stays when the event fills up
        if (status == EventParticipationStatus.ACCEPTED || status == EventParticipationStatus.MAYBE) {
            requireAllowed(!eventsLookupService.isFullFor(event, requestingUser)) { "Event is full" }
        }

        //null = the write was a no-op (SEEN on an already answered event); nothing changed, nothing to push
        val updated = eventsLookupService.upsertParticipation(
            eventId = event.id,
            userId = requestingUser,
            status = status
        )

        //updatedBy stays untouched - it means "last content editor", and a response is not an edit
        if (updated != null) {
            notificationService.notifyEventUpdate(
                event = updated,
                newEntry = false,
                deleted = false
            )
        }

        return (updated ?: event)
            .takeIf { eventsLookupService.canAccess(requestingUser, it, friends) }
            ?.toResponse()
    }







    /**
     * Account deletion (F8): the user's own events are erased, and the user is taken off every
     * other event's invite list and participations. The audience learns it through the event update.
     * Runs before the friendships are deleted, so an event's audience (the creator's friends) is
     * still known. The chats of deleted events stay as plain groups for the remaining members.
     */
    fun removeUser(userId: ObjectId) {
        eventsLookupService.findByCreator(userId).forEach { event ->
            runCatching {
                eventsLookupService.eraseEvent(event)
                // The audience of a soft-deleted event already learned it when it was deleted
                if (event.deletedAt == null) {
                    notificationService.notifyEventUpdate(event = event, newEntry = false, deleted = true)
                }
            }.onFailure { AppLogger.warn("Deleting event ${event.id} on account deletion failed: ${it.message}", user = userId) }
        }
        eventsLookupService.removeUserFromEvents(userId).forEach { event ->
            notificationService.notifyEventUpdate(event = event, newEntry = false, deleted = false)
        }
    }

    /** `chatchange` with the current state to every member of [chatId], after members were added here. */
    private fun notifyChat(chatId: ObjectId) {
        val chat = chatLookupService.getChat(chatId) ?: return
        notificationService.notifyChatUpdate(chat = chat, members = chatLookupService.getMembers(chatId))
    }
}
