package com.lerchenflo.schneaggchatv3server.tags.model

/**
 * Body of `POST /tags/create`. Names are trimmed and checked in the service (one line, at most
 * [com.lerchenflo.schneaggchatv3server.tags.TagService.MAX_NAME_LENGTH]); a blank optional name counts as not set.
 */
data class TagCreateRequest(
    /** A category with forProfile = true ("other" is one). */
    val parentId: String,
    val nameEn: String,
    val nameDe: String? = null,
    val nameIt: String? = null,
    /** Only allowed together with [nameDe]. */
    val nameDeAt: String? = null,
)
