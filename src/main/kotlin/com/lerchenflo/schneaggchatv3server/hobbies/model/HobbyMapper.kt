package com.lerchenflo.schneaggchatv3server.hobbies.model

fun Hobby.toHobbyResponse(): HobbyResponse = HobbyResponse(
    id = id,
    parentId = parentId,
    nameEn = nameEn,
    nameDe = nameDe,
    nameIt = nameIt,
    nameDeAt = nameDeAt,
    forHobbies = forHobbies,
    forEvents = forEvents,
)

fun Hobby.toDeletedHobbyResponse(): DeletedHobbyResponse = DeletedHobbyResponse(
    id = id,
    mergedIntoId = mergedIntoId,
)

fun Hobby.toAdminHobbyResponse(createdByUsername: String?): AdminHobbyResponse = AdminHobbyResponse(
    id = id,
    parentId = parentId,
    nameEn = nameEn,
    nameDe = nameDe,
    nameIt = nameIt,
    nameDeAt = nameDeAt,
    forHobbies = forHobbies,
    forEvents = forEvents,
    deleted = deleted,
    mergedIntoId = mergedIntoId,
    createdBy = createdBy.toHexString(),
    createdByUsername = createdByUsername,
    createdAt = createdAt.toEpochMilliseconds(),
    updatedAt = updatedAt.toEpochMilliseconds(),
)
