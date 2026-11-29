package com.lerchenflo.schneaggchatv3server.hobbies.model

import org.bson.types.ObjectId
import org.springframework.data.annotation.TypeAlias
import org.springframework.data.mongodb.core.index.CompoundIndex
import org.springframework.data.mongodb.core.index.CompoundIndexes
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.data.mongodb.core.mapping.FieldType
import org.springframework.data.mongodb.core.mapping.MongoId
import kotlin.time.Instant

/**
 * One entry of the hobby catalog, shared by all users. A category has no parent; hobbies hang below
 * a category or below another hobby (any depth). Categories double as event types (see [forEvents]).
 *
 * Never hard-deleted: a deleted or merged entry stays as a tombstone, so the version sync can hand
 * the deletion (and [mergedIntoId]) to clients that have not seen it yet.
 */
@TypeAlias("hobby")
@Document("hobbies")
@CompoundIndexes(
    CompoundIndex(name = "version_idx", def = "{'version': 1}"),
    CompoundIndex(name = "parent_idx", def = "{'parentId': 1}"),
)
data class Hobby(
    /**
     * Never changes. Seed and admin entries use an English slug ("motorcycling"): the app maps
     * category ids to icons, and the seed and the EventType migration point at known ids.
     * Hobbies created by users get an ObjectId hex string. Opaque to clients either way.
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

    /** Categories only (null on hobbies): offered in the hobby picker, "Add X" and the hobby filters. */
    val forHobbies: Boolean? = null,
    /** Categories only (null on hobbies): offered as an event type. Never both false. */
    val forEvents: Boolean? = null,

    /** From SyncCollection.HOBBIES, a new one on every change, so the catalog sync picks it up. */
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
val Hobby.isCategory: Boolean get() = parentId == null
