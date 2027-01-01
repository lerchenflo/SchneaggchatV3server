package com.lerchenflo.schneaggchatv3server.tags

import com.lerchenflo.schneaggchatv3server.tags.model.Tag
import com.lerchenflo.schneaggchatv3server.tags.model.TagCreateRequest
import com.lerchenflo.schneaggchatv3server.tags.model.TagNames
import com.lerchenflo.schneaggchatv3server.tags.model.TagResponse
import com.lerchenflo.schneaggchatv3server.tags.model.TagSyncResponse
import com.lerchenflo.schneaggchatv3server.tags.model.UserTagsResponse
import com.lerchenflo.schneaggchatv3server.tags.model.UserTag
import com.lerchenflo.schneaggchatv3server.tags.model.TagGroupKind
import com.lerchenflo.schneaggchatv3server.tags.model.TagGroupRules
import com.lerchenflo.schneaggchatv3server.tags.model.TagSelection
import com.lerchenflo.schneaggchatv3server.tags.model.UserTagRequest
import com.lerchenflo.schneaggchatv3server.tags.model.UserTagResponse
import com.lerchenflo.schneaggchatv3server.tags.model.toOwnTagResponses
import com.lerchenflo.schneaggchatv3server.tags.model.isGroup
import com.lerchenflo.schneaggchatv3server.tags.model.toDeletedTagResponse
import com.lerchenflo.schneaggchatv3server.tags.model.toTagResponse
import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
import com.lerchenflo.schneaggchatv3server.user.ProfileAccessService
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.friends.FriendsLookupService
import com.lerchenflo.schneaggchatv3server.user.usermodel.UserRole
import com.lerchenflo.schneaggchatv3server.util.SyncCollection
import com.lerchenflo.schneaggchatv3server.util.VersionCounterService
import org.bson.types.ObjectId
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

