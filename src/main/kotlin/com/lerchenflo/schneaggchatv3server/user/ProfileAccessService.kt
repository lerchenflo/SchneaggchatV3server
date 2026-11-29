package com.lerchenflo.schneaggchatv3server.user

import com.lerchenflo.schneaggchatv3server.group.GroupLookupService
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import com.lerchenflo.schneaggchatv3server.user.usermodel.User
import com.lerchenflo.schneaggchatv3server.user.usermodel.allows
import org.bson.types.ObjectId
import org.springframework.stereotype.Service

/**
 * The single place that decides whether a viewer may see a user's profile picture, by the owner's
 * [com.lerchenflo.schneaggchatv3server.user.usermodel.ProfileVisibility] (rule in
 * [com.lerchenflo.schneaggchatv3server.user.usermodel.allows]). Used by `/users/profilepic/{id}`,
 * the user rows of `/users/sync` and the socket `userchange`, the search results and `/users/lookup`.
 *
 * The hobbies (with levels and notes) follow the same rule by the owner's own `hobbyVisibility`,
 * see [canSeeHobbies].
 */
@Service
class ProfileAccessService(
    private val friendsLookupService: FriendsLookupService,
    private val groupLookupService: GroupLookupService,
) {

    /** Single check: reads the friendship row and, only when needed, the shared groups. */
    fun canSee(viewerId: ObjectId, owner: User): Boolean {
        if (viewerId == owner.id) return true

        val interaction = friendsLookupService.getInteraction(viewerId = viewerId, otherUserId = owner.id)
        return canSee(viewerId, owner, interaction) {
            owner.id in groupLookupService.getCoMemberIds(viewerId)
        }
    }

    /**
     * Batch check without own reads: [interaction] is the friendship row between the two (null when
     * there is none), [sharesGroup] answers whether they share a group - pass a lookup in a co-member
     * set loaded once for the whole batch (sharing a group is symmetric, so either side's set works).
     */
    fun canSee(
        viewerId: ObjectId,
        owner: User,
        interaction: FriendsLookupService.UserInteraction?,
        sharesGroup: () -> Boolean,
    ): Boolean {
        if (viewerId == owner.id) return true

        return owner.settings.profilePicVisibility.allows(
            ownerId = owner.id,
            friendshipStatus = interaction?.status,
            requesterId = interaction?.requesterId,
            sharesGroup = sharesGroup,
        )
    }

    /**
     * The ids of [owners] whose picture [viewerId] may see, with one friendship query and, only
     * when an owner's setting depends on it, one co-member query.
     */
    fun visibleOwnerIds(viewerId: ObjectId, owners: Collection<User>): Set<ObjectId> {
        val rows = friendsLookupService.getRowsBetween(viewerId, owners.map { it.id }.toSet())
            .associateBy { if (it.userId1 == viewerId) it.userId2 else it.userId1 }
        val coMembers by lazy { groupLookupService.getCoMemberIds(viewerId) }

        return owners.filter { owner ->
            owner.id == viewerId || owner.settings.profilePicVisibility.allows(
                ownerId = owner.id,
                friendshipStatus = rows[owner.id]?.status,
                requesterId = rows[owner.id]?.requesterId,
                sharesGroup = { owner.id in coMembers },
            )
        }.map { it.id }.toSet()
    }

    /** Single hobby check without a friendship row in hand: reads it and, only when needed, the shared groups. */
    fun canSeeHobbies(viewerId: ObjectId, owner: User): Boolean {
        if (viewerId == owner.id) return true

        val interaction = friendsLookupService.getInteraction(viewerId = viewerId, otherUserId = owner.id)
        return canSeeHobbies(viewerId, owner, interaction) {
            owner.id in groupLookupService.getCoMemberIds(viewerId)
        }
    }

    /**
     * Hobby twin of [canSee]: whether [viewerId] may see [owner]'s hobbies, levels and notes, by the
     * owner's `hobbyVisibility`. Same arguments, same pending-request rule.
     */
    fun canSeeHobbies(
        viewerId: ObjectId,
        owner: User,
        interaction: FriendsLookupService.UserInteraction?,
        sharesGroup: () -> Boolean,
    ): Boolean {
        if (viewerId == owner.id) return true

        return owner.settings.hobbyVisibility.allows(
            ownerId = owner.id,
            friendshipStatus = interaction?.status,
            requesterId = interaction?.requesterId,
            sharesGroup = sharesGroup,
        )
    }

    /** Everyone who shares a group with [userId], for [canSee] batches. */
    fun coMemberIds(userId: ObjectId): Set<ObjectId> = groupLookupService.getCoMemberIds(userId)
}
