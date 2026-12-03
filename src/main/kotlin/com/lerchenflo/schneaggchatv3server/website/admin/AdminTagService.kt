package com.lerchenflo.schneaggchatv3server.website.admin

import com.lerchenflo.schneaggchatv3server.events.EventsLookupService
import com.lerchenflo.schneaggchatv3server.tags.TagLookupService
import com.lerchenflo.schneaggchatv3server.tags.TagService
import com.lerchenflo.schneaggchatv3server.tags.model.AdminTagResponse
import com.lerchenflo.schneaggchatv3server.tags.model.Tag
import com.lerchenflo.schneaggchatv3server.tags.model.UserTag
import com.lerchenflo.schneaggchatv3server.tags.model.isCategory
import com.lerchenflo.schneaggchatv3server.tags.model.TagGroupRules
import com.lerchenflo.schneaggchatv3server.tags.model.forProfile
import com.lerchenflo.schneaggchatv3server.tags.model.toAdminTagResponse
import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.util.SyncCollection
import com.lerchenflo.schneaggchatv3server.util.VersionCounterService
import org.bson.types.ObjectId
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import kotlin.time.Clock

/**
 * Tag catalog cleanup on the admin page: translate, add categories and tags (a sub-tag below
 * a tag is how a tag gets split), move, merge, delete. Every change gets a new catalog version
 * and goes out as `tagcatalogchange`, so the apps pull it with their catalog sync. Users and events
 * a merge or delete rewrites get a new `updatedAt`, so the user and event syncs pick them up.
 */
