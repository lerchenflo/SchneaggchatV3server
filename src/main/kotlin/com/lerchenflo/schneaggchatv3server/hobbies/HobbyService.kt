package com.lerchenflo.schneaggchatv3server.hobbies

import com.lerchenflo.schneaggchatv3server.hobbies.model.Hobby
import com.lerchenflo.schneaggchatv3server.hobbies.model.HobbyCreateRequest
import com.lerchenflo.schneaggchatv3server.hobbies.model.HobbyResponse
import com.lerchenflo.schneaggchatv3server.hobbies.model.HobbySyncResponse
import com.lerchenflo.schneaggchatv3server.hobbies.model.isCategory
import com.lerchenflo.schneaggchatv3server.hobbies.model.toDeletedHobbyResponse
import com.lerchenflo.schneaggchatv3server.hobbies.model.toHobbyResponse
import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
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

    /** Trimmed name, null when blank. Throws on a name that is too long or spans lines. */
    private fun cleanName(name: String?): String? {
        val trimmed = name?.trim()?.ifEmpty { null } ?: return null
        require(trimmed.length <= MAX_NAME_LENGTH) { "Name too long" }
        require('\n' !in trimmed && '\r' !in trimmed) { "Name must be one line" }
        return trimmed
    }

    private fun Hobby.names(): List<String> = listOfNotNull(nameEn, nameDe, nameIt, nameDeAt)

    companion object {
        const val MAX_NAME_LENGTH = 40
        const val MAX_CREATED_PER_DAY = 20
    }
}
