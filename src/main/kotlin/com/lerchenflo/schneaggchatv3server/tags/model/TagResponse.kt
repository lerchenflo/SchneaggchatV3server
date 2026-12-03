package com.lerchenflo.schneaggchatv3server.tags.model

/**
 * Reply of `GET /tags/sync`. The client loops with [newVersion] as the next `since` until
 * [moreEntries] is false.
 */
data class TagSyncResponse(
    val updatedEntries: List<TagResponse>,
    val deletedEntries: List<DeletedTagResponse>,
    val newVersion: Long,
    val moreEntries: Boolean,
)

/** One live catalog entry. Group = [parentId] null. */
data class TagResponse(
    val id: String,
    val parentId: String?,
    val nameEn: String,
    val nameDe: String?,
    val nameIt: String?,
    val nameDeAt: String?,
    /** Groups only, null on tags. */
    val group: TagGroupRules?,
)

/** Reply of `GET /tags/user/{id}` (user popup). [tags] holds only what the owner shows to the requester. */
data class UserTagsResponse(
    val userId: String,
    val tags: List<UserTagResponse>,
)

/** A user's tag as a viewer gets it (own view: everything). */
data class UserTagResponse(
    val tagId: String,
    val level: TagLevel?,
    val note: String?,
    val favourite: Boolean,
    /** Others: only when the link is mutual. */
    val partnerId: String?,
    val linkedTagIds: List<String>,
    /** Epoch millis, LOOKING_FOR only. */
    val expiresAt: Long?,
)

/** A deleted entry. [mergedIntoId] set = an admin merged it there: re-point local references to it. */
data class DeletedTagResponse(
    val id: String,
    val mergedIntoId: String?,
)

/** One catalog entry on the admin page, tombstones included. */
data class AdminTagResponse(
    val id: String,
    val parentId: String?,
    val nameEn: String,
    val nameDe: String?,
    val nameIt: String?,
    val nameDeAt: String?,
    // Flat flags stay for the admin page until it reads [group]
    val forProfile: Boolean?,
    val forEvents: Boolean?,
    val group: TagGroupRules?,
    val deleted: Boolean,
    val mergedIntoId: String?,
    val createdBy: String,
    /** Null when the creator's account is gone. */
    val createdByUsername: String?,
    val createdAt: Long,
    val updatedAt: Long,
)
