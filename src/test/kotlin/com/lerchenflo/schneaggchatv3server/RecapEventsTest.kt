package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.events.eventmodel.Event
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventParticipation
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventParticipationStatus
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventVisibility
import com.lerchenflo.schneaggchatv3server.events.eventmodel.hasEnded
import com.lerchenflo.schneaggchatv3server.events.eventmodel.hasHappened
import com.lerchenflo.schneaggchatv3server.recap.FriendTags
import com.lerchenflo.schneaggchatv3server.recap.buildEventsRecap
import com.lerchenflo.schneaggchatv3server.recap.growthPercent
import com.lerchenflo.schneaggchatv3server.recap.model.BiggestEventRecap
import com.lerchenflo.schneaggchatv3server.recap.model.CategoryCount
import com.lerchenflo.schneaggchatv3server.recap.model.CommonHobbiesRow
import com.lerchenflo.schneaggchatv3server.recap.model.EventsRecap
import com.lerchenflo.schneaggchatv3server.recap.model.NamedCount
import com.lerchenflo.schneaggchatv3server.recap.rankCommonHobbies
import com.lerchenflo.schneaggchatv3server.recap.recapWindow
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class RecapEventsTest {

    private val me = ObjectId()
    private val anna = ObjectId()
    private val ben = ObjectId()
    private val t0 = Instant.parse("2026-06-01T18:00:00Z")

    private fun event(
        creator: ObjectId,
        start: Instant,
        accepted: List<ObjectId> = emptyList(),
        dismissed: List<ObjectId> = emptyList(),
        title: String = "Event",
        category: String = "sport",
        deletedAt: Instant? = null,
        closeDate: Instant? = start + 2.hours,
    ) = Event(
        creatorId = creator,
        categoryId = category,
        title = title,
        description = "",
        chatId = null,
        location = null,
        startDate = start,
        closeDate = closeDate,
        invitedUsers = emptyList(),
        participations = accepted.map { EventParticipation(it, EventParticipationStatus.ACCEPTED, start) } +
            dismissed.map { EventParticipation(it, EventParticipationStatus.DISMISSED, start) },
        visibility = EventVisibility.FRIENDS_ONLY,
        createdAt = start,
        updatedAt = start,
        updatedBy = creator,
        deletedAt = deletedAt,
    )

    private fun recap(events: List<Event>, canAccess: (Event) -> Boolean = { true }): EventsRecap {
        val window = recapWindow(2026)
        return buildEventsRecap(events, me, window.first, window.second, canAccess) { if (it == anna) "Anna" else "Ben" }
    }

    @Test
    fun `counts created, joined, guests, buddy and category`() {
        val result = recap(
            listOf(
                // The creator has no entry of their own here, as in old events
                event(me, t0, accepted = listOf(anna, ben), title = "Grillen", category = "party"),
                event(me, t0 + 1.days, accepted = listOf(me, anna), dismissed = listOf(ben)),
                event(anna, t0 + 2.days, accepted = listOf(anna, me)),
                // Before the season (it starts on 15 Dec 2025, 00:00 in Vienna): all time only
                event(me, Instant.parse("2025-12-14T22:59:59Z"), accepted = listOf(ben)),
            )
        )

        assertEquals(2, result.eventsCreatedThisYear)
        assertEquals(3, result.eventsCreatedAllTime)
        assertEquals(1, result.eventsJoinedThisYear)
        assertEquals(1, result.eventsJoinedAllTime)
        assertEquals(BiggestEventRecap("Grillen", 3, t0.toEpochMilliseconds()), result.biggestEvent)
        assertEquals(NamedCount(anna.toHexString(), "Anna", group = false, count = 3), result.topBuddy)
        assertEquals(CategoryCount("sport", 2), result.favouriteCategory)
        assertEquals(3, result.guestsThisYear)
    }

    @Test
    fun `an event deleted before its end is cancelled, one deleted after it counts`() {
        val result = recap(
            listOf(
                event(me, t0, accepted = listOf(anna), title = "Cancelled", deletedAt = t0 + 1.hours),
                event(me, t0, accepted = listOf(ben), title = "Over", deletedAt = t0 + 1.days),
            )
        )

        assertEquals(1, result.eventsCreatedThisYear)
        assertEquals(1, result.eventsCreatedAllTime)
        assertEquals("Over", result.biggestEvent?.title)
        assertEquals(ben.toHexString(), result.topBuddy?.id)
        assertEquals(1, result.guestsThisYear)
    }

    @Test
    fun `without an end date an event deleted after its start counts, one deleted before it is cancelled`() {
        val result = recap(
            listOf(
                event(me, t0, accepted = listOf(anna), title = "Cancelled", deletedAt = t0 - 1.hours, closeDate = null),
                event(me, t0, accepted = listOf(ben), title = "Over", deletedAt = t0 + 1.hours, closeDate = null),
            )
        )

        assertEquals(1, result.eventsCreatedThisYear)
        assertEquals("Over", result.biggestEvent?.title)
    }

    @Test
    fun `an event ends at its end date, without one 8 hours after its start`() {
        val open = event(me, t0, closeDate = null)
        assertFalse(open.hasEnded(t0 + 8.hours - 1.seconds))
        assertTrue(open.hasEnded(t0 + 8.hours))
        assertFalse(open.hasHappened(t0 - 1.seconds))
        assertTrue(open.hasHappened(t0))

        val closed = event(me, t0)
        assertFalse(closed.hasEnded(t0 + 2.hours - 1.seconds))
        assertTrue(closed.hasEnded(t0 + 2.hours))
        assertFalse(closed.hasHappened(t0 + 2.hours - 1.seconds))
        assertTrue(closed.hasHappened(t0 + 2.hours))
    }

    @Test
    fun `the title of an event without access is never used, its numbers are`() {
        val hidden = event(anna, t0, accepted = listOf(me, ben), title = "Hidden")
        val open = event(anna, t0 + 1.days, accepted = listOf(me), title = "Open")

        val result = recap(listOf(hidden, open)) { it.id != hidden.id }
        assertEquals("Open", result.biggestEvent?.title)
        assertEquals(2, result.eventsJoinedThisYear)
        assertEquals(2, result.topBuddy?.count)

        assertNull(recap(listOf(hidden)) { false }.biggestEvent)
    }

    @Test
    fun `alone at an event gives no biggest event and no buddy, a tie goes to the latest start`() {
        val alone = recap(listOf(event(me, t0, accepted = listOf(me))))
        assertNull(alone.biggestEvent)
        assertNull(alone.topBuddy)
        assertEquals(0, alone.guestsThisYear)
        assertEquals(CategoryCount("sport", 1), alone.favouriteCategory)

        val tie = recap(
            listOf(
                event(anna, t0, accepted = listOf(me), title = "Early", category = "a"),
                event(ben, t0 + 1.days, accepted = listOf(me), title = "Late", category = "b"),
            )
        )
        assertEquals("Late", tie.biggestEvent?.title)
        assertEquals(ben.toHexString(), tie.topBuddy?.id)
        assertEquals("b", tie.favouriteCategory?.categoryId)

        val empty = recap(emptyList())
        assertEquals(EventsRecap(0, 0, 0, 0, null, null, null, 0), empty)
    }

    @Test
    fun `growth in whole percent, none without a year before`() {
        assertEquals(50, growthPercent(now = 120, before = 80))
        assertEquals(-33, growthPercent(now = 2, before = 3))
        assertEquals(-100, growthPercent(now = 0, before = 5))
        assertEquals(0, growthPercent(now = 5, before = 5))
        assertNull(growthPercent(now = 5, before = 0))
    }

    @Test
    fun `common hobbies rank by count, then name, and keep three friends`() {
        val rows = rankCommonHobbies(
            myTagIds = listOf("ski", "bike", "chess"),
            friends = listOf(
                FriendTags("4", "dora", listOf("ski")),
                FriendTags("3", "carl", listOf("chess")),
                FriendTags("2", "ben", listOf("golf")),
                FriendTags("1", "anna", listOf("chess", "ski", "golf")),
                FriendTags("5", "emil", listOf("bike")),
            ),
        )
        assertEquals(
            listOf(
                CommonHobbiesRow("1", "anna", 2, listOf("ski", "chess")),
                CommonHobbiesRow("3", "carl", 1, listOf("chess")),
                CommonHobbiesRow("4", "dora", 1, listOf("ski")),
            ),
            rows,
        )
    }
}
