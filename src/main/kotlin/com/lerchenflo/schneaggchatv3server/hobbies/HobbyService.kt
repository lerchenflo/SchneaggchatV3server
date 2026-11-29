package com.lerchenflo.schneaggchatv3server.hobbies

import com.lerchenflo.schneaggchatv3server.hobbies.model.Hobby
import com.lerchenflo.schneaggchatv3server.hobbies.model.HobbyCreateRequest
import com.lerchenflo.schneaggchatv3server.hobbies.model.HobbyResponse
import com.lerchenflo.schneaggchatv3server.hobbies.model.HobbySyncResponse
import com.lerchenflo.schneaggchatv3server.hobbies.model.UserHobbiesResponse
import com.lerchenflo.schneaggchatv3server.hobbies.model.UserHobby
import com.lerchenflo.schneaggchatv3server.hobbies.model.isCategory
import com.lerchenflo.schneaggchatv3server.hobbies.model.toDeletedHobbyResponse
import com.lerchenflo.schneaggchatv3server.hobbies.model.toHobbyResponse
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
class HobbyService(
    private val hobbyLookupService: HobbyLookupService,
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
     * A first sync ([since] 0) leaves the tombstones out. Once the last page is out, [HobbySyncResponse.newVersion]
     * is the watermark itself, so those left-out tombstones never come back on the next sync.
     */
    fun catalogSync(since: Long, pageSize: Int): HobbySyncResponse {
        val watermark = versionCounterService.safeWatermark(SyncCollection.HOBBIES)
        // A client ahead of the server (database reset) would never get anything again: full resync
        val from = if (since > watermark) 0L else since

        val fetched = hobbyLookupService.findChangedSince(
            since = from,
            watermark = watermark,
            limit = pageSize + 1,
            includeDeleted = from > 0,
        )
        val page = fetched.take(pageSize)
        val moreEntries = fetched.size > pageSize

        val (deleted, live) = page.partition { it.deleted }

        return HobbySyncResponse(
            updatedEntries = live.map { it.toHobbyResponse() },
            deletedEntries = deleted.map { it.toDeletedHobbyResponse() },
            newVersion = if (moreEntries) page.last().version else watermark,
            moreEntries = moreEntries,
        )
    }

    /**
     * A user adds a hobby to the catalog below a hobby category; everyone can use it at once.
     * A hobby with one of the given names already in the catalog (case-insensitive, any of its four
     * names) is returned instead, nothing is created. Users never create categories.
     */
    fun createHobby(creatorId: ObjectId, request: HobbyCreateRequest): HobbyResponse {
        val nameEn = cleanName(request.nameEn) ?: throw IllegalArgumentException("Name required")
        val nameDe = cleanName(request.nameDe)
        val nameIt = cleanName(request.nameIt)
        val nameDeAt = cleanName(request.nameDeAt)
        require(nameDeAt == null || nameDe != null) { "Austrian name needs a German name" }

        val parent = hobbyLookupService.findById(request.parentId)
        require(parent != null && !parent.deleted && parent.isCategory && parent.forHobbies == true) { "Invalid category" }

        val requestedNames = listOfNotNull(nameEn, nameDe, nameIt, nameDeAt)
        hobbyLookupService.findAllLive()
            .firstOrNull { existing ->
                !existing.isCategory && existing.names().any { name -> requestedNames.any { it.equals(name, ignoreCase = true) } }
            }
            ?.let { return it.toHobbyResponse() }

        val now = Clock.System.now()
        val createdToday = hobbyLookupService.countCreatedBy(creatorId, (now - 1.days).epochSeconds)
        if (createdToday >= MAX_CREATED_PER_DAY) {
            throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many new hobbies today")
        }

        val created = versionCounterService.withVersion(SyncCollection.HOBBIES) { version ->
            hobbyLookupService.insert(
                Hobby(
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

        notificationService.notifyHobbyCatalogChange(created.version)
        return created.toHobbyResponse()
    }

    /**
     * Replaces [userId]'s hobbies with [hobbies] (the client sends its full list, in its order).
     * Only hobbies of hobby categories, never categories. A note over [MAX_NOTE_LENGTH] passes only
     * when it is unchanged from the stored one (a note an admin merge joined): the user only has to
     * shorten it when they edit that note. A real change bumps `updatedAt` and goes out as `userchange`.
     */
    fun setUserHobbies(userId: ObjectId, hobbies: List<UserHobby>): List<UserHobby> {
        require(hobbies.size <= MAX_HOBBIES_PER_USER) { "Too many hobbies" }
        require(hobbies.map { it.hobbyId }.distinct().size == hobbies.size) { "Duplicate hobby" }
        require(hobbies.count { it.favourite } <= MAX_FAVOURITES) { "Too many favourites" }

        val catalog = hobbyLookupService.findAllLive().associateBy { it.id }
        if (!hobbies.all { catalog.isUserHobby(it.hobbyId) }) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Catalog outdated")
        }

        val user = userLookupService.findById(userId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "User not found")
        val storedNotes = user.hobbies.associate { it.hobbyId to it.note }

        val cleaned = hobbies.map { hobby ->
            val note = hobby.note?.trim()?.ifEmpty { null }
            require(note == null || note.length <= MAX_NOTE_LENGTH || note == storedNotes[hobby.hobbyId]) { "Note too long" }
            hobby.copy(note = note)
        }

        if (cleaned == user.hobbies) return cleaned

        val updated = user.copy(hobbies = cleaned, updatedAt = Clock.System.now())
        userLookupService.save(updated)
        // Own devices and everyone with a friendship row; the rest sees it on the next popup / search
        notificationService.notifyUserUpdate(updated, deleted = false)
        return cleaned
    }

    /** One user's hobbies for the user popup, empty when the owner's hobbyVisibility hides them from [viewerId]. */
    fun getUserHobbies(viewerId: ObjectId, userId: ObjectId): UserHobbiesResponse {
        val owner = userLookupService.findById(userId)
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "User not found")

        return UserHobbiesResponse(
            userId = owner.id.toHexString(),
            hobbies = if (profileAccessService.canSeeHobbies(viewerId, owner)) owner.hobbies else emptyList(),
        )
    }

    /**
     * [ids] that are live catalog entries, plus every entry below them (any depth): a category or
     * a hobby with sub-hobbies matches everything below it. Unknown and deleted ids drop out.
     */
    fun expandToSubtrees(ids: Set<String>): Set<String> = hobbyLookupService.findAllLive().subtreeIds(ids)

    private fun List<Hobby>.subtreeIds(rootIds: Set<String>): Set<String> {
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
     * Checks an event's type and hobby tags against the live catalog: [categoryId] a category with
     * forEvents, every tag a hobby of a hobby category or a category with forHobbies. Tags are
     * optional. Called before anything of the event is written.
     */
    fun requireValidEventTags(categoryId: String, hobbyIds: List<String>) {
        require(hobbyIds.size <= MAX_EVENT_TAGS) { "Too many hobby tags" }

        val catalog = hobbyLookupService.findAllLive().associateBy { it.id }
        val category = catalog[categoryId]
        require(category != null && category.isCategory && category.forEvents == true) { "Invalid event category" }

        val tagsOk = hobbyIds.all { id ->
            val entry = catalog[id]
            if (entry != null && entry.isCategory) entry.forHobbies == true else catalog.isUserHobby(id)
        }
        if (!tagsOk) throw ResponseStatusException(HttpStatus.CONFLICT, "Catalog outdated")
    }

    /** A live hobby (not a category) whose root category is offered for hobbies. */
    private fun Map<String, Hobby>.isUserHobby(id: String): Boolean {
        var entry = this[id] ?: return false
        if (entry.isCategory) return false
        // Walk up to the category; the depth bound only guards against a broken parent chain
        repeat(MAX_DEPTH) {
            entry = this[entry.parentId ?: return entry.forHobbies == true] ?: return false
            if (entry.isCategory) return entry.forHobbies == true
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

    private fun Hobby.names(): List<String> = listOfNotNull(nameEn, nameDe, nameIt, nameDeAt)

    companion object {
        const val MAX_NAME_LENGTH = 40
        const val MAX_CREATED_PER_DAY = 20
        const val MAX_HOBBIES_PER_USER = 120
        const val MAX_FAVOURITES = 10
        const val MAX_NOTE_LENGTH = 200
        private const val MAX_DEPTH = 20
        const val MAX_EVENT_TAGS = 10
        /** Most hobby filters one `/users/availableusers` call may send. */
        const val MAX_SEARCH_FILTERS = 20
    }
}
