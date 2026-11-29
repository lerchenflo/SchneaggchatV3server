package com.lerchenflo.schneaggchatv3server.hobbies

import com.lerchenflo.schneaggchatv3server.core.security.requireAuth
import com.lerchenflo.schneaggchatv3server.hobbies.model.HobbyCreateRequest
import com.lerchenflo.schneaggchatv3server.hobbies.model.HobbyResponse
import com.lerchenflo.schneaggchatv3server.hobbies.model.HobbySyncResponse
import com.lerchenflo.schneaggchatv3server.hobbies.model.UserHobbiesResponse
import com.lerchenflo.schneaggchatv3server.hobbies.model.UserHobby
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
@RequestMapping("/hobbies")
class HobbyController(
    private val hobbyService: HobbyService,
) {

    /**
     * Catalog delta sync (categories + hobbies, one catalog for everyone). The client sends the
     * highest version it has (0 on the first sync) and loops with `newVersion` until `moreEntries`
     * is false. Pulled at login / app start and after a `hobbycatalogchange` socket message.
     */
    @GetMapping("/sync")
    fun catalogSync(
        @RequestParam(value = "since", defaultValue = "0") since: Long,
        @RequestParam(value = "page_size", defaultValue = "500") pageSize: Int,
    ): HobbySyncResponse {
        require(ValidationUtils.validateSyncVersion(since)) { "Invalid since version" }
        require(ValidationUtils.validatePaginationPageSize(pageSize)) { "Invalid page size" }
        requireAuth()

        return hobbyService.catalogSync(since = since, pageSize = pageSize)
    }

    /**
     * One user's hobbies for the user popup (also strangers). Kept out of `/users/lookup`, which
     * resolves up to 100 ids for names and is cached about a day on the client.
     */
    @GetMapping("/user/{id}")
    fun getUserHobbies(@PathVariable("id") userId: String): UserHobbiesResponse {
        require(ValidationUtils.validateObjectId(userId)) { "Invalid user ID" }
        val requestingUserId = requireAuth()
        return hobbyService.getUserHobbies(viewerId = requestingUserId, userId = ObjectId(userId))
    }

    /** Body of `POST /hobbies/mine`: the caller's full hobby list, in the order the client shows them. */
    data class SetUserHobbiesRequest(
        val hobbies: List<UserHobby>,
    )

    /** Replaces the caller's own hobbies (online only). Returns them as stored (notes trimmed, blank = null). */
    @PostMapping("/mine")
    fun setOwnHobbies(@RequestBody request: SetUserHobbiesRequest): List<UserHobby> {
        val requestingUserId = requireAuth()
        return hobbyService.setUserHobbies(userId = requestingUserId, hobbies = request.hobbies)
    }

    /** Adds a hobby below a hobby category, usable by everyone at once. Returns the existing one for a name already in the catalog. */
    @PostMapping("/create")
    fun createHobby(@RequestBody request: HobbyCreateRequest): HobbyResponse {
        val requestingUserId = requireAuth()
        return hobbyService.createHobby(creatorId = requestingUserId, request = request)
    }
}
