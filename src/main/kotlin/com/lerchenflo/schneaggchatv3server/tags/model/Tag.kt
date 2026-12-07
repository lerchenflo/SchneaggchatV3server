package com.lerchenflo.schneaggchatv3server.tags.model

import com.lerchenflo.schneaggchatv3server.user.usermodel.ProfileVisibility
import org.bson.types.ObjectId
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.index.CompoundIndex
import org.springframework.data.mongodb.core.index.CompoundIndexes
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.data.mongodb.core.mapping.FieldType
import org.springframework.data.mongodb.core.mapping.MongoId
import kotlin.time.Instant

/**
 * One entry of the tag catalog, shared by all users. A group (category) has no parent and carries the
 * [group] rules; tags hang below a group or below a branch (an entry directly below a group), at most
 * group -> branch -> tag (TagCatalog.MAX_TAG_DEPTH); in fixed groups directly below the group.
 * Groups double as event types (see [TagGroupRules.forEvents]).
 *
 * Never hard-deleted: a deleted or merged entry stays as a tombstone, so the version sync can hand
 * the deletion (and [mergedIntoId]) to clients that have not seen it yet.
 */
@TypeAlias("tag")
@Document("tags")
@CompoundIndexes(
    CompoundIndex(name = "version_idx", def = "{'version': 1}"),
    CompoundIndex(name = "parent_idx", def = "{'parentId': 1}"),
)
data class Tag(
    /**
     * Never changes. Seed and admin entries use an English slug ("motorcycling"): the app maps
     * category ids to icons, and the seed and the EventType migration point at known ids.
     * Tags created by users get an ObjectId hex string. Opaque to clients either way.
     * Stored as a string in both cases: with a plain `@Id`, Spring would store a hex id as an ObjectId.
     */
    @MongoId(FieldType.STRING) val id: String,

    /** Null = category. */
    val parentId: String?,

    /** Always set. */
    val nameEn: String,
    val nameDe: String? = null,
    val nameIt: String? = null,
    /** Vorarlbergerisch, only set when [nameDe] is set. */
    val nameDeAt: String? = null,

    /** Groups only, null on tags: the rules for the group and every tag below it. */
    val group: TagGroupRules? = null,

    /** From SyncCollection.TAGS, a new one on every change, so the catalog sync picks it up. */
    val version: Long,

    /** Tombstone for the sync. */
    val deleted: Boolean = false,
    /** Set together with [deleted] by an admin merge: clients re-point their references to it. */
    val mergedIntoId: String? = null,

    /** Always set: the creating user, the admin on the admin page, the first admin (fallback testaccount) for the seed. */
    val createdBy: ObjectId,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/**
 * Rules of a group, catalog data the client gets with the group. [kind] decides the server behaviour
 * (partner, linked tags, expiry); the fixed kinds always have the shape [problem] demands.
 */
data class TagGroupRules(
    val kind: TagGroupKind = TagGroupKind.NORMAL,
    /** ONE: a user has at most one tag of this group. */
    val selection: TagSelection = TagSelection.MANY,
    /** True: every user tag of the group needs a [TagLevel]. False: the level is always null. */
    val levels: Boolean = true,
    /** Users may add tags to this group ("Add X"). */
    val userCreatable: Boolean = true,
    /** Who sees a user's tags of this group while the user has not chosen it themselves. */
    val defaultVisibility: ProfileVisibility = ProfileVisibility.PUBLIC,
    /** Offered on the profile ("Über mich"), in the tag filters and for "Add X". */
    val forProfile: Boolean = true,
    /** Offered as an event type, its tags as event tags. */
    val forEvents: Boolean = true,
) {
    /** Why these rules are not allowed, null when they are. */
    fun problem(): String? = when {
        kind == TagGroupKind.NORMAL -> if (forProfile || forEvents) null else "A group must be for the profile, events or both"
        selection != kind.fixedSelection || levels || userCreatable || !forProfile || forEvents ->
            "A ${kind.name} group is fixed: ${kind.fixedSelection} selection, no levels, no user tags, profile only"
        else -> null
    }
}

enum class TagGroupKind(
    /** The selection a fixed kind always has, null for NORMAL (free). */
    val fixedSelection: TagSelection?,
) {
    /** Hobbies, languages, work ...: everything is admin data. */
    NORMAL(null),
    /** Single, Vergeben ...; the user tag may name a partner. */
    RELATIONSHIP(TagSelection.ONE),
    /** Looking-for entries: linked tags, expire after 30 days. */
    LOOKING_FOR(TagSelection.MANY),
    /** Exactly the seeded values (male, female, non-binary). */
    GENDER(TagSelection.ONE);

    val fixed: Boolean get() = this != NORMAL
}

enum class TagSelection { ONE, MANY }

// An extension, not a member: a getter on the document could end up as a stored field.
val Tag.isGroup: Boolean get() = parentId == null

/** The four names of an entry, as users and the admin page send them (cleaned by TagService.cleanNames). */
data class TagNames(
    val nameEn: String,
    val nameDe: String? = null,
    val nameIt: String? = null,
    /** Only allowed together with [nameDe]. */
    val nameDeAt: String? = null,
)
