package com.lerchenflo.schneaggchatv3server.tags

import com.lerchenflo.schneaggchatv3server.tags.model.Tag
import com.lerchenflo.schneaggchatv3server.tags.model.TagGroupRules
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
 * Inserts the starter catalog from `seed/tags.json` (groups with their rules, and their tags).
 *
 * Runs on every startup and inserts only the ids missing from the collection, tombstones included:
 * an entry an admin renamed, moved, merged or deleted stays that way. The entries are attributed to
 * the first admin, or the testaccount when there is none yet, so [Tag.createdBy] is always set.
 * No socket message: clients pull the catalog at app start.
 */
@Service
class TagSeedService(
    private val tagLookupService: TagLookupService,
    private val userLookupService: UserLookupService,
    private val userService: UserService,
    private val versionCounterService: VersionCounterService,
) {

    internal data class TagSeed(
        val id: String = "",
        val parentId: String? = null,
        val nameEn: String = "",
        val nameDe: String? = null,
        val nameIt: String? = null,
        val nameDeAt: String? = null,
        /** Groups only; missing fields take the [TagGroupRules] defaults. */
        val group: TagGroupRules? = null,
    )

    fun seedMissingEntries() {
        val resource = ClassPathResource(SEED_FILE)
        if (!resource.exists()) {
            AppLogger.warn("Tag seed file not found, skipping tag seeding", tag = "seed_tag_file_missing")
            return
        }

        val seeds = try {
            Json.mapper.readValue(resource.inputStream, object : TypeReference<List<TagSeed>>() {})
        } catch (e: Exception) {
            AppLogger.error("Could not parse tag seed file: ${e.message}", tag = "seed_tag_parse_failed")
            return
        }

        val existing = tagLookupService.findAllIdsWithDeleted()
        val missing = seeds.filter { it.id !in existing }.distinctBy { it.id }
        if (missing.isEmpty()) return

        // A parent must be a live entry: already stored and not deleted, or a valid seed of this run
        val seedsById = seeds.associateBy { it.id }
        val validSeedIds = missing.filter { it.isValidShape() }.map { it.id }.toSet()
        val valid = missing.filter { seed ->
            val parentOk = seed.parentId == null || existing[seed.parentId] == false || seed.parentId in validSeedIds
            (seed.isValidShape() && parentOk && seed.isFlatInFixedGroup(seedsById)).also { ok ->
                if (!ok) AppLogger.warn("Skipping invalid tag seed '${seed.id}'", tag = "seed_tag_invalid_entry")
            }
        }
        if (valid.isEmpty()) return

        val creator = userLookupService.findFirstAdmin() ?: userService.ensureTestaccount()
        val now = Clock.System.now()

        versionCounterService.withVersions(SyncCollection.TAGS, valid.size) { versions ->
            tagLookupService.insertAll(valid.mapIndexed { index, seed ->
                Tag(
                    id = seed.id,
                    parentId = seed.parentId,
                    nameEn = seed.nameEn.trim(),
                    nameDe = seed.nameDe?.trim()?.ifEmpty { null },
                    nameIt = seed.nameIt?.trim()?.ifEmpty { null },
                    nameDeAt = seed.nameDeAt?.trim()?.ifEmpty { null },
                    group = seed.group,
                    version = versions.first + index,
                    createdBy = creator.id,
                    createdAt = now,
                    updatedAt = now,
                )
            })
        }

        AppLogger.info("Seeded ${valid.size} tag catalog entries")
    }

    /**
     * Slug id, English name within the limit, Austrian name only next to a German one. A group
     * carries allowed rules, a tag carries none.
     */
    private fun TagSeed.isValidShape(): Boolean {
        val namesOk = nameEn.isNotBlank() && nameEn.trim().length <= TagService.MAX_NAME_LENGTH &&
            listOfNotNull(nameDe, nameIt, nameDeAt).all { it.trim().length <= TagService.MAX_NAME_LENGTH } &&
            (nameDeAt.isNullOrBlank() || !nameDe.isNullOrBlank())
        val rulesOk = if (parentId == null) group != null && group.problem() == null else group == null
        return SLUG.matches(id) && parentId != id && namesOk && rulesOk
    }

    /** Below a fixed group (relationship, looking for, gender) only directly: no sub-tags there. */
    private fun TagSeed.isFlatInFixedGroup(seedsById: Map<String, TagSeed>): Boolean {
        val parent = seedsById[parentId ?: return true] ?: return true
        val root = generateSequence(parent) { seedsById[it.parentId ?: return@generateSequence null] }
            .take(MAX_DEPTH).last()
        return root.group?.kind?.fixed != true || parent === root
    }

    private companion object {
        const val SEED_FILE = "seed/tags.json"
        val SLUG = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
        const val MAX_DEPTH = 20
    }
}
