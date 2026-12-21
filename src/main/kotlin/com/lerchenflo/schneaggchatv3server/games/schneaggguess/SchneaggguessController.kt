package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.core.security.requireAuth
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegionsResponse
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/games/schneaggguess")
class SchneaggguessController(
    private val schneaggguessService: SchneaggguessService,
) {

    @GetMapping("/regions")
    fun regions(@RequestParam(required = false) version: String?): SchneaggguessRegionsResponse {
        requireAuth()
        return schneaggguessService.regions(version)
    }
}
