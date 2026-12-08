package com.lerchenflo.schneaggchatv3server.tags

import com.lerchenflo.schneaggchatv3server.tags.model.Tag
import com.lerchenflo.schneaggchatv3server.tags.model.TagGroupRules
import com.lerchenflo.schneaggchatv3server.tags.model.TagNames
import com.lerchenflo.schneaggchatv3server.tags.model.isGroup
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.UserService
import com.lerchenflo.schneaggchatv3server.user.usermodel.ProfileVisibility
import com.lerchenflo.schneaggchatv3server.user.usermodel.User
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.Json
import com.lerchenflo.schneaggchatv3server.util.SyncCollection
import com.lerchenflo.schneaggchatv3server.util.VersionCounterService
import org.bson.Document
import org.springframework.core.io.ClassPathResource
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.Update
import org.springframework.stereotype.Service
import tools.jackson.core.type.TypeReference
import kotlin.time.Clock

/**
 * Inserts the starter catalog from `seed/tags.json` (groups with their rules, and their tags).
 *
 * Runs on every startup and inserts only the ids missing from the collection, tombstones included:
 * an entry an admin renamed, moved, merged or deleted stays that way. Stored entries only get the
 * names they lack (a translation added to the seed later, see [withMissingNames]). Entries deeper than group ->
 * branch -> tag ([TagCatalog.MAX_TAG_DEPTH]) are skipped like other invalid seeds. The entries are attributed to
 * the first admin, or the testaccount when there is none yet, so [Tag.createdBy] is always set.
 * No socket message: clients pull the catalog at app start.
 */
