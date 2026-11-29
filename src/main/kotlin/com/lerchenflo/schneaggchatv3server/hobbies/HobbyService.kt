package com.lerchenflo.schneaggchatv3server.hobbies

import com.lerchenflo.schneaggchatv3server.hobbies.model.HobbySyncResponse
import com.lerchenflo.schneaggchatv3server.hobbies.model.toDeletedHobbyResponse
import com.lerchenflo.schneaggchatv3server.hobbies.model.toHobbyResponse
import com.lerchenflo.schneaggchatv3server.util.SyncCollection
import com.lerchenflo.schneaggchatv3server.util.VersionCounterService
import org.springframework.stereotype.Service

@Service
class HobbyService(
    private val hobbyLookupService: HobbyLookupService,
    private val versionCounterService: VersionCounterService,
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
}
