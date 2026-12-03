package com.lerchenflo.schneaggchatv3server.tags

import com.lerchenflo.schneaggchatv3server.tags.model.Tag
import com.lerchenflo.schneaggchatv3server.tags.model.TagCreateRequest
import com.lerchenflo.schneaggchatv3server.tags.model.TagResponse
import com.lerchenflo.schneaggchatv3server.tags.model.TagSyncResponse
import com.lerchenflo.schneaggchatv3server.tags.model.UserTagsResponse
import com.lerchenflo.schneaggchatv3server.tags.model.UserTag
import com.lerchenflo.schneaggchatv3server.tags.model.isCategory
import com.lerchenflo.schneaggchatv3server.tags.model.forEvents
import com.lerchenflo.schneaggchatv3server.tags.model.forProfile
import com.lerchenflo.schneaggchatv3server.tags.model.toDeletedTagResponse
import com.lerchenflo.schneaggchatv3server.tags.model.toTagResponse
import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
import com.lerchenflo.schneaggchatv3server.user.ProfileAccessService
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.util.SyncCollection
import com.lerchenflo.schneaggchatv3server.util.VersionCounterService
import org.bson.types.ObjectId
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

@Service
class TagService(
    private val tagLookupService: TagLookupService,
    private val versionCounterService: VersionCounterService,
    private val notificationService: NotificationService,
    private val userLookupService: UserLookupService,
    private val profileAccessService: ProfileAccessService,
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
     * A user adds a tag to the catalog below a tag category; everyone can use it at once.
     * A tag with one of the given names already in the catalog (case-insensitive, any of its four
     * names) is returned instead, nothing is created. Users never create categories.
     */
    fun createTag(creatorId: ObjectId, request: TagCreateRequest): TagResponse {
        val nameEn = cleanName(request.nameEn) ?: throw IllegalArgumentException("Name required")
        val nameDe = cleanName(request.nameDe)
        val nameIt = cleanName(request.nameIt)
        val nameDeAt = cleanName(request.nameDeAt)
        require(nameDeAt == null || nameDe != null) { "Austrian name needs a German name" }

        val parent = tagLookupService.findById(request.parentId)
        require(parent != null && !parent.deleted && parent.isCategory && parent.forProfile == true) { "Invalid category" }

        val requestedNames = listOfNotNull(nameEn, nameDe, nameIt, nameDeAt)
        tagLookupService.findAllLive()
            .firstOrNull { existing ->
                !existing.isCategory && existing.names().any { name -> requestedNames.any { it.equals(name, ignoreCase = true) } }
            }
            ?.let { return it.toTagResponse() }

        val now = Clock.System.now()
        val createdToday = tagLookupService.countCreatedBy(creatorId, (now - 1.days).epochSeconds)
        if (createdToday >= MAX_CREATED_PER_DAY) {
            throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many new tags today")
        }

        val created = versionCounterService.withVersion(SyncCollection.TAGS) { version ->
            tagLookupService.insert(
                Tag(
                    id = ObjectId.get().toHexString(),
                    parentId = parent.id,
                    nameEn = nameEn,
                    nameDe = nameDe,
                    nameIt = nameIt,
                    nameDeAt = nameDeAt,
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
     * Replaces [userId]'s tags with [tags] (the client sends its full list, in its order).
     * Only tags of tag categories, never categories. A note over [MAX_NOTE_LENGTH] passes only
     * when it is unchanged from the stored one (a note an admin merge joined): the user only has to
     * shorten it when they edit that note. A real change bumps `updatedAt` and goes out as `userchange`.
     */
    fun setUserTags(userId: ObjectId, tags: List<UserTag>): List<UserTag> {
        require(tags.size <= MAX_TAGS_PER_USER) { "Too many tags" }
        require(tags.map { it.tagId }.distinct().size == tags.size) { "Duplicate tag" }
        require(tags.count { it.favourite } <= MAX_FAVOURITES) { "Too many favourites" }

        val catalog = tagLookupService.findAllLive().associateBy { it.id }
        if (!tags.all { catalog.isUserTag(it.tagId) }) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Catalog outdated")
        }

        val user = userLookupService.findById(userId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "User not found")
        val storedNotes = user.tags.associate { it.tagId to it.note }

        val cleaned = tags.map { tag ->
            val note = tag.note?.trim()?.ifEmpty { null }
            require(note == null || note.length <= MAX_NOTE_LENGTH || note == storedNotes[tag.tagId]) { "Note too long" }
            tag.copy(note = note)
        }

        if (cleaned == user.tags) return cleaned

        val updated = user.copy(tags = cleaned, updatedAt = Clock.System.now())
        userLookupService.save(updated)
        // Own devices and everyone with a friendship row; the rest sees it on the next popup / search
        notificationService.notifyUserUpdate(updated, deleted = false)
        return cleaned
    }

    /** One user's tags for the user popup, empty when the owner's tagVisibility hides them from [viewerId]. */
    fun getUserTags(viewerId: ObjectId, userId: ObjectId): UserTagsResponse {
        val owner = userLookupService.findById(userId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "User not found")

        return UserTagsResponse(
            userId = owner.id.toHexString(),
            tags = if (profileAccessService.canSeeTags(viewerId, owner)) owner.tags else emptyList(),
        )
    }

    /**
     * [ids] that are live catalog entries, plus every entry below them (any depth): a category or
     * a tag with sub-tags matches everything below it. Unknown and deleted ids drop out.
     */
    fun expandToSubtrees(ids: Set<String>): Set<String> = tagLookupService.findAllLive().subtreeIds(ids)

    private fun List<Tag>.subtreeIds(rootIds: Set<String>): Set<String> {
        val children = groupBy { it.parentId }
        val result = mutableSetOf<String>()
        val queue = ArrayDeque(filter { it.id in rootIds }.map { it.id })
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (result.add(id)) children[id]?.forEach { queue.add(it.id) }
        }
        return result
    }

    /**
     * Checks an event's type and event tags against the live catalog: [categoryId] a category with
     * forEvents, every tag a tag of a tag category or a category with forProfile. Tags are
     * optional. Called before anything of the event is written.
     */
    fun requireValidEventTags(categoryId: String, tagIds: List<String>) {
        require(tagIds.size <= MAX_EVENT_TAGS) { "Too many event tags" }

        val catalog = tagLookupService.findAllLive().associateBy { it.id }
        val category = catalog[categoryId]
        require(category != null && category.isCategory && category.forEvents == true) { "Invalid event category" }

        val tagsOk = tagIds.all { id ->
            val entry = catalog[id]
            if (entry != null && entry.isCategory) entry.forProfile == true else catalog.isUserTag(id)
        }
        if (!tagsOk) throw ResponseStatusException(HttpStatus.CONFLICT, "Catalog outdated")
    }

    /** A live tag (not a category) whose root category is offered for tags. */
    private fun Map<String, Tag>.isUserTag(id: String): Boolean {
        var entry = this[id] ?: return false
        if (entry.isCategory) return false
        // Walk up to the category; the depth bound only guards against a broken parent chain
        repeat(MAX_DEPTH) {
            entry = this[entry.parentId ?: return entry.forProfile == true] ?: return false
            if (entry.isCategory) return entry.forProfile == true
        }
        return false
    }

    /** Trimmed name, null when blank. Throws on a name that is too long or spans lines. Also used by the admin page. */
    fun cleanName(name: String?): String? {
        val trimmed = name?.trim()?.ifEmpty { null } ?: return null
        require(trimmed.length <= MAX_NAME_LENGTH) { "Name too long" }
        require('\n' !in trimmed && '\r' !in trimmed) { "Name must be one line" }
        return trimmed
    }

    private fun Tag.names(): List<String> = listOfNotNull(nameEn, nameDe, nameIt, nameDeAt)

    companion object {
        const val MAX_NAME_LENGTH = 40
        const val MAX_CREATED_PER_DAY = 20
        const val MAX_TAGS_PER_USER = 120
        const val MAX_FAVOURITES = 10
        const val MAX_NOTE_LENGTH = 200
        private const val MAX_DEPTH = 20
        const val MAX_EVENT_TAGS = 10
        /** Most tag filters one `/users/availableusers` call may send. */
        const val MAX_SEARCH_FILTERS = 20
    }
}
