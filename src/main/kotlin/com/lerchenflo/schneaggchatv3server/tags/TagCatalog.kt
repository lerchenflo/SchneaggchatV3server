package com.lerchenflo.schneaggchatv3server.tags

import com.lerchenflo.schneaggchatv3server.tags.model.Tag
import com.lerchenflo.schneaggchatv3server.tags.model.isGroup

/**
 * Snapshot of the live catalog (tombstones left out) with the tree walks the tag rules need.
 * Load it once per request with [TagLookupService.loadCatalog]; the catalog is small (a few hundred entries).
 */
class TagCatalog(val entries: Collection<Tag>) {
    private val byId: Map<String, Tag> = entries.associateBy { it.id }
    private val childrenOf: Map<String?, List<Tag>> = entries.groupBy { it.parentId }

    operator fun get(id: String): Tag? = byId[id]

    val groups: List<Tag> get() = childrenOf[null].orEmpty()

    fun children(id: String): List<Tag> = childrenOf[id].orEmpty()

    /** The group a live entry hangs below, itself for a group; null when unknown or the parent chain is broken. */
    fun groupOf(id: String): Tag? {
        var entry = byId[id] ?: return null
        // The depth bound only guards against a broken (cyclic) parent chain
        repeat(MAX_DEPTH) {
            entry = byId[entry.parentId ?: return entry] ?: return null
        }
        return null
    }

    /**
     * The group of a live tag (never a group itself) when that group is on the profile, i.e. a tag a
     * user may put on their profile; null otherwise (unknown, a group id, an event-only group).
     */
    fun profileGroupOf(id: String): Tag? {
        if (byId[id]?.isGroup != false) return null
        return groupOf(id)?.takeIf { it.group?.forProfile == true }
    }

    /** [ids] that are live, plus every entry below them (any depth): a group or parent tag matches all of it. */
    fun subtreeIds(ids: Collection<String>): Set<String> {
        val result = mutableSetOf<String>()
        val queue = ArrayDeque(ids.filter { it in byId })
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (result.add(id)) children(id).forEach { queue.add(it.id) }
        }
        return result
    }

    companion object {
        const val MAX_DEPTH = 20
    }
}
