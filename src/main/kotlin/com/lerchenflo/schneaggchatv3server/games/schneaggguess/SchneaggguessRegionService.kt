package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.Json
import com.lerchenflo.schneaggchatv3server.util.MultiPolygonCoordinates
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Service
import java.security.MessageDigest

/** The fixed regions of Schneaggguess. A new region needs a new seed file, so they never change while running. */
@Service
class SchneaggguessRegionService {

    private data class RegionSeed(val regions: List<SchneaggguessRegion>)

    private data class SettlementSeed(val settlements: Map<String, MultiPolygonCoordinates>)

    private val seedBytes: ByteArray = ClassPathResource(SEED_FILE).inputStream.use { it.readBytes() }

    val regions: List<SchneaggguessRegion> = try {
        Json.mapper.readValue(seedBytes, RegionSeed::class.java).regions
    } catch (e: Exception) {
        AppLogger.error("Could not parse the Schneaggguess regions: ${e.message}", tag = "seed_schneaggguess_parse_failed")
        emptyList()
    }

    private val regionsById: Map<String, SchneaggguessRegion> = regions.associateBy { it.id }

    private val settlementsByRegionId: Map<String, MultiPolygonCoordinates> = try {
        ClassPathResource(SETTLEMENTS_FILE).inputStream.use { Json.mapper.readValue(it, SettlementSeed::class.java).settlements }
    } catch (e: Exception) {
        AppLogger.error("Could not parse the Schneaggguess settlements: ${e.message}", tag = "seed_schneaggguess_parse_failed")
        emptyMap()
    }

    fun find(regionId: String): SchneaggguessRegion? = regionsById[regionId]

    /** Outlines of the towns and villages of [region] or of the closest region around it that has them, else null. */
    fun settlementsOf(region: SchneaggguessRegion): MultiPolygonCoordinates? =
        generateSequence(region) { it.parentId?.let(::find) }.firstNotNullOfOrNull { settlementsByRegionId[it.id] }

    /** Changes when the seed file changes and when a region gets listed or drops out of the list. */
    fun versionOf(listedRegionIds: Collection<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(seedBytes)
        digest.update(listedRegionIds.sorted().joinToString(",").toByteArray())
        return digest.digest().toHexString().take(VERSION_LENGTH)
    }

    private companion object {
        const val SEED_FILE = "seed/schneaggguess_regions.json"
        const val SETTLEMENTS_FILE = "seed/schneaggguess_settlements.json"
        const val VERSION_LENGTH = 16
    }
}
