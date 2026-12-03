package com.lerchenflo.schneaggchatv3server.tags.model

fun Tag.toTagResponse(): TagResponse = TagResponse(
    id = id,
    parentId = parentId,
    nameEn = nameEn,
    nameDe = nameDe,
    nameIt = nameIt,
    nameDeAt = nameDeAt,
    forProfile = forProfile,
    forEvents = forEvents,
)

fun Tag.toDeletedTagResponse(): DeletedTagResponse = DeletedTagResponse(
    id = id,
    mergedIntoId = mergedIntoId,
)

fun Tag.toAdminTagResponse(createdByUsername: String?): AdminTagResponse = AdminTagResponse(
    id = id,
    parentId = parentId,
    nameEn = nameEn,
    nameDe = nameDe,
    nameIt = nameIt,
    nameDeAt = nameDeAt,
    forProfile = forProfile,
    forEvents = forEvents,
    deleted = deleted,
    mergedIntoId = mergedIntoId,
    createdBy = createdBy.toHexString(),
    createdByUsername = createdByUsername,
    createdAt = createdAt.toEpochMilliseconds(),
    updatedAt = updatedAt.toEpochMilliseconds(),
)
