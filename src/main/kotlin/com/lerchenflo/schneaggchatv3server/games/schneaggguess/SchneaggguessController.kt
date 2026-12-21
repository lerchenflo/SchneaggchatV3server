package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.core.security.requireAuth
import com.lerchenflo.schneaggchatv3server.games.GamesService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyGuessResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyRankingResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessDailyStartResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessFriendGuessResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegionOverviewResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegionsResponse
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessStartResponse
import jakarta.validation.Valid
import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import kotlin.time.Clock

@RestController
@RequestMapping("/games/schneaggguess")
class SchneaggguessController(
    private val schneaggguessService: SchneaggguessService,
    private val dailyService: SchneaggguessDailyService,
    private val gamesService: GamesService,
) {

    @GetMapping("/regions")
    fun regions(@RequestParam(required = false) version: String?): SchneaggguessRegionsResponse {
        requireAuth()
        return schneaggguessService.regions(version)
    }

    @GetMapping("/overview")
    fun overview(): List<SchneaggguessRegionOverviewResponse> {
        val requesterId = requireAuth()
        val regionIds = schneaggguessService.listedRegions().map { it.id }
        return gamesService.getSchneaggguessOverview(requesterId, regionIds)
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

    @PostMapping("/daily/start")
    fun dailyStart(): SchneaggguessDailyStartResponse {
        val requesterId = requireAuth()
        return dailyService.start(requesterId)
    }

    data class DailyGuessRequest(
        val day: Long,
        @field:Min(1, message = "Round must be 1 to 5")
        @field:Max(5, message = "Round must be 1 to 5")
        val round: Int,
        @field:DecimalMin("-90.0", message = "Latitude must be -90 to 90")
        @field:DecimalMax("90.0", message = "Latitude must be -90 to 90")
        val lat: Double,
        @field:DecimalMin("-180.0", message = "Longitude must be -180 to 180")
        @field:DecimalMax("180.0", message = "Longitude must be -180 to 180")
        val long: Double,
        @field:Min(0, message = "Points must be 0 to 5000")
        @field:Max(5000, message = "Points must be 0 to 5000")
        val points: Int,
        @field:Min(0, message = "Time must not be negative")
        val timeMillis: Long,
    )

    @PostMapping("/daily/guess")
    fun dailyGuess(@Valid @RequestBody request: DailyGuessRequest): SchneaggguessDailyGuessResponse {
        val requesterId = requireAuth()
        return dailyService.guess(
            requesterId,
            day = request.day,
            round = request.round,
            lat = request.lat,
            long = request.long,
            points = request.points,
            timeMillis = request.timeMillis,
        )
    }

    @GetMapping("/daily/friends")
    fun dailyFriends(@RequestParam day: Long, @RequestParam round: Int): List<SchneaggguessFriendGuessResponse> {
        val requesterId = requireAuth()
        require(round in 1..5) { "Round must be 1 to 5" }
        return dailyService.friendsGuesses(requesterId, day, round)
    }

    @GetMapping("/daily/ranking")
    fun dailyRanking(@RequestParam(required = false) day: Long?): SchneaggguessDailyRankingResponse {
        requireAuth()
        val rankedDay = day ?: SchneaggguessDailyService.dayOf(Clock.System.now())
        return SchneaggguessDailyRankingResponse(rankedDay, gamesService.getSchneaggguessDailyRanking(rankedDay))
    }
}