@Service
class TagService(
    private val tagLookupService: TagLookupService,
    private val versionCounterService: VersionCounterService,
    private val notificationService: NotificationService,
    private val userLookupService: UserLookupService,
    private val profileAccessService: ProfileAccessService,
    private val friendsLookupService: FriendsLookupService,
) {

    /**
     * Version-based catalog sync, the same for every user: everything with a version above [since],
     * oldest first, [pageSize] at a time. Bounded by [VersionCounterService.safeWatermark], so an
     * entry whose version is allocated but not yet written is never skipped.
     *
     * A first sync ([since] 0) leaves the tombstones out. Once the last page is out, [TagSyncResponse.newVersion]
     * is the watermark itself, so those left-out tombstones never come back on the next sync.
     */
    fun catalogSync(since: Long, pageSize: Int): TagSyncResponse {
        val watermark = versionCounterService.safeWatermark(SyncCollection.TAGS)
        // A client ahead of the server (database reset) would never get anything again: full resync
        val from = if (since > watermark) 0L else since

        val fetched = tagLookupService.findChangedSince(
            since = from,
            watermark = watermark,
            limit = pageSize + 1,
            includeDeleted = from > 0,
        )
        val page = fetched.take(pageSize)
        val moreEntries = fetched.size > pageSize

        val (deleted, live) = page.partition { it.deleted }

        return TagSyncResponse(
            updatedEntries = live.map { it.toTagResponse() },
            deletedEntries = deleted.map { it.toDeletedTagResponse() },
            newVersion = if (moreEntries) page.last().version else watermark,
            moreEntries = moreEntries,
        )
    }

    /**
     * A user adds a tag to the catalog directly below a group that is on the profile and allows
     * user tags, or below a branch of such a group ("Add X"; never below a leaf tag, never in
     * relationship, looking for or gender); everyone can use it at once.
     * A tag with one of the given names already in the catalog (case-insensitive, any of its four
     * names) is returned instead, nothing is created. Users never create groups.
     */
    fun createTag(creatorId: ObjectId, request: TagCreateRequest): TagResponse {
        val names = cleanNames(TagNames(request.nameEn, request.nameDe, request.nameIt, request.nameDeAt))

        // Directly below a profile group users may add to, or below a branch of one (docs/done/TAG_BRANCHES_PLAN.md); never below a leaf
        val catalog = tagLookupService.loadCatalog()
        val parent = catalog[request.parentId]
        val rules = parent?.let { catalog.groupOf(it.id)?.group }
        require(
            parent != null && (parent.isGroup || catalog.isBranch(parent.id)) && rules?.forProfile == true && rules.userCreatable
        ) { "Tags can't be created here" }

        val requestedNames = names.all()
        catalog.entries
            .firstOrNull { existing ->
                !existing.isGroup && existing.names().any { name -> requestedNames.any { it.equals(name, ignoreCase = true) } }
            }
            ?.let { return it.toTagResponse() }

        val now = Clock.System.now()
        val isAdmin = userLookupService.findById(creatorId)?.role == UserRole.ADMIN
        if (!isAdmin && tagLookupService.countCreatedInApp(creatorId, (now - 1.days).epochSeconds) >= MAX_CREATED_PER_DAY) {
            throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many new tags today")
        }

        val created = versionCounterService.withVersion(SyncCollection.TAGS) { version ->
            tagLookupService.insert(
                Tag(
                    id = ObjectId.get().toHexString(),
                    parentId = parent.id,
                    nameEn = names.nameEn,
                    nameDe = names.nameDe,
                    nameIt = names.nameIt,
                    nameDeAt = names.nameDeAt,
                    version = version,
                    createdBy = creatorId,
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }

        notificationService.notifyTagCatalogChange(created.version)
        return created.toTagResponse()
    }

    /**
     * Replaces [userId]'s tags with [requested] (the client sends its full list, in its order), checked
     * against the rules of each tag's group (see `docs/done/TAGS_SERVER_PLAN.md` section 2). A note over
     * [MAX_NOTE_LENGTH] passes only when it is unchanged from the stored one (a note an admin merge joined).
     * LOOKING_FOR entries get [UserTag.expiresAt] from the server clock: new (tagId not stored, an expired
     * stored entry counts as stored) or renewed = now + [LOOKING_FOR_DAYS] days, otherwise the stored one,
     * so an offline client sending an old list never revives an expired entry.
     * A real change bumps `updatedAt` and goes out as `userchange`.
     */
    fun setUserTags(userId: ObjectId, requested: List<UserTagRequest>): List<UserTagResponse> {
        require(requested.size <= MAX_TAGS_PER_USER) { "Too many tags" }
        require(requested.map { it.tagId }.distinct().size == requested.size) { "Duplicate tag" }
        require(requested.count { it.favourite } <= MAX_FAVOURITES) { "Too many favourites" }

        val catalog = tagLookupService.loadCatalog()
        val groups = requested.map { catalog.profileGroupOf(it.tagId) ?: throw catalogOutdated() }
        groups.groupBy { it.id }.forEach { (_, inGroup) ->
            require(inGroup.size <= 1 || inGroup.first().rules.selection == TagSelection.MANY) { "Only one tag allowed in group" }
        }

        val user = userLookupService.findById(userId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "User not found")
        val stored = user.tags.associateBy { it.tagId }
        val storedPartnerId = user.tags.firstNotNullOfOrNull { it.partnerId }
        val now = Clock.System.now()

        val cleaned = requested.mapIndexed { index, request ->
            val rules = groups[index].rules
            val kind = rules.kind
            require(if (rules.levels) request.level != null else request.level == null) { "Invalid level" }
            require(!request.favourite || kind == TagGroupKind.NORMAL) { "Invalid favourite" }

            val note = request.note?.trim()?.ifEmpty { null }
            require(
                note == null || (kind != TagGroupKind.GENDER && (note.length <= MAX_NOTE_LENGTH || note == stored[request.tagId]?.note))
            ) { "Invalid note" }

            val partnerId = request.partnerId?.let { raw ->
                require(kind == TagGroupKind.RELATIONSHIP && ObjectId.isValid(raw) && raw != userId.toHexString()) { "Invalid partner" }
                ObjectId(raw)
            }
            if (partnerId != null && partnerId != storedPartnerId && !friendsLookupService.areFriends(userId, partnerId)) {
                throw ResponseStatusException(HttpStatus.CONFLICT, "Partner must be a friend")
            }

            val links = request.linkedTagIds
            require(links.isEmpty() || kind == TagGroupKind.LOOKING_FOR) { "Invalid linked tag" }
            require(links.size <= MAX_LINKED_TAGS && links.distinct().size == links.size) { "Invalid linked tag" }
            links.forEach { id ->
                if (catalog[id] == null) throw catalogOutdated()
                val linkKind = catalog.profileGroupOf(id)?.rules?.kind
                require(linkKind == TagGroupKind.NORMAL || linkKind == TagGroupKind.GENDER) { "Invalid linked tag" }
            }

            val expiresAt = if (kind == TagGroupKind.LOOKING_FOR) {
                val storedExpiry = stored[request.tagId]?.expiresAt
                if (request.renew || storedExpiry == null) now + LOOKING_FOR_DAYS.days else storedExpiry
            } else {
                null
            }

            UserTag(
                tagId = request.tagId,
                level = request.level,
                note = note,
                favourite = request.favourite,
                partnerId = partnerId,
                linkedTagIds = links,
                expiresAt = expiresAt,
            )
        }

        if (cleaned != user.tags) {
            val updated = user.copy(tags = cleaned, updatedAt = now)
            userLookupService.save(updated)
            // Own devices and everyone with a friendship row; the rest sees it on the next popup / search
            notificationService.notifyUserUpdate(updated, deleted = false)
            refreshPartnersNamingUser(userId, storedPartnerId, cleaned.firstNotNullOfOrNull { it.partnerId }, now)
        }
        return cleaned.toOwnTagResponses()
    }

    /**
     * A partner change of [userId] flips the mutual link of an old or new partner who names [userId]:
     * their row shows or hides the partner for everyone else, so it is bumped and sent again.
     */
    private fun refreshPartnersNamingUser(userId: ObjectId, oldPartnerId: ObjectId?, newPartnerId: ObjectId?, now: Instant) {
        if (oldPartnerId == newPartnerId) return
        listOfNotNull(oldPartnerId, newPartnerId).forEach { partnerId ->
            val partner = userLookupService.findById(partnerId) ?: return@forEach
            if (partner.tags.none { it.partnerId == userId }) return@forEach
            userLookupService.touchUpdatedAt(partnerId, now)
            notificationService.notifyUserUpdate(partner.copy(updatedAt = now), deleted = false)
        }
    }

    /**
     * Unfriend or block between [userA] and [userB]: removes the partner link pointing at the other
     * user on both sides. A changed user goes out as a user update, so the partner disappears from
     * every row, and a later re-friend does not bring the link back.
     */
    fun breakPartnerLink(userA: ObjectId, userB: ObjectId) {
        val now = Clock.System.now()
        listOf(userA to userB, userB to userA).forEach { (owner, partner) -> clearPartnerAndNotify(owner, partner, now) }
    }

    /** Account deletion of [userId]: every partner link pointing at them is removed. */
    fun removePartnerLinksTo(userId: ObjectId) {
        val now = Clock.System.now()
        userLookupService.findWithPartner(userId).forEach { owner -> clearPartnerAndNotify(owner.id, userId, now) }
    }

    private fun clearPartnerAndNotify(ownerId: ObjectId, partnerId: ObjectId, now: Instant) {
        if (!userLookupService.clearPartner(ownerId, partnerId, now)) return
        userLookupService.findById(ownerId)?.let { notificationService.notifyUserUpdate(it, deleted = false) }
    }

    /** One user's tags for the user popup: only what the owner shows to [viewerId] (ProfileAccessService.visibleTags). */
    fun getUserTags(viewerId: ObjectId, userId: ObjectId): UserTagsResponse {
        val owner = userLookupService.findById(userId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "User not found")

        return UserTagsResponse(
            userId = owner.id.toHexString(),
            tags = profileAccessService.visibleTags(viewerId, owner),
        )
    }

    /**
     * Search filters by group: group id -> every live id that matches a filter of that group (the
     * filter itself and everything below it). Filters of different groups combine with AND, the ids
     * of one group with OR (see [matchesSearch]). Unknown and deleted ids drop out.
     */
    fun searchFilterGroups(ids: Set<String>): Map<String, Set<String>> {
        val catalog = tagLookupService.loadCatalog()
        val result = HashMap<String, MutableSet<String>>()
        ids.forEach { id ->
            val group = catalog.groupOf(id) ?: return@forEach
            result.getOrPut(group.id) { mutableSetOf() } += catalog.subtreeIds(setOf(id))
        }
        return result
    }

    /**
     * The friend search rule on a user's [visibleTags] (already filtered for the requester, see
     * ProfileAccessService.visibleTags): they match when they cover every filter group, or when ONE
     * looking-for entry does (the entry tag plus its linked tags). "Skifahren AND Autos" finds
     * somebody with both tags and a "Sportpartner · Skifahren, Autos" entry, not a skier with an
     * unrelated "Neue Freunde · Autos" entry.
     *
     * Gender is who somebody is, never who they look for: only the user's own gender tag covers a
     * gender filter. "Date AND Weiblich" finds a woman with a "Date" entry, not a man with "Date · Weiblich".
     *
     * A group hidden from the requester is not in [visibleTags], so it never matches.
     */
    fun matchesSearch(visibleTags: List<UserTagResponse>, filterGroups: Map<String, Set<String>>, catalog: TagCatalog): Boolean {
        val (genderFilters, otherFilters) = filterGroups.entries
            .partition { (groupId, _) -> catalog[groupId]?.group?.kind == TagGroupKind.GENDER }

        fun ownTagIn(ids: Set<String>) = visibleTags.any { it.tagId in ids }
        if (!genderFilters.all { (_, ids) -> ownTagIn(ids) }) return false
        if (otherFilters.all { (_, ids) -> ownTagIn(ids) }) return true

        return visibleTags.any { entry ->
            catalog.groupOf(entry.tagId)?.group?.kind == TagGroupKind.LOOKING_FOR &&
                otherFilters.all { (_, ids) -> entry.tagId in ids || entry.linkedTagIds.any { it in ids } }
        }
    }

    /** [ids] that are live catalog entries, plus every entry below them (see [TagCatalog.subtreeIds]). */
    fun expandToSubtrees(ids: Set<String>): Set<String> = tagLookupService.loadCatalog().subtreeIds(ids)

    /**
     * Checks an event's type and event tags against the live catalog: [categoryId] a group with
     * forEvents; every tag a tag of a profile group with forEvents, or such a group itself (matches
     * everything below it). Never relationship, looking for or gender. Tags are optional.
     * Called before anything of the event is written.
     */
    fun requireValidEventTags(categoryId: String, tagIds: List<String>) {
        require(tagIds.size <= MAX_EVENT_TAGS) { "Too many event tags" }

        val catalog = tagLookupService.loadCatalog()
        val category = catalog[categoryId]
        require(category != null && category.isGroup && category.group?.forEvents == true) { "Invalid event category" }

        val tagsOk = tagIds.all { id ->
            val entry = catalog[id]
            val group = if (entry != null && entry.isGroup) entry.takeIf { it.group?.forProfile == true } else catalog.profileGroupOf(id)
            group?.group?.forEvents == true
        }
        if (!tagsOk) throw ResponseStatusException(HttpStatus.CONFLICT, "Catalog outdated")
    }

    /** Rules of a group entry (seed and admin always set them). */
    private val Tag.rules: TagGroupRules get() = group ?: TagGroupRules()

    private fun catalogOutdated() = ResponseStatusException(HttpStatus.CONFLICT, "Catalog outdated")

    /** Throws 400 "Invalid tag group" unless every id is a live group (keys of the tagVisibility setting). */
    fun requireTagGroups(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val groupIds = tagLookupService.loadCatalog().groups.map { it.id }.toSet()
        require(groupIds.containsAll(ids)) { "Invalid tag group" }
    }

    /**
     * Trimmed names, a blank optional one = null. Throws 400 on a missing English name, a name that is
     * too long or spans lines, and an Austrian name without a German one. Also used by the admin page.
     */
    fun cleanNames(names: TagNames): TagNames {
        val nameEn = cleanName(names.nameEn) ?: throw IllegalArgumentException("Name required")
        val nameDe = cleanName(names.nameDe)
        val nameDeAt = cleanName(names.nameDeAt)
        require(nameDeAt == null || nameDe != null) { "Austrian name needs a German name" }
        return TagNames(nameEn = nameEn, nameDe = nameDe, nameIt = cleanName(names.nameIt), nameDeAt = nameDeAt)
    }

    private fun cleanName(name: String?): String? {
        val trimmed = name?.trim()?.ifEmpty { null } ?: return null
        require(trimmed.length <= MAX_NAME_LENGTH) { "Name too long" }
        require('\n' !in trimmed && '\r' !in trimmed) { "Name must be one line" }
        return trimmed
    }

    private fun Tag.names(): List<String> = listOfNotNull(nameEn, nameDe, nameIt, nameDeAt)

    private fun TagNames.all(): List<String> = listOfNotNull(nameEn, nameDe, nameIt, nameDeAt)

    companion object {
        const val MAX_NAME_LENGTH = 40
        /** Ids of seed and admin entries: an English slug ("motorcycling"). */
        val SLUG = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
        const val MAX_SLUG_LENGTH = 40
        /** Tags a user may create in the app within 24 hours; admins have no limit. */
        const val MAX_CREATED_PER_DAY = 30
        const val MAX_TAGS_PER_USER = 120
        const val MAX_FAVOURITES = 10
        const val MAX_NOTE_LENGTH = 200
        const val MAX_LINKED_TAGS = 5
        const val LOOKING_FOR_DAYS = 30
        const val MAX_EVENT_TAGS = 10
        /** Most tag filters one `/users/availableusers` call may send. */
        const val MAX_SEARCH_FILTERS = 20
    }
}
