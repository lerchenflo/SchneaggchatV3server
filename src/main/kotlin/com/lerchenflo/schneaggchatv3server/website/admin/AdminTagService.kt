package com.lerchenflo.schneaggchatv3server.website.admin

import com.lerchenflo.schneaggchatv3server.events.EventsLookupService
import com.lerchenflo.schneaggchatv3server.tags.TagLookupService
import com.lerchenflo.schneaggchatv3server.tags.TagService
import com.lerchenflo.schneaggchatv3server.tags.model.AdminTagResponse
import com.lerchenflo.schneaggchatv3server.tags.model.Tag
import com.lerchenflo.schneaggchatv3server.tags.model.UserTag
import com.lerchenflo.schneaggchatv3server.tags.model.TagGroupKind
import com.lerchenflo.schneaggchatv3server.tags.model.TagNames
import com.lerchenflo.schneaggchatv3server.tags.model.isGroup
import com.lerchenflo.schneaggchatv3server.tags.model.TagGroupRules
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

    fun listAll(): List<AdminTagResponse> {
        val all = tagLookupService.findAll()
        val creators = userLookupService.findAllById(all.map { it.createdBy }.distinct())
            .associate { it.id to it.username }

        return all
            .sortedWith(compareBy<Tag>({ it.deleted }, { it.parentId ?: "" }, { it.nameEn.lowercase() }))
            .map { it.toAdminTagResponse(creators[it.createdBy]) }
    }

    /**
     * A new group ([parentId] null, always NORMAL, with all its [group] rules) or a new tag below a live
     * entry of a profile group. Fixed groups take entries only directly below them, the gender group
     * none; elsewhere at most group -> branch -> tag. Admin entries get the slug [id] the admin picks.
     */
    fun create(adminId: ObjectId, id: String, parentId: String?, names: TagNames, group: TagGroupRules?): AdminTagResponse {
        require(TagService.SLUG.matches(id) && id.length <= TagService.MAX_SLUG_LENGTH) { "Invalid id (lowercase letters, digits and dashes)" }
        val cleaned = tagService.cleanNames(names)
        if (tagLookupService.findById(id) != null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Id already used")
        }

        if (parentId == null) {
            require(group != null && group.kind == TagGroupKind.NORMAL) { "A new group is NORMAL and needs its rules" }
            requireAllowed(group)
        } else {
            val catalog = tagLookupService.loadCatalog()
            require(catalog[parentId] != null) { "Parent not found" }
            val rules = catalog.groupOf(parentId)?.group
            require(rules?.forProfile == true) { "Parent must be in a profile group" }
            requireNotGender(rules)
            require(!rules.kind.fixed || catalog[parentId]!!.isGroup) { "Entries of a fixed group stay directly below it" }
            require(catalog.fitsBelow(parentId)) { TOO_DEEP }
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
                    group = group.takeIf { parentId == null },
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

    /**
     * Names (translations) and, on a group, its rules. `kind` and `selection` never change (stored user
     * tags depend on them). Switching `levels` rewrites every user tag of the group: off removes the
     * levels, on gives the tags without one INTERESTED (the lowest); those users get a new `updatedAt`.
     */
    fun update(id: String, names: TagNames, group: TagGroupRules?): AdminTagResponse {
        val existing = requireLive(id)
        val cleaned = tagService.cleanNames(names)
        val oldRules = existing.group

        if (oldRules != null) {
            require(group != null && group.kind == oldRules.kind && group.selection == oldRules.selection) {
                "A group keeps its kind and selection"
            }
            requireAllowed(group)
            val catalog = tagLookupService.loadCatalog()
            if (oldRules.forProfile && !group.forProfile) {
                require(catalog.children(id).isEmpty()) { "Category still has tags" }
            }
            if (oldRules.levels != group.levels) {
                userLookupService.setLevelOfTags(catalog.subtreeIds(setOf(id)) - id, levels = group.levels, Clock.System.now())
            }
        }

        return saveChanged(
            existing.copy(
                nameEn = cleaned.nameEn,
                nameDe = cleaned.nameDe,
                nameIt = cleaned.nameIt,
                nameDeAt = cleaned.nameDeAt,
                group = if (oldRules != null) group else null,
            )
        )
    }

    /**
     * Moves a tag below another live entry of a NORMAL profile group with the same levels rule.
     * Groups never move, entries of fixed groups neither; no cycles, nothing past group -> branch -> tag
     * (an entry with sub-tags only directly below a group).
     */
    fun move(id: String, newParentId: String): AdminTagResponse {
        val existing = requireLive(id)
        require(!existing.isGroup) { "Categories can not be moved" }

        val catalog = tagLookupService.loadCatalog()
        require(catalog[newParentId] != null) { "Parent not found" }
        require(newParentId !in catalog.subtreeIds(setOf(id))) { "Can not move a tag below itself" }
        val from = catalog.groupOf(id)?.group
        val to = catalog.groupOf(newParentId)?.group
        require(to?.forProfile == true) { "Parent must be in a profile group" }
        require(from?.kind == TagGroupKind.NORMAL && to.kind == TagGroupKind.NORMAL) { "Entries of fixed groups can not move" }
        requireCompatible(from, to)
        require(catalog.fitsBelow(newParentId, catalog.heightOf(id))) { TOO_DEEP }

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
        require(!source.isGroup && !target.isGroup) { "Only tags can be merged" }
        require(sourceId != targetId) { "Can not merge a tag into itself" }
        val catalog = tagLookupService.loadCatalog()
        require(targetId !in catalog.subtreeIds(setOf(sourceId))) { "Can not merge into a tag below it" }
        val sourceGroup = catalog.groupOf(sourceId)
        val targetGroup = catalog.groupOf(targetId)
        requireNotGender(sourceGroup?.group)
        requireCompatible(sourceGroup?.group, targetGroup?.group)
        require(sourceGroup?.group?.kind == TagGroupKind.NORMAL || sourceGroup?.id == targetGroup?.id) {
            "Entries of a fixed group merge only within it"
        }
        // The source's sub-tags move below the target
        require(catalog.children(sourceId).isEmpty() || catalog.fitsBelow(targetId, catalog.heightOf(sourceId) - 1)) { TOO_DEEP }

        val now = Clock.System.now()

        userLookupService.findWithTag(sourceId).forEach { user ->
            val tags = user.tags.mergedInto(sourceId, targetId)
                .map { tag -> tag.copy(linkedTagIds = tag.linkedTagIds.map { if (it == sourceId) targetId else it }.distinct()) }
            userLookupService.setTags(user.id, tags, now)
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
        requireNotGender(tagLookupService.loadCatalog().groupOf(id)?.group)

        if (entry.isGroup) {
            val hasChildren = tagLookupService.loadCatalog().children(id).isNotEmpty()
            val usedByEvents = eventsLookupService.getActiveEvents().any { it.categoryId == id }
            if (hasChildren || usedByEvents) throw ResponseStatusException(HttpStatus.CONFLICT, "Category not empty")
            retire(entry, newParentOfChildren = null, mergedIntoId = null)
            return
        }

        val now = Clock.System.now()
        userLookupService.findWithTag(id).forEach { user ->
            val tags = user.tags.filter { it.tagId != id }.map { tag -> tag.copy(linkedTagIds = tag.linkedTagIds - id) }
            userLookupService.setTags(user.id, tags, now)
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
        val children = tagLookupService.loadCatalog().children(entry.id)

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
            partnerId = target.partnerId ?: source.partnerId,
            linkedTagIds = (target.linkedTagIds + source.linkedTagIds).distinct().take(TagService.MAX_LINKED_TAGS),
            expiresAt = maxOf(source.expiresAt, target.expiresAt, nullsFirst(naturalOrder())),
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

    private fun requireAllowed(rules: TagGroupRules) {
        rules.problem()?.let { throw IllegalArgumentException(it) }
    }

    private fun requireNotGender(rules: TagGroupRules?) {
        require(rules?.kind != TagGroupKind.GENDER) { "The gender group is fixed" }
    }

    /** Move and merge only between groups of the same kind and levels rule (user tags keep fitting). */
    private fun requireCompatible(from: TagGroupRules?, to: TagGroupRules?) {
        if (from?.kind != to?.kind || from?.levels != to?.levels) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Groups not compatible")
        }
    }

    private companion object {
        /** Group -> branch -> tag (TagCatalog.MAX_TAG_DEPTH), docs/done/TAG_BRANCHES_PLAN.md. */
        const val TOO_DEEP = "Too deep: one sub-level at most"
    }
}
