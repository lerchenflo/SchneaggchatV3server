package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegionsResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.toResponse
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import org.springframework.stereotype.Service

@Service
class SchneaggguessService(
    private val regionService: SchneaggguessRegionService,
    private val photoRepository: SchneaggguessPhotoRepository,
) {

    /** [knownVersion]: the version the app has cached; when it is still current, the regions are left out. */
    fun regions(knownVersion: String?): SchneaggguessRegionsResponse {
        val listed = listedRegions()
        val version = regionService.versionOf(listed.map { it.id })
        return SchneaggguessRegionsResponse(
            version = version,
            regions = if (knownVersion == version) null else listed.map { it.toResponse() },
        )
    }

    /** Only regions with enough photos for variety (S7), so the app never offers a region without a game. */
    fun listedRegions(): List<SchneaggguessRegion> =
        regionService.regions.filter { photoRepository.countByRegionId(it.id) >= MIN_LISTED_POOL_SIZE }

    private companion object {
        const val MIN_LISTED_POOL_SIZE = 100
    }
}
