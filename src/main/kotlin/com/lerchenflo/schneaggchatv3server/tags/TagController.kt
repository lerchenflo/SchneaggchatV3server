package com.lerchenflo.schneaggchatv3server.tags

import com.lerchenflo.schneaggchatv3server.core.security.requireAuth
import com.lerchenflo.schneaggchatv3server.tags.model.TagCreateRequest
import com.lerchenflo.schneaggchatv3server.tags.model.TagResponse
import com.lerchenflo.schneaggchatv3server.tags.model.TagSyncResponse
import com.lerchenflo.schneaggchatv3server.tags.model.UserTagsResponse
import com.lerchenflo.schneaggchatv3server.tags.model.TagLevel
import com.lerchenflo.schneaggchatv3server.tags.model.UserTagResponse
import com.lerchenflo.schneaggchatv3server.util.ValidationUtils
import org.bson.types.ObjectId
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/tags")
class TagController(
    private val tagService: TagService,
) {

    /**
     * Catalog delta sync (categories + tags, one catalog for everyone). The client sends the
     * highest version it has (0 on the first sync) and loops with `newVersion` until `moreEntries`
     * is false. Pulled at login / app start and after a `tagcatalogchange` socket message.
     */
    @GetMapping("/sync")
    fun catalogSync(
        @RequestParam(value = "since", defaultValue = "0") since: Long,
        @RequestParam(value = "page_size", defaultValue = "500") pageSize: Int,
    ): TagSyncResponse {
        require(ValidationUtils.validateSyncVersion(since)) { "Invalid since version" }
        require(ValidationUtils.validatePaginationPageSize(pageSize)) { "Invalid page size" }
        requireAuth()

        return tagService.catalogSync(since = since, pageSize = pageSize)
    }

    /**
     * One user's tags for the user popup (also strangers). Kept out of `/users/lookup`, which
     * resolves up to 100 ids for names and is cached about a day on the client.
     */
    @GetMapping("/user/{id}")
    fun getUserTags(@PathVariable("id") userId: String): UserTagsResponse {
        require(ValidationUtils.validateObjectId(userId)) { "Invalid user ID" }
        val requestingUserId = requireAuth()
        return tagService.getUserTags(viewerId = requestingUserId, userId = ObjectId(userId))
    }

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

    /** Replaces the caller's own tags (online only). Returns them as stored (own view: notes trimmed, expiresAt set). */
    @PostMapping("/mine")
    fun setOwnTags(@RequestBody request: SetUserTagsRequest): List<UserTagResponse> {
        val requestingUserId = requireAuth()
        return tagService.setUserTags(userId = requestingUserId, requested = request.tags)
    }

    /** Adds a tag below a tag category, usable by everyone at once. Returns the existing one for a name already in the catalog. */
    @PostMapping("/create")
    fun createTag(@RequestBody request: TagCreateRequest): TagResponse {
        val requestingUserId = requireAuth()
        return tagService.createTag(creatorId = requestingUserId, request = request)
    }
}
