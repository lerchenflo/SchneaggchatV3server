package com.lerchenflo.schneaggchatv3server.user

import com.lerchenflo.schneaggchatv3server.tags.TagCatalog
import com.lerchenflo.schneaggchatv3server.tags.TagLookupService
import com.lerchenflo.schneaggchatv3server.tags.model.Tag
import com.lerchenflo.schneaggchatv3server.tags.model.UserTagResponse
import com.lerchenflo.schneaggchatv3server.tags.model.toOwnTagResponses
import com.lerchenflo.schneaggchatv3server.tags.model.toUserTagResponse
import com.lerchenflo.schneaggchatv3server.user.usermodel.ProfileVisibility
import kotlin.time.Clock
import kotlin.time.Instant
import com.lerchenflo.schneaggchatv3server.chat.ChatLookupService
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
 * The tags follow the same rule per tag group, by the owner's own `tagVisibility` or the group
 * default, see [visibleTags].
 */
@Service
class ProfileAccessService(
    private val friendsLookupService: FriendsLookupService,
    private val chatLookupService: ChatLookupService,
    private val userLookupService: UserLookupService,
    private val tagLookupService: TagLookupService,
) {

    /** Single check: reads the friendship row and, only when needed, the shared groups. */
    fun canSee(viewerId: ObjectId, owner: User): Boolean {
        if (viewerId == owner.id) return true

        val interaction = friendsLookupService.getInteraction(viewerId = viewerId, otherUserId = owner.id)
        return canSee(viewerId, owner, interaction) {
            owner.id in chatLookupService.getGroupCoMemberIds(viewerId)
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
        val coMembers by lazy { chatLookupService.getGroupCoMemberIds(viewerId) }

        return owners.filter { owner ->
            owner.id == viewerId || owner.settings.profilePicVisibility.allows(
                ownerId = owner.id,
                friendshipStatus = rows[owner.id]?.status,
                requesterId = rows[owner.id]?.requesterId,
                sharesGroup = { owner.id in coMembers },
            )
        }.map { it.id }.toSet()
    }

    /**
     * What a batch of tag views needs, loaded once: the live catalog, and which of the owners
     * have a mutual partner link (their relationship tag names a user whose relationship tag names
     * them back). Build it with [tagViewContext].
     */
    class TagViewContext(
        val catalog: TagCatalog,
        val mutualPartnerOwners: Set<ObjectId>,
        val now: Instant,
    )

    /** One catalog query, plus one user query when an owner names a partner. */
    fun tagViewContext(owners: Collection<User>): TagViewContext {
        val partnerOf = owners.mapNotNull { owner -> owner.tags.firstNotNullOfOrNull { it.partnerId }?.let { owner.id to it } }
        val partners = if (partnerOf.isEmpty()) {
            emptyMap()
        } else {
            userLookupService.findAllById(partnerOf.map { it.second }.distinct()).associateBy { it.id }
        }
        val mutual = partnerOf
            .filter { (ownerId, partnerId) -> partners[partnerId]?.tags?.any { it.partnerId == ownerId } == true }
            .map { it.first }
            .toSet()
        return TagViewContext(tagLookupService.loadCatalog(), mutual, Clock.System.now())
    }

    /** Who sees [owner]'s tags of [group]: the owner's own choice, else the group default. */
    fun tagVisibility(owner: User, group: Tag): ProfileVisibility =
        owner.settings.tagVisibility[group.id] ?: group.group?.defaultVisibility ?: ProfileVisibility.PUBLIC

    /**
     * [owner]'s tags as [viewerId] gets them: only groups whose [tagVisibility] allows the viewer (same
     * rule as the picture, the pending receiver sees the sender's), no expired LOOKING_FOR entries, the
     * partner only on a mutual link. The owner gets everything. [interaction] and [sharesGroup] as in [canSee].
     */
    fun visibleTags(
        viewerId: ObjectId,
        owner: User,
        interaction: FriendsLookupService.UserInteraction?,
        context: TagViewContext,
        sharesGroup: () -> Boolean,
    ): List<UserTagResponse> {
        if (viewerId == owner.id) return owner.tags.toOwnTagResponses()

        val allowedByGroup = HashMap<String, Boolean>()
        val showPartner = owner.id in context.mutualPartnerOwners
        return owner.tags
            .filter { tag ->
                val group = context.catalog.groupOf(tag.tagId) ?: return@filter false
                val expired = tag.expiresAt?.let { it <= context.now } == true
                !expired && allowedByGroup.getOrPut(group.id) {
                    tagVisibility(owner, group).allows(
                        ownerId = owner.id,
                        friendshipStatus = interaction?.status,
                        requesterId = interaction?.requesterId,
                        sharesGroup = sharesGroup,
                    )
                }
            }
            .map { it.toUserTagResponse(showPartner) }
    }

    /** Single view without a friendship row or context in hand (user popup). */
    fun visibleTags(viewerId: ObjectId, owner: User): List<UserTagResponse> {
        if (viewerId == owner.id) return owner.tags.toOwnTagResponses()

        val interaction = friendsLookupService.getInteraction(viewerId = viewerId, otherUserId = owner.id)
        return visibleTags(viewerId, owner, interaction, tagViewContext(listOf(owner))) {
            owner.id in chatLookupService.getGroupCoMemberIds(viewerId)
        }
    }

    /** Everyone who shares a GROUP chat with [userId] (DIRECT chats do not count), for [canSee] batches. */
    fun coMemberIds(userId: ObjectId): Set<ObjectId> = chatLookupService.getGroupCoMemberIds(userId)
}
