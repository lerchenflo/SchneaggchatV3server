package com.lerchenflo.schneaggchatv3server.tags.model

/**
 * Body of `POST /tags/create`. Names are trimmed and checked in the service (one line, at most
 * [com.lerchenflo.schneaggchatv3server.tags.TagService.MAX_NAME_LENGTH]); a blank optional name counts as not set.
 */
data class TagCreateRequest(
    /** A group that is on the profile and allows user tags ("other" is one), or a branch of one ("winter-sports"). */
    val parentId: String,
    val nameEn: String,
    val nameDe: String? = null,
    val nameIt: String? = null,
    /** Only allowed together with [nameDe]. */
    val nameDeAt: String? = null,
)

/** Body of `POST /tags/mine`: the caller's full tag list, in the order the client shows them. */
data class SetUserTagsRequest(
    val tags: List<UserTagRequest>,
)

/** One entry of [SetUserTagsRequest]; which fields may be set depends on the tag's group. */
data class UserTagRequest(
    val tagId: String,
    val level: TagLevel? = null,
    val note: String? = null,
    val favourite: Boolean = false,
    /** RELATIONSHIP only: a friend's user id. */
    val partnerId: String? = null,
    /** LOOKING_FOR only. */
    val linkedTagIds: List<String> = emptyList(),
    /** LOOKING_FOR only: start a new 30 days. */
    val renew: Boolean = false,
)
