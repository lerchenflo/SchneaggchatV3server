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

/** One live catalog entry. Category = [parentId] null. */
data class TagResponse(
    val id: String,
    val parentId: String?,
    val nameEn: String,
    val nameDe: String?,
    val nameIt: String?,
    val nameDeAt: String?,
    /** Categories only, null on tags. */
    val forProfile: Boolean?,
    /** Categories only, null on tags. */
    val forEvents: Boolean?,
)

/** Reply of `GET /tags/user/{id}` (user popup). [tags] is empty when the user has none or hides them from the requester. */
data class UserTagsResponse(
    val userId: String,
    val tags: List<UserTag>,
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
    val forProfile: Boolean?,
    val forEvents: Boolean?,
    val deleted: Boolean,
    val mergedIntoId: String?,
    val createdBy: String,
    /** Null when the creator's account is gone. */
    val createdByUsername: String?,
    val createdAt: Long,
    val updatedAt: Long,
)
