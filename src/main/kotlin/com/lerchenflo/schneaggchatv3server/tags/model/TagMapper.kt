package com.lerchenflo.schneaggchatv3server.tags.model

fun Tag.toTagResponse(): TagResponse = TagResponse(
    id = id,
    parentId = parentId,
    nameEn = nameEn,
    nameDe = nameDe,
    nameIt = nameIt,
    nameDeAt = nameDeAt,
    group = group,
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
    forProfile = group?.forProfile,
    forEvents = group?.forEvents,
    group = group,
    deleted = deleted,
    mergedIntoId = mergedIntoId,
    createdBy = createdBy.toHexString(),
    createdByUsername = createdByUsername,
    createdAt = createdAt.toEpochMilliseconds(),
    updatedAt = updatedAt.toEpochMilliseconds(),
)

/** The owner's own view of their tags: everything, partner included. */
fun List<UserTag>.toOwnTagResponses(): List<UserTagResponse> = map { it.toUserTagResponse(showPartner = true) }

/** [showPartner] false: the partner stays hidden (one-sided link, or a viewer who may not see it). */
fun UserTag.toUserTagResponse(showPartner: Boolean): UserTagResponse = UserTagResponse(
    tagId = tagId,
    level = level,
    note = note,
    favourite = favourite,
    partnerId = partnerId?.takeIf { showPartner }?.toHexString(),
    linkedTagIds = linkedTagIds,
    expiresAt = expiresAt?.toEpochMilliseconds(),
)