@Service
class AdminTagService(
    private val tagLookupService: TagLookupService,
    private val tagService: TagService,
    private val userLookupService: UserLookupService,
    private val versionCounterService: VersionCounterService,
    private val notificationService: NotificationService,
    private val eventsLookupService: EventsLookupService,
) {

    /** How many users have an entry, and how many active events use it as type or tag. */
    data class Usage(val users: Int, val events: Int)

    /** Names of one entry, as the admin page sends them. */
    data class Names(
        val nameEn: String,
        val nameDe: String?,
        val nameIt: String?,
        val nameDeAt: String?,
    )

    fun listAll(): List<AdminTagResponse> {
        val all = tagLookupService.findAll()
        val creators = userLookupService.findAllById(all.map { it.createdBy }.distinct())
            .associate { it.id to it.username }

        return all
            .sortedWith(compareBy<Tag>({ it.deleted }, { it.parentId ?: "" }, { it.nameEn.lowercase() }))
            .map { it.toAdminTagResponse(creators[it.createdBy]) }
    }

    /**
     * A new category ([parentId] null, both flags required, not both false) or a new tag below any
     * live entry of a tag category. Admin entries get the slug [id] the admin picks.
     */
    fun create(
        adminId: ObjectId,
        id: String,
        parentId: String?,
        names: Names,
        forProfile: Boolean?,
        forEvents: Boolean?,
    ): AdminTagResponse {
        require(SLUG.matches(id) && id.length <= MAX_ID_LENGTH) { "Invalid id (lowercase letters, digits and dashes)" }
        val cleaned = cleanNames(names)
        if (tagLookupService.findById(id) != null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Id already used")
        }

        if (parentId == null) {
            requireCategoryFlags(forProfile, forEvents)
        } else {
            val catalog = liveCatalog()
            val parent = catalog[parentId]
            require(parent != null) { "Parent not found" }
            require(catalog.rootOf(parent)?.forProfile == true) { "Parent must be in a tag category" }
        }

        val now = Clock.System.now()
        val created = versionCounterService.withVersion(SyncCollection.TAGS) { version ->
            tagLookupService.insert(
                Tag(
                    id = id,
                    parentId = parentId,
                    nameEn = cleaned.nameEn,
                    nameDe = cleaned.nameDe,
                    nameIt = cleaned.nameIt,
                    nameDeAt = cleaned.nameDeAt,
                    // Full group rules on the admin page come later; until then a NORMAL group, "Add X" only on the profile
                    group = if (parentId == null) {
                        TagGroupRules(forProfile = forProfile!!, forEvents = forEvents!!, userCreatable = forProfile)
                    } else {
                        null
                    },
                    version = version,
                    createdBy = adminId,
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }
        notificationService.notifyTagCatalogChange(created.version)
        return created.toAdminTagResponse(userLookupService.findById(adminId)?.username)
    }

    /** Names (translations) and, on a category, its flags. */
    fun update(id: String, names: Names, forProfile: Boolean?, forEvents: Boolean?): AdminTagResponse {
        val existing = requireLive(id)
        val cleaned = cleanNames(names)

        if (existing.isCategory) {
            requireCategoryFlags(forProfile, forEvents)
            if (existing.forProfile == true && forProfile == false) {
                require(liveCatalog().values.none { it.parentId == id }) { "Category still has tags" }
            }
        }

        return saveChanged(
            existing.copy(
                nameEn = cleaned.nameEn,
                nameDe = cleaned.nameDe,
                nameIt = cleaned.nameIt,
                nameDeAt = cleaned.nameDeAt,
                group = existing.group?.copy(forProfile = forProfile!!, forEvents = forEvents!!),
            )
        )
    }

    /** Moves a tag below another live entry of a tag category. Categories never move; no cycles. */
    fun move(id: String, newParentId: String): AdminTagResponse {
        val existing = requireLive(id)
        require(!existing.isCategory) { "Categories can not be moved" }

        val catalog = liveCatalog()
        val newParent = catalog[newParentId]
        require(newParent != null) { "Parent not found" }
        require(newParentId !in tagService.expandToSubtrees(setOf(id))) { "Can not move a tag below itself" }
        require(catalog.rootOf(newParent)?.forProfile == true) { "Parent must be in a tag category" }

        return saveChanged(existing.copy(parentId = newParentId))
    }

    /** Entry id -> usage, for every entry anyone uses. */
    fun usage(): Map<String, Usage> {
        val users = userLookupService.countUsersPerTag()
        val events = eventsLookupService.getActiveEvents()
            .flatMap { (listOf(it.categoryId) + it.tagIds).distinct() }
            .groupingBy { it }.eachCount()

        return (users.keys + events.keys).associateWith { Usage(users = users[it] ?: 0, events = events[it] ?: 0) }
    }

    /**
     * Merges tag [sourceId] into tag [targetId]. Every user keeps their tag: S becomes T in place;
     * a user who had both keeps one entry at the earlier position with the higher level, starred if
     * either was, and both notes joined with a line break (in full, also over 200 characters).
     * Event tags S become T. S's sub-tags move to T, S becomes a tombstone with mergedIntoId T.
     */
    fun merge(sourceId: String, targetId: String): AdminTagResponse {
        val source = requireLive(sourceId)
        val target = requireLive(targetId)
        require(!source.isCategory && !target.isCategory) { "Only tags can be merged" }
        require(sourceId != targetId) { "Can not merge a tag into itself" }
        require(targetId !in tagService.expandToSubtrees(setOf(sourceId))) { "Can not merge into a tag below it" }

        val now = Clock.System.now()

        userLookupService.findWithTag(sourceId).forEach { user ->
            userLookupService.setTags(user.id, user.tags.mergedInto(sourceId, targetId), now)
        }
        eventsLookupService.findWithTag(sourceId).forEach { event ->
            eventsLookupService.setTagIds(event.id, event.tagIds.map { if (it == sourceId) targetId else it }.distinct(), now)
        }

        return retire(source, newParentOfChildren = targetId, mergedIntoId = targetId)
    }

    /**
     * Deletes [id]. A tag is removed from every user (their note goes with it) and every event,
     * its sub-tags move to its parent. A category is only deleted when nothing hangs below it and
     * no active event uses it as its type.
     */
    fun delete(id: String) {
        val entry = requireLive(id)

        if (entry.isCategory) {
            val hasChildren = liveCatalog().values.any { it.parentId == id }
            val usedByEvents = eventsLookupService.getActiveEvents().any { it.categoryId == id }
            if (hasChildren || usedByEvents) throw ResponseStatusException(HttpStatus.CONFLICT, "Category not empty")
            retire(entry, newParentOfChildren = null, mergedIntoId = null)
            return
        }

        val now = Clock.System.now()
        userLookupService.findWithTag(id).forEach { user ->
            userLookupService.setTags(user.id, user.tags.filter { it.tagId != id }, now)
        }
        eventsLookupService.findWithTag(id).forEach { event ->
            eventsLookupService.setTagIds(event.id, event.tagIds.filter { it != id }, now)
        }
        retire(entry, newParentOfChildren = entry.parentId, mergedIntoId = null)
    }

    /**
     * Turns [entry] into a tombstone and moves its live children to [newParentOfChildren], all with
     * new versions, then broadcasts once. Older tombstones merged into [entry] now point at
     * [mergedIntoId] directly (their version stays: clients that already applied them are fine).
     */
    private fun retire(entry: Tag, newParentOfChildren: String?, mergedIntoId: String?): AdminTagResponse {
        val now = Clock.System.now()
        val children = liveCatalog().values.filter { it.parentId == entry.id }

        if (mergedIntoId != null) {
            tagLookupService.saveAll(
                tagLookupService.findAll()
                    .filter { it.deleted && it.mergedIntoId == entry.id }
                    .map { it.copy(mergedIntoId = mergedIntoId) }
            )
        }

        val retired = versionCounterService.withVersions(SyncCollection.TAGS, children.size + 1) { versions ->
            tagLookupService.saveAll(children.mapIndexed { index, child ->
                child.copy(parentId = newParentOfChildren, version = versions.first + index, updatedAt = now)
            })
            tagLookupService.save(entry.copy(deleted = true, mergedIntoId = mergedIntoId, version = versions.last, updatedAt = now))
        }
        notificationService.notifyTagCatalogChange(retired.version)
        return retired.toAdminTagResponse(userLookupService.findById(retired.createdBy)?.username)
    }

    /** This tag list after merging [sourceId] into [targetId] (see [merge]). */
    private fun List<UserTag>.mergedInto(sourceId: String, targetId: String): List<UserTag> {
        val sourceIndex = indexOfFirst { it.tagId == sourceId }
        val targetIndex = indexOfFirst { it.tagId == targetId }
        if (sourceIndex < 0) return this
        val source = this[sourceIndex]

        if (targetIndex < 0) {
            return mapIndexed { index, tag -> if (index == sourceIndex) tag.copy(tagId = targetId) else tag }
        }

        val target = this[targetIndex]
        val merged = target.copy(
            level = maxOf(source.level, target.level, nullsFirst(compareBy { it.rank })),
            favourite = source.favourite || target.favourite,
            note = listOfNotNull(target.note, source.note).distinct().joinToString("\n").ifEmpty { null },
        )
        val keepIndex = minOf(sourceIndex, targetIndex)
        return mapIndexedNotNull { index, tag ->
            when (index) {
                keepIndex -> merged
                sourceIndex, targetIndex -> null
                else -> tag
            }
        }
    }

    /** Saves [changed] with a new version and broadcasts it; a no-op edit writes nothing. */
    private fun saveChanged(changed: Tag): AdminTagResponse {
        val stored = tagLookupService.findById(changed.id)
        val creatorName = userLookupService.findById(changed.createdBy)?.username
        if (stored == changed) return changed.toAdminTagResponse(creatorName)

        val saved = versionCounterService.withVersion(SyncCollection.TAGS) { version ->
            tagLookupService.save(changed.copy(version = version, updatedAt = Clock.System.now()))
        }
        notificationService.notifyTagCatalogChange(saved.version)
        return saved.toAdminTagResponse(creatorName)
    }

    private fun requireLive(id: String): Tag {
        val tag = tagLookupService.findById(id)
        if (tag == null || tag.deleted) throw ResponseStatusException(HttpStatus.NOT_FOUND, "Tag not found")
        return tag
    }

    private fun requireCategoryFlags(forProfile: Boolean?, forEvents: Boolean?) {
        require(forProfile != null && forEvents != null) { "A category needs forProfile and forEvents" }
        require(forProfile || forEvents) { "A category must be for tags, events or both" }
    }

    private fun cleanNames(names: Names): Names {
        val nameEn = tagService.cleanName(names.nameEn) ?: throw IllegalArgumentException("Name required")
        val nameDe = tagService.cleanName(names.nameDe)
        val nameDeAt = tagService.cleanName(names.nameDeAt)
        require(nameDeAt == null || nameDe != null) { "Austrian name needs a German name" }
        return Names(nameEn = nameEn, nameDe = nameDe, nameIt = tagService.cleanName(names.nameIt), nameDeAt = nameDeAt)
    }

    private fun liveCatalog(): Map<String, Tag> = tagLookupService.findAllLive().associateBy { it.id }

    /** The category [entry] hangs below (itself for a category), null for a broken parent chain. */
    private fun Map<String, Tag>.rootOf(entry: Tag): Tag? {
        var current = entry
        repeat(MAX_DEPTH) {
            if (current.isCategory) return current
            current = this[current.parentId] ?: return null
        }
        return null
    }

    private companion object {
        const val MAX_ID_LENGTH = 40
        const val MAX_DEPTH = 20
        // Same rule as the seed ids
        val SLUG = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    }
}
