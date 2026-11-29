package com.lerchenflo.schneaggchatv3server.hobbies.model

/**
 * Body of `POST /hobbies/create`. Names are trimmed and checked in the service (one line, at most
 * [com.lerchenflo.schneaggchatv3server.hobbies.HobbyService.MAX_NAME_LENGTH]); a blank optional name counts as not set.
 */
data class HobbyCreateRequest(
    /** A category with forHobbies = true ("other" is one). */
    val parentId: String,
    val nameEn: String,
    val nameDe: String? = null,
    val nameIt: String? = null,
    /** Only allowed together with [nameDe]. */
    val nameDeAt: String? = null,
)
