package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.core.security.requireAuth
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegionsResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessStartResponse
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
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

    data class StartRequest(
        @field:NotBlank(message = "Region id must not be blank")
        @field:Size(max = 40, message = "Region id is too long")
        val regionId: String,
    )

    @PostMapping("/start")
    fun start(@Valid @RequestBody request: StartRequest): SchneaggguessStartResponse {
        val requesterId = requireAuth()
        return schneaggguessService.start(requesterId, request.regionId)
    }
}