@Service
class TagSeedService(
    private val tagLookupService: TagLookupService,
    private val userLookupService: UserLookupService,
    private val userService: UserService,
    private val versionCounterService: VersionCounterService,
    private val tagService: TagService,
    private val mongoTemplate: MongoTemplate,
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
        retireDroppedGroups()
        limitDefaultVisibility()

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

        fillMissingNames(seeds)

        val existing = tagLookupService.findAllIdsWithDeleted()
        val missing = seeds.filter { it.id !in existing }.distinctBy { it.id }
        if (missing.isEmpty()) return

        // A parent must be a live entry: already stored and not deleted, or a valid seed of this run
        val seedsById = seeds.associateBy { it.id }
        val catalog = tagLookupService.loadCatalog()
        val validSeedIds = missing.filter { it.isValidShape() }.map { it.id }.toSet()
        val valid = missing.filter { seed ->
            val parentOk = seed.parentId == null || existing[seed.parentId] == false || seed.parentId in validSeedIds
            val depthOk = (seed.depth(seedsById, catalog) ?: Int.MAX_VALUE) <= TagCatalog.MAX_TAG_DEPTH
            (seed.isValidShape() && parentOk && depthOk && seed.isFlatInFixedGroup(seedsById)).also { ok ->
                if (!ok) AppLogger.warn("Skipping invalid tag seed '${seed.id}'", tag = "seed_tag_invalid_entry")
            }
        }
        if (valid.isEmpty()) return

        val creator = userLookupService.findFirstAdmin() ?: userService.ensureTestaccount()
        val now = Clock.System.now()

        versionCounterService.withVersions(SyncCollection.TAGS, valid.size) { versions ->
            tagLookupService.insertAll(valid.mapIndexed { index, seed ->
                val names = seed.cleanedNames()!!
                Tag(
                    id = seed.id,
                    parentId = seed.parentId,
                    nameEn = names.nameEn,
                    nameDe = names.nameDe,
                    nameIt = names.nameIt,
                    nameDeAt = names.nameDeAt,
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

    /** Live entries take the names they lack from their seed, with new versions, so clients pull them on their next catalog sync. */
    private fun fillMissingNames(seeds: List<TagSeed>) {
        val catalog = tagLookupService.loadCatalog()
        val filled = seeds.distinctBy { it.id }.mapNotNull { seed ->
            seed.cleanedNames()?.let { catalog[seed.id]?.withMissingNames(it) }
        }
        if (filled.isEmpty()) return

        val now = Clock.System.now()
        versionCounterService.withVersions(SyncCollection.TAGS, filled.size) { versions ->
            tagLookupService.saveAll(filled.mapIndexed { index, tag ->
                tag.copy(version = versions.first + index, updatedAt = now)
            })
        }
        AppLogger.info("Tag seed: missing names filled in on ${filled.size} entries")
    }

    /**
     * Seed groups that were dropped again ([DROPPED_GROUPS]): their live entries move to the group
     * named there and the group becomes a tombstone, like an admin delete, all with new versions, so
     * clients re-sort the entries and drop the group on their next catalog sync. User tags keep
     * working (the entry ids stay). The users' visibility setting for the group goes too, with a new
     * `updatedAt` so their devices sync it: /users/settings refuses unknown groups. Idempotent: a
     * group that is a tombstone already, or never existed, is skipped.
     */
    private fun retireDroppedGroups() {
        DROPPED_GROUPS.forEach { (groupId, newParentId) ->
            val group = tagLookupService.findById(groupId)?.takeIf { !it.deleted && it.isGroup } ?: return@forEach
            if (tagLookupService.findById(newParentId)?.let { !it.deleted && it.isGroup } != true) {
                AppLogger.warn("Tag seed: '$newParentId' is no live group, '$groupId' stays", tag = "seed_tag_drop_target_missing")
                return@forEach
            }
            val children = tagLookupService.loadCatalog().children(groupId)
            val now = Clock.System.now()
            versionCounterService.withVersions(SyncCollection.TAGS, children.size + 1) { versions ->
                tagLookupService.saveAll(children.mapIndexed { index, child ->
                    child.copy(parentId = newParentId, version = versions.first + index, updatedAt = now)
                })
                tagLookupService.save(group.copy(deleted = true, version = versions.last, updatedAt = now))
            }
            val field = "settings.tagVisibility.$groupId"
            val users = mongoTemplate.updateMulti(
                Query(Criteria.where(field).exists(true)),
                Update().unset(field).set("updatedAt", now),
                User::class.java,
            ).modifiedCount
            AppLogger.info("Tag seed: group '$groupId' dropped, ${children.size} entries moved to '$newParentId', visibility setting removed from $users users")
        }
    }

    /**
     * One-time (2026-12-08): gender and looking-for were visible to every user by default, now only to
     * friends and group members. Users who already have tags of the group and never chose who sees them
     * keep what they have: PUBLIC becomes their own choice, with a new `updatedAt` so their devices sync
     * it. Then the stored group changes, with a new version, so clients pull it on their next catalog sync.
     *
     * The marker in `migrations` makes it run only once, so a default an admin sets later stays. A run
     * that was interrupted starts again and skips what is done. Can be removed once it ran on production.
     */
    private fun limitDefaultVisibility() {
        val markers = mongoTemplate.db.getCollection("migrations")
        val markerId = Document("_id", "tag_default_visibility_v1")
        if (markers.find(markerId).first() != null) return

        val catalog = tagLookupService.loadCatalog()
        listOf("gender", "looking-for").forEach { groupId ->
            val group = catalog[groupId] ?: return@forEach
            val rules = group.group?.takeIf { it.defaultVisibility == ProfileVisibility.PUBLIC } ?: return@forEach
            val now = Clock.System.now()

            val field = "settings.tagVisibility.$groupId"
            val keptPublic = mongoTemplate.updateMulti(
                Query(Criteria.where("tags.tagId").`in`(catalog.subtreeIds(setOf(groupId)) - groupId).and(field).exists(false)),
                Update().set(field, ProfileVisibility.PUBLIC.name).set("updatedAt", now),
                User::class.java,
            ).modifiedCount

            versionCounterService.withVersion(SyncCollection.TAGS) { version ->
                tagLookupService.save(
                    group.copy(group = rules.copy(defaultVisibility = ProfileVisibility.FRIENDS_AND_GROUPS), version = version, updatedAt = now)
                )
            }
            AppLogger.info("Tag seed: '$groupId' visible only to friends and group members by default, $keptPublic users with tags there stay visible to everyone")
        }
        markers.insertOne(markerId.append("finishedAt", Clock.System.now().toEpochMilliseconds()))
    }

    /**
     * Slug id, names that pass the same checks as user and admin names, a group with allowed rules,
     * a tag without rules.
     */
    private fun TagSeed.isValidShape(): Boolean {
        val rulesOk = if (parentId == null) group != null && group.problem() == null else group == null
        return TagService.SLUG.matches(id) && id.length <= TagService.MAX_SLUG_LENGTH && parentId != id &&
            cleanedNames() != null && rulesOk
    }

    /** The names cleaned like every other entry's, null when they are not allowed. */
    private fun TagSeed.cleanedNames(): TagNames? =
        runCatching { tagService.cleanNames(TagNames(nameEn, nameDe, nameIt, nameDeAt)) }.getOrNull()

    /**
     * Levels below the group, like [TagCatalog.depthOf]: a stored live parent counts with its stored
     * place, a parent of this run with its seed. Null when the chain is broken.
     */
    private fun TagSeed.depth(seedsById: Map<String, TagSeed>, catalog: TagCatalog): Int? {
        var seed = this
        repeat(TagCatalog.MAX_DEPTH) { steps ->
            val parentId = seed.parentId ?: return steps
            catalog.depthOf(parentId)?.let { return steps + 1 + it }
            seed = seedsById[parentId] ?: return null
        }
        return null
    }

    /** Below a fixed group (relationship, looking for, gender) only directly: no sub-tags there. */
    private fun TagSeed.isFlatInFixedGroup(seedsById: Map<String, TagSeed>): Boolean {
        val parent = seedsById[parentId ?: return true] ?: return true
        val root = generateSequence(parent) { seedsById[it.parentId ?: return@generateSequence null] }
            .take(TagCatalog.MAX_DEPTH).last()
        return root.group?.kind?.fixed != true || parent === root
    }

    private companion object {
        const val SEED_FILE = "seed/tags.json"

        /** Dropped seed group -> the group its entries move to. `love` (2026-12-06): partner and date belong to looking-for. */
        val DROPPED_GROUPS = mapOf("love" to "looking-for")
    }
}

/**
 * This entry with its missing names taken from [names]; a set name never changes. Null when nothing is
 * missing, or when an admin renamed the entry (English or German differs): the seed's translations
 * may not fit the new name.
 */
internal fun Tag.withMissingNames(names: TagNames): Tag? {
    if (nameEn != names.nameEn || (nameDe != null && nameDe != names.nameDe)) return null
    return copy(
        nameDe = nameDe ?: names.nameDe,
        nameIt = nameIt ?: names.nameIt,
        nameDeAt = nameDeAt ?: names.nameDeAt,
    ).takeIf { it != this }
}
