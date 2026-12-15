@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.user.recap

import com.lerchenflo.schneaggchatv3server.events.eventmodel.Event
import com.lerchenflo.schneaggchatv3server.events.eventmodel.EventParticipationStatus
import com.lerchenflo.schneaggchatv3server.events.eventmodel.tookPlace
import com.lerchenflo.schneaggchatv3server.tags.model.TagGroupKind
import com.lerchenflo.schneaggchatv3server.user.ProfileAccessService
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import com.lerchenflo.schneaggchatv3server.user.friends.friendshipmodel.FriendshipStatus
import com.lerchenflo.schneaggchatv3server.user.recap.model.BiggestEventRecap
import com.lerchenflo.schneaggchatv3server.user.recap.model.CategoryCount
import com.lerchenflo.schneaggchatv3server.user.recap.model.CommonHobbiesRow
import com.lerchenflo.schneaggchatv3server.user.recap.model.EventsRecap
import com.lerchenflo.schneaggchatv3server.user.recap.model.NamedCount
import com.lerchenflo.schneaggchatv3server.user.usermodel.User
import org.bson.types.ObjectId
import org.springframework.stereotype.Component
import kotlin.time.ExperimentalTime

private const val COMMON_HOBBIES_ROWS = 3

/** Everyone going: the creator (older events have no participation entry for them) and who accepted. */
private fun Event.goingUserIds(): Set<ObjectId> =
    setOf(creatorId) + participations.filter { it.status == EventParticipationStatus.ACCEPTED }.map { it.userId }

/**
 * Event numbers of [requesterId]. [events] are the started events they created or accepted, all
 * time, soft-deleted ones included (EventsLookupService.findStartedGoing). Only the title of the
 * biggest event could tell the requester something new about an event they lost access to, so only
 * that one is limited to [canAccess]. On a tie the event with the latest start decides.
 */
internal fun buildEventsRecap(
    events: List<Event>,
    requesterId: ObjectId,
    yearStart: Long,
    yearEnd: Long,
    canAccess: (Event) -> Boolean,
    nameFor: (ObjectId) -> String,
): EventsRecap {
    val [created, joined] = events.filter { it.tookPlace() }.partition { it.creatorId == requesterId }

    fun List<Event>.inYear() = filter { it.startDate.epochSeconds in yearStart until yearEnd }
    val createdThisYear = created.inYear()
    val joinedThisYear = joined.inYear()
    // Latest first, so the first maximum below is the one with the latest start
    val thisYear = (createdThisYear + joinedThisYear).sortedByDescending { it.startDate }

    return EventsRecap(
        eventsCreatedThisYear = createdThisYear.size.toLong(),
        eventsCreatedAllTime = created.size.toLong(),
        eventsJoinedThisYear = joinedThisYear.size.toLong(),
        eventsJoinedAllTime = joined.size.toLong(),
        biggestEvent = thisYear
            .filter { it.goingUserIds().size > 1 && canAccess(it) }
            .maxByOrNull { it.goingUserIds().size }
            ?.let { BiggestEventRecap(it.title, it.goingUserIds().size.toLong(), it.startDate.toEpochMilliseconds()) },
        topBuddy = thisYear
            .flatMap { it.goingUserIds() - requesterId }
            .groupingBy { it }.eachCount()
            .maxByOrNull { it.value }
            ?.let { NamedCount(id = it.key.toHexString(), name = nameFor(it.key), group = false, count = it.value.toLong()) },
        favouriteCategory = thisYear
            .groupingBy { it.categoryId }.eachCount()
            .maxByOrNull { it.value }
            ?.let { CategoryCount(it.key, it.value.toLong()) },
        guestsThisYear = createdThisYear.sumOf { (it.goingUserIds() - requesterId).size.toLong() },
    )
}

/** A friend with the tags the requester may see. */
internal data class FriendTags(val id: String, val name: String, val tagIds: List<String>)

/**
 * The friends with the most tags of [myTagIds], most first; on a tie by name, then id. The tags of
 * a row keep the order of [myTagIds].
 */
internal fun rankCommonHobbies(myTagIds: List<String>, friends: List<FriendTags>): List<CommonHobbiesRow> =
    friends
        .map { (val id, val name, val tagIds) ->
            val common = myTagIds.filter { it in tagIds }
            CommonHobbiesRow(id = id, name = name, count = common.size.toLong(), tagIds = common)
        }
        .filter { it.count > 0 }
        .sortedWith(compareByDescending<CommonHobbiesRow> { it.count }.thenBy { it.name }.thenBy { it.id })
        .take(COMMON_HOBBIES_ROWS)

/**
 * Friends the requester has the most hobbies in common with. Tags have no history, so this is the
 * current state, not the recap year's. Friends' tags come from [ProfileAccessService.visibleTags]:
 * one hidden from the requester is neither counted nor listed.
 */
@Component
class RecapCommonHobbiesBuilder(
    private val friendsLookupService: FriendsLookupService,
    private val userLookupService: UserLookupService,
    private val profileAccessService: ProfileAccessService,
) {
    fun build(self: User): List<CommonHobbiesRow> {
        if (self.tags.isEmpty()) return emptyList()

        val interactions = friendsLookupService.getAllInteractions(self.id)
            .filter { it.status == FriendshipStatus.ACCEPTED }
            .associateBy { it.userId }
        val friends = userLookupService.findAllById(interactions.keys.toList())

        val context = profileAccessService.tagViewContext(friends)
        val coMembers by lazy { profileAccessService.coMemberIds(self.id) }

        // Only hobbies, languages and the like: no relationship, gender or looking-for tags
        val myTagIds = self.tags.map { it.tagId }
            .filter { context.catalog.groupOf(it)?.group?.kind == TagGroupKind.NORMAL }

        return rankCommonHobbies(myTagIds, friends.map { friend ->
            val visible = profileAccessService.visibleTags(self.id, friend, interactions[friend.id], context) {
                friend.id in coMembers
            }
            FriendTags(id = friend.id.toHexString(), name = friend.username, tagIds = visible.map { it.tagId })
        })
    }
}
