package com.lerchenflo.schneaggchatv3server.tags.model

import org.bson.types.ObjectId
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.index.CompoundIndex
import org.springframework.data.mongodb.core.index.CompoundIndexes
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.data.mongodb.core.mapping.FieldType
import org.springframework.data.mongodb.core.mapping.MongoId
import kotlin.time.Instant

/**
 * One entry of the tag catalog, shared by all users. A category has no parent; tags hang below
 * a category or below another tag (any depth). Categories double as event types (see [forEvents]).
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

    /** Categories only (null on tags): offered in the tag picker, "Add X" and the tag filters. */
    val forProfile: Boolean? = null,
    /** Categories only (null on tags): offered as an event type. Never both false. */
    val forEvents: Boolean? = null,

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

// An extension, not a member: a getter on the document could end up as a stored field.
val Tag.isCategory: Boolean get() = parentId == null
