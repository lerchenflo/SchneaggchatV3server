package com.lerchenflo.schneaggchatv3server.website.contributors

import com.lerchenflo.schneaggchatv3server.website.contributors.model.ContributorListResponse
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@RestController
class ContributorController(
    private val contributorService: ContributorService,
) {

    /**
     * Public - powers the contributor list of /stats.html. No auth: GitHub shows the same numbers to
     * everyone. Can take some seconds when the server's copy is older than an hour.
     */
    @GetMapping("/public/contributors")
    fun listContributors(): ContributorListResponse {
        return contributorService.page()
    }
}
