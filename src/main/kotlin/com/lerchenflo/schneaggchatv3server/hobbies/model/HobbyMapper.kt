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
