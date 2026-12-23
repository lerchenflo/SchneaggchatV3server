package com.lerchenflo.schneaggchatv3server.games.live.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoPicker
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoPicker.PickedPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoUpdates
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessSeen
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import org.bson.types.ObjectId
import org.springframework.dao.DataAccessException
import org.springframework.stereotype.Component
import kotlin.time.Clock

@Component
class GuessPhotoPool(
    private val photoRepository: SchneaggguessPhotoRepository,
    private val photoPicker: SchneaggguessPhotoPicker,
    private val photoUpdates: SchneaggguessPhotoUpdates,
) : GuessPhotos {

    override fun pick(region: SchneaggguessRegion, playerIds: List<ObjectId>, count: Int): List<PickedPhoto>? {
        val pool = photoRepository.findByRegionId(region.id)
        val players = playerIds.toSet()
        // A photo one of them has seen lately counts as seen for all
        fun pick(count: Int) = Clock.System.now().let { now ->
            photoPicker.pick(
                pool = pool,
                now = now,
                usedLatelyBefore = now - SchneaggguessSeen.MEMORY,
                lastUsed = { photo -> photo.seenBy.filter { it.userId in players }.maxOfOrNull { it.at } },
                count = count,
            )
        }
        return (pick(count) ?: pick(SchneaggguessPhotoPicker.ROUNDS))?.shuffled()
    }

    override fun markSeen(photo: PickedPhoto, playerIds: List<ObjectId>) = try {
        photoUpdates.markSeenByAll(listOf(photo.photo.id), playerIds, Clock.System.now())
    } catch (e: DataAccessException) {
        // The match goes on: at worst somebody gets the photo again
        AppLogger.warn("Could not mark a live photo as seen", tag = "live_mark_seen_failed", error = e)
    }
}
