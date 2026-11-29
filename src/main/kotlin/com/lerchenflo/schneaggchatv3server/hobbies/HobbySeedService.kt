package com.lerchenflo.schneaggchatv3server.hobbies

import com.lerchenflo.schneaggchatv3server.hobbies.model.Hobby
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.UserService
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.Json
import com.lerchenflo.schneaggchatv3server.util.SyncCollection
import com.lerchenflo.schneaggchatv3server.util.VersionCounterService
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Service
import tools.jackson.core.type.TypeReference
import kotlin.time.Clock

/**
 * Inserts the starter catalog from `seed/hobbies.json` (categories = event types, and their hobbies).
 *
 * Runs on every startup and inserts only the ids missing from the collection, tombstones included:
 * an entry an admin renamed, moved, merged or deleted stays that way. The entries are attributed to
 * the first admin, or the testaccount when there is none yet, so [Hobby.createdBy] is always set.
 * No socket message: clients pull the catalog at app start.
 */
@Service
class HobbySeedService(
    private val hobbyLookupService: HobbyLookupService,
    private val userLookupService: UserLookupService,
    private val userService: UserService,
    private val versionCounterService: VersionCounterService,
) {

    internal data class HobbySeed(
        val id: String = "",
        val parentId: String? = null,
        val nameEn: String = "",
        val nameDe: String? = null,
        val nameIt: String? = null,
        val nameDeAt: String? = null,
        val forHobbies: Boolean? = null,
        val forEvents: Boolean? = null,
    )

    fun seedMissingEntries() {
        val resource = ClassPathResource(SEED_FILE)
        if (!resource.exists()) {
            AppLogger.warn("Hobby seed file not found, skipping hobby seeding", tag = "seed_hobby_file_missing")
            return
        }

        val seeds = try {
            Json.mapper.readValue(resource.inputStream, object : TypeReference<List<HobbySeed>>() {})
        } catch (e: Exception) {
            AppLogger.error("Could not parse hobby seed file: ${e.message}", tag = "seed_hobby_parse_failed")
            return
        }

        val existing = hobbyLookupService.findAllIdsWithDeleted()
        val missing = seeds.filter { it.id !in existing }.distinctBy { it.id }
        if (missing.isEmpty()) return

        // A parent must be a live entry: already stored and not deleted, or a valid seed of this run
        val validSeedIds = missing.filter { it.isValidShape() }.map { it.id }.toSet()
        val valid = missing.filter { seed ->
            val parentOk = seed.parentId == null || existing[seed.parentId] == false || seed.parentId in validSeedIds
            (seed.isValidShape() && parentOk).also { ok ->
                if (!ok) AppLogger.warn("Skipping invalid hobby seed '${seed.id}'", tag = "seed_hobby_invalid_entry")
            }
        }
        if (valid.isEmpty()) return

        val creator = userLookupService.findFirstAdmin() ?: userService.ensureTestaccount()
        val now = Clock.System.now()

        versionCounterService.withVersions(SyncCollection.HOBBIES, valid.size) { versions ->
            hobbyLookupService.insertAll(valid.mapIndexed { index, seed ->
                Hobby(
                    id = seed.id,
                    parentId = seed.parentId,
                    nameEn = seed.nameEn.trim(),
                    nameDe = seed.nameDe?.trim()?.ifEmpty { null },
                    nameIt = seed.nameIt?.trim()?.ifEmpty { null },
                    nameDeAt = seed.nameDeAt?.trim()?.ifEmpty { null },
                    forHobbies = seed.forHobbies,
                    forEvents = seed.forEvents,
                    version = versions.first + index,
                    createdBy = creator.id,
                    createdAt = now,
                    updatedAt = now,
                )
            })
        }

        AppLogger.info("Seeded ${valid.size} hobby catalog entries")
    }

    /**
     * Slug id, English name within the limit, Austrian name only next to a German one. A category
     * carries both flags (not both false), a hobby carries none.
     */
    private fun HobbySeed.isValidShape(): Boolean {
        val namesOk = nameEn.isNotBlank() && nameEn.trim().length <= MAX_NAME_LENGTH &&
            listOfNotNull(nameDe, nameIt, nameDeAt).all { it.trim().length <= MAX_NAME_LENGTH } &&
            (nameDeAt.isNullOrBlank() || !nameDe.isNullOrBlank())
        val flagsOk = if (parentId == null) {
            forHobbies != null && forEvents != null && (forHobbies || forEvents)
        } else {
            forHobbies == null && forEvents == null
        }
        return SLUG.matches(id) && parentId != id && namesOk && flagsOk
    }

    private companion object {
        const val SEED_FILE = "seed/hobbies.json"
        const val MAX_NAME_LENGTH = 40
        val SLUG = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    }
}
