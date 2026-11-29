package com.lerchenflo.schneaggchatv3server.hobbies

import com.lerchenflo.schneaggchatv3server.core.security.requireAuth
import com.lerchenflo.schneaggchatv3server.hobbies.model.HobbySyncResponse
import com.lerchenflo.schneaggchatv3server.util.ValidationUtils
import org.springframework.web.bind.annotation.GetMapping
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
}
