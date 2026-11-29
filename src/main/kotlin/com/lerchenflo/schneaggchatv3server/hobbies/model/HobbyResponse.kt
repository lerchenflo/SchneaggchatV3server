package com.lerchenflo.schneaggchatv3server.hobbies.model

/**
 * Reply of `GET /hobbies/sync`. The client loops with [newVersion] as the next `since` until
 * [moreEntries] is false.
 */
data class HobbySyncResponse(
    val updatedEntries: List<HobbyResponse>,
    val deletedEntries: List<DeletedHobbyResponse>,
    val newVersion: Long,
    val moreEntries: Boolean,
)

/** One live catalog entry. Category = [parentId] null. */
data class HobbyResponse(
    val id: String,
    val parentId: String?,
    val nameEn: String,
    val nameDe: String?,
    val nameIt: String?,
    val nameDeAt: String?,
    /** Categories only, null on hobbies. */
    val forHobbies: Boolean?,
    /** Categories only, null on hobbies. */
    val forEvents: Boolean?,
)

/** A deleted entry. [mergedIntoId] set = an admin merged it there: re-point local references to it. */
data class DeletedHobbyResponse(
    val id: String,
    val mergedIntoId: String?,
)
