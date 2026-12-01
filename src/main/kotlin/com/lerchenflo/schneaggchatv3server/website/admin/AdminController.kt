@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.website.admin

import com.lerchenflo.schneaggchatv3server.website.admin.model.ConnectedUsersSnapshot
import com.lerchenflo.schneaggchatv3server.hobbies.model.AdminHobbyResponse
import com.lerchenflo.schneaggchatv3server.core.security.AdminGuard
import com.lerchenflo.schneaggchatv3server.core.security.JwtService
import com.lerchenflo.schneaggchatv3server.website.donations.DonationService
import com.lerchenflo.schneaggchatv3server.website.donations.model.AdminDonationResponse
import com.lerchenflo.schneaggchatv3server.website.faq.FaqService
import com.lerchenflo.schneaggchatv3server.website.faq.model.AdminFaqEntryResponse
import com.lerchenflo.schneaggchatv3server.website.faq.model.FaqCategory
import com.lerchenflo.schneaggchatv3server.website.faq.model.FaqText
import com.lerchenflo.schneaggchatv3server.games.model.Difficulty
import com.lerchenflo.schneaggchatv3server.games.model.Game
import com.lerchenflo.schneaggchatv3server.schneaggmap.MapChangeLogEditor
import com.lerchenflo.schneaggchatv3server.schneaggmap.MapChangeLogPage
import com.lerchenflo.schneaggchatv3server.schneaggmap.MapEntryVersionService
import com.lerchenflo.schneaggchatv3server.util.LogPage
import com.lerchenflo.schneaggchatv3server.util.LogSort
import com.lerchenflo.schneaggchatv3server.util.LogType
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.AppLogLevel
import com.lerchenflo.schneaggchatv3server.monitoring.MonitoringService
import com.lerchenflo.schneaggchatv3server.monitoring.RequestCountService
import com.lerchenflo.schneaggchatv3server.monitoring.model.EndpointUsageResponse
import com.lerchenflo.schneaggchatv3server.monitoring.model.AppLogEntryResponse
import com.lerchenflo.schneaggchatv3server.monitoring.model.AppLogKind
import com.lerchenflo.schneaggchatv3server.monitoring.model.AppLogPage
import com.lerchenflo.schneaggchatv3server.monitoring.model.ErrorTypesResponse
import com.lerchenflo.schneaggchatv3server.monitoring.model.MetricsSeriesResponse
import com.lerchenflo.schneaggchatv3server.monitoring.model.MonitoringOverview
import com.lerchenflo.schneaggchatv3server.monitoring.model.MonitoringRange
import com.lerchenflo.schneaggchatv3server.util.LoggingService
import com.lerchenflo.schneaggchatv3server.util.ValidationUtils
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.bson.types.ObjectId
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.*
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@RestController
@RequestMapping("/chefdev/api")
class AdminController(
    private val adminGuard: AdminGuard,
    private val jwtService: JwtService,
    private val mapEntryVersionService: MapEntryVersionService,
    private val donationService: DonationService,
    private val faqService: FaqService,
    private val loggingService: LoggingService,
    private val adminEventService: AdminEventService,
    private val adminScoreService: AdminScoreService,
    private val adminUserService: AdminUserService,
    private val friendsTreeService: FriendsTreeService,
    private val redisTemplate: StringRedisTemplate,
    private val monitoringService: MonitoringService,
    private val requestCountService: RequestCountService,
    private val adminHobbyService: AdminHobbyService,
) {

    // ─── Hobby catalog ───────────────────────────────────────────────────────

    data class AdminHobbyCreateRequest(
        /** Slug, e.g. "supermoto". Never changes. */
        val id: String,
        /** Null = new category. */
        val parentId: String?,
        val nameEn: String,
        val nameDe: String? = null,
        val nameIt: String? = null,
        val nameDeAt: String? = null,
        /** Categories only. */
        val forHobbies: Boolean? = null,
        val forEvents: Boolean? = null,
    )

    data class AdminHobbyUpdateRequest(
        val nameEn: String,
        val nameDe: String? = null,
        val nameIt: String? = null,
        val nameDeAt: String? = null,
        /** Categories only, ignored on hobbies. */
        val forHobbies: Boolean? = null,
        val forEvents: Boolean? = null,
    )

    data class AdminHobbyMoveRequest(val parentId: String)

    data class AdminHobbyMergeRequest(val targetId: String)

    @GetMapping("/hobbies")
    fun getHobbies(): List<AdminHobbyResponse> {
        adminGuard.requireAdmin()
        return adminHobbyService.listAll()
    }

    @PostMapping("/hobbies")
    fun createHobby(@RequestBody request: AdminHobbyCreateRequest): AdminHobbyResponse {
        val adminId = adminGuard.requireAdmin()
        return adminHobbyService.create(
            adminId = adminId,
            id = request.id.trim(),
            parentId = request.parentId,
            names = AdminHobbyService.Names(request.nameEn, request.nameDe, request.nameIt, request.nameDeAt),
            forHobbies = request.forHobbies,
            forEvents = request.forEvents,
        )
    }

    @PutMapping("/hobbies/{id}")
    fun updateHobby(@PathVariable id: String, @RequestBody request: AdminHobbyUpdateRequest): AdminHobbyResponse {
        adminGuard.requireAdmin()
        return adminHobbyService.update(
            id = id,
            names = AdminHobbyService.Names(request.nameEn, request.nameDe, request.nameIt, request.nameDeAt),
            forHobbies = request.forHobbies,
            forEvents = request.forEvents,
        )
    }

    @PostMapping("/hobbies/{id}/move")
    fun moveHobby(@PathVariable id: String, @RequestBody request: AdminHobbyMoveRequest): AdminHobbyResponse {
        adminGuard.requireAdmin()
        return adminHobbyService.move(id = id, newParentId = request.parentId)
    }

    /** Entry id -> users and active events using it, for every used entry. */
    @GetMapping("/hobbies/usage")
    fun getHobbyUsage(): Map<String, AdminHobbyService.Usage> {
        adminGuard.requireAdmin()
        return adminHobbyService.usage()
    }

    @PostMapping("/hobbies/{id}/merge")
    fun mergeHobby(@PathVariable id: String, @RequestBody request: AdminHobbyMergeRequest): AdminHobbyResponse {
        adminGuard.requireAdmin()
        return adminHobbyService.merge(sourceId = id, targetId = request.targetId)
    }

    @DeleteMapping("/hobbies/{id}")
    fun deleteHobby(@PathVariable id: String) {
        adminGuard.requireAdmin()
        adminHobbyService.delete(id)
    }

    // ─── Map change log ─────────────────────────────────────────────────────

    @GetMapping("/map/changelog")
    fun getMapChangeLog(
        @RequestParam(required = false) editedBy: String?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") pageSize: Int,
    ): MapChangeLogPage {
        adminGuard.requireAdmin()
        require(ValidationUtils.validatePaginationPage(page)) { "Invalid page number" }
        require(ValidationUtils.validatePaginationPageSize(pageSize)) { "Invalid page size" }
        val editedByObjectId = editedBy?.let {
            require(ValidationUtils.validateObjectId(it)) { "Invalid editedBy id" }
            ObjectId(it)
        }
        return mapEntryVersionService.getChangeLog(editedByObjectId, page, pageSize)
    }

    @GetMapping("/map/changelog/editors")
    fun getMapChangeLogEditors(): List<MapChangeLogEditor> {
        adminGuard.requireAdmin()
        return mapEntryVersionService.getEditors()
    }

    data class RevertUserChangesRequest(
        @field:NotBlank(message = "userId must not be blank")
        val userId: String,
        val fromMillis: Long,
        val toMillis: Long,
    )

    data class RestoreToTimestampRequest(
        val timestampMillis: Long,
    )

    data class RevertResult(val revertedCount: Int)

    /** Undoes exactly one change from the log - the entry's own edit history since is left alone. */
    @PostMapping("/map/changelog/{versionId}/revert")
    fun revertMapChange(@PathVariable versionId: String) {
        val adminId = adminGuard.requireAdmin()
        require(ValidationUtils.validateObjectId(versionId)) { "Invalid change id" }
        mapEntryVersionService.revertVersion(ObjectId(versionId), adminId)
        loggingService.log(userId = adminId, logType = LogType.MAP_ENTRY_REVERTED, message = "Reverted change $versionId")
    }

    /** Undoes everything one user did to the map in a time window - e.g. after they messed it up. */
    @PostMapping("/map/revert-user")
    fun revertUserChanges(@Valid @RequestBody request: RevertUserChangesRequest): RevertResult {
        val adminId = adminGuard.requireAdmin()
        require(ValidationUtils.validateObjectId(request.userId)) { "Invalid user id" }
        require(request.fromMillis <= request.toMillis) { "fromMillis must be before toMillis" }

        val count = mapEntryVersionService.revertUserChanges(
            targetUserId = ObjectId(request.userId),
            from = Instant.fromEpochMilliseconds(request.fromMillis),
            to = Instant.fromEpochMilliseconds(request.toMillis),
            requesterId = adminId,
        )
        loggingService.log(
            userId = adminId,
            logType = LogType.MAP_ENTRY_REVERTED,
            message = "Bulk-reverted $count entries edited by ${request.userId} between ${request.fromMillis} and ${request.toMillis}",
        )
        return RevertResult(count)
    }

    /** Rolls the whole map back to how it looked at a point in time - every entry touched since is reset. */
    @PostMapping("/map/restore-to-timestamp")
    fun restoreMapToTimestamp(@Valid @RequestBody request: RestoreToTimestampRequest): RevertResult {
        val adminId = adminGuard.requireAdmin()
        require(request.timestampMillis <= Clock.System.now().toEpochMilliseconds()) { "Timestamp must not be in the future" }

        val count = mapEntryVersionService.restoreMapToTimestamp(
            at = Instant.fromEpochMilliseconds(request.timestampMillis),
            requesterId = adminId,
        )
        loggingService.log(
            userId = adminId,
            logType = LogType.MAP_ENTRY_REVERTED,
            message = "Restored $count entries to timestamp ${request.timestampMillis}",
        )
        return RevertResult(count)
    }

    // ─── Donations ───────────────────────────────────────────────────────────

    data class DonationRequest(
        @field:NotBlank(message = "Name must not be blank")
        @field:Size(max = 100, message = "Name too long")
        val name: String,
        val amountCents: Long,
        val donatedAt: Long,
        @field:Size(max = 500, message = "Message too long")
        val message: String?,
    )

    @GetMapping("/donations")
    fun getAllDonations(): List<AdminDonationResponse> {
        adminGuard.requireAdmin()
        return donationService.listAll()
    }

    @PostMapping("/donations")
    fun createDonation(@Valid @RequestBody request: DonationRequest): AdminDonationResponse {
        adminGuard.requireAdmin()
        return donationService.create(
            name = request.name,
            amountCents = request.amountCents,
            donatedAt = Instant.fromEpochMilliseconds(request.donatedAt),
            message = request.message,
        )
    }

    @PutMapping("/donations/{id}")
    fun updateDonation(@PathVariable id: String, @Valid @RequestBody request: DonationRequest): AdminDonationResponse {
        adminGuard.requireAdmin()
        require(ValidationUtils.validateObjectId(id)) { "Invalid donation id" }
        return donationService.update(
            id = ObjectId(id),
            name = request.name,
            amountCents = request.amountCents,
            donatedAt = Instant.fromEpochMilliseconds(request.donatedAt),
            message = request.message,
        )
    }

    @DeleteMapping("/donations/{id}")
    fun deleteDonation(@PathVariable id: String) {
        adminGuard.requireAdmin()
        require(ValidationUtils.validateObjectId(id)) { "Invalid donation id" }
        donationService.delete(ObjectId(id))
    }

    // ─── FAQ ─────────────────────────────────────────────────────────────────

    data class FaqTextRequest(
        @field:Size(max = 300, message = "Question too long")
        val question: String,
        @field:Size(max = 5000, message = "Answer too long")
        val answer: String,
    )

    data class FaqEntryRequest(
        @field:NotBlank(message = "Category must not be blank")
        val category: String,
        val sortOrder: Int,
        @field:Valid
        val german: FaqTextRequest,
        @field:Valid
        val austrian: FaqTextRequest?,
        @field:Valid
        val english: FaqTextRequest?,
    )

    @GetMapping("/faq")
    fun getFaqEntries(): List<AdminFaqEntryResponse> {
        adminGuard.requireAdmin()
        return faqService.listAll()
    }

    @GetMapping("/faq/categories")
    fun getFaqCategories(): List<String> {
        adminGuard.requireAdmin()
        return FaqCategory.entries.map { it.name }
    }

    @PostMapping("/faq")
    fun createFaqEntry(@Valid @RequestBody request: FaqEntryRequest): AdminFaqEntryResponse {
        adminGuard.requireAdmin()
        return faqService.create(
            category = request.parsedCategory(),
            sortOrder = request.sortOrder,
            german = request.german.toFaqText(),
            austrian = request.austrian?.toFaqText(),
            english = request.english?.toFaqText(),
        )
    }

    @PutMapping("/faq/{id}")
    fun updateFaqEntry(@PathVariable id: String, @Valid @RequestBody request: FaqEntryRequest): AdminFaqEntryResponse {
        adminGuard.requireAdmin()
        require(ValidationUtils.validateObjectId(id)) { "Invalid FAQ entry id" }
        return faqService.update(
            id = ObjectId(id),
            category = request.parsedCategory(),
            sortOrder = request.sortOrder,
            german = request.german.toFaqText(),
            austrian = request.austrian?.toFaqText(),
            english = request.english?.toFaqText(),
        )
    }

    @DeleteMapping("/faq/{id}")
    fun deleteFaqEntry(@PathVariable id: String) {
        adminGuard.requireAdmin()
        require(ValidationUtils.validateObjectId(id)) { "Invalid FAQ entry id" }
        faqService.delete(ObjectId(id))
    }

    private fun FaqEntryRequest.parsedCategory(): FaqCategory =
        FaqCategory.fromId(category)
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown category: $category")

    private fun FaqTextRequest.toFaqText(): FaqText = FaqText(question = question, answer = answer)

    // ─── Connected users ─────────────────────────────────────────────────────

    @GetMapping("/connected-users")
    fun getConnectedUsers(): ConnectedUsersSnapshot {
        adminGuard.requireAdmin()
        return adminEventService.buildSnapshot()
    }

    /**
     * Live updates for the panel. A browser EventSource can't set an Authorization header, so the
     * admin client consumes this with fetch() + a stream reader instead of the EventSource API -
     * this endpoint therefore stays behind the same requireAdmin() check as everything else here.
     *
     * The stream is bound to the lifetime of the access token that opened it: an open connection has
     * no per-request re-auth point, so without that it would keep pushing live data long after the
     * token expired or the admin logged out.
     */
    @GetMapping("/connected-users/stream", produces = ["text/event-stream"])
    fun streamConnectedUsers(@RequestHeader("Authorization") authorization: String): SseEmitter {
        val adminId = adminGuard.requireAdmin()
        val expiresAtMillis = jwtService.getExpiryMillisFromToken(authorization)
            ?: throw ResponseStatusException(HttpStatus.UNAUTHORIZED, "Token has no expiry")
        return adminEventService.register(adminId, expiresAtMillis)
    }

    // ─── Logs ────────────────────────────────────────────────────────────────

    @GetMapping("/logs")
    fun getLogs(
        @RequestParam(defaultValue = "EXCEPTION_THROWN") logType: String,
        @RequestParam(defaultValue = "DATE") sort: String,
        @RequestParam(defaultValue = "false") ascending: Boolean,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") pageSize: Int,
    ): LogPage {
        adminGuard.requireAdmin()
        require(ValidationUtils.validatePaginationPage(page)) { "Invalid page number" }
        require(ValidationUtils.validatePaginationPageSize(pageSize)) { "Invalid page size" }

        val parsedLogType = if (logType.equals("ALL", ignoreCase = true)) {
            null
        } else {
            runCatching { LogType.valueOf(logType) }.getOrElse {
                throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown log type: $logType")
            }
        }

        val parsedSort = runCatching { LogSort.valueOf(sort.uppercase()) }.getOrElse {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown sort: $sort")
        }

        return loggingService.getLogs(parsedLogType, parsedSort, ascending, page, pageSize)
    }

    @GetMapping("/logs/types")
    fun getLogTypes(): List<String> {
        adminGuard.requireAdmin()
        return LogType.entries.map { it.name }
    }

    // ─── Monitoring dashboard ────────────────────────────────────────────────

    @GetMapping("/monitoring/overview")
    fun getMonitoringOverview(@RequestParam(defaultValue = "HOURS_24") range: String): MonitoringOverview {
        adminGuard.requireAdmin()
        return monitoringService.overview(parseRange(range))
    }

    @GetMapping("/monitoring/endpoints")
    fun getMonitoringEndpoints(@RequestParam(defaultValue = "HOURS_24") range: String): EndpointUsageResponse {
        adminGuard.requireAdmin()
        return requestCountService.usage(parseRange(range))
    }

    @GetMapping("/monitoring/errors")
    fun getMonitoringErrorTypes(
        @RequestParam(defaultValue = "HOURS_24") range: String,
        @RequestParam(defaultValue = "WARN,ERROR") levels: String,
    ): ErrorTypesResponse {
        adminGuard.requireAdmin()
        return monitoringService.errorTypes(parseRange(range), parseLevels(levels))
    }

    @GetMapping("/monitoring/metrics")
    fun getMonitoringMetrics(@RequestParam(defaultValue = "HOURS_24") range: String): MetricsSeriesResponse {
        adminGuard.requireAdmin()
        return monitoringService.metricsSeries(parseRange(range))
    }

    @GetMapping("/monitoring/logs")
    fun getMonitoringLogs(
        @RequestParam(defaultValue = "HOURS_24") range: String,
        @RequestParam(required = false) kind: String?,
        @RequestParam(defaultValue = "") levels: String,
        @RequestParam(required = false) tag: String?,
        @RequestParam(required = false) user: String?,
        @RequestParam(required = false) q: String?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") pageSize: Int,
    ): AppLogPage {
        adminGuard.requireAdmin()
        require(ValidationUtils.validatePaginationPage(page)) { "Invalid page number" }
        require(ValidationUtils.validatePaginationPageSize(pageSize)) { "Invalid page size" }

        val parsedKind = kind?.takeIf { it.isNotBlank() }?.let {
            runCatching { AppLogKind.valueOf(it.uppercase()) }.getOrElse {
                throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown kind: $kind")
            }
        }
        return monitoringService.logs(
            parseRange(range), parsedKind, parseLevels(levels), tag, user, q, page, pageSize,
        )
    }

    @GetMapping("/monitoring/trace/{requestId}")
    fun getMonitoringTrace(@PathVariable requestId: String): List<AppLogEntryResponse> {
        adminGuard.requireAdmin()
        require(requestId.length <= 64) { "Invalid request id" }
        return monitoringService.trace(requestId)
    }

    private fun parseRange(range: String): MonitoringRange =
        runCatching { MonitoringRange.valueOf(range.uppercase()) }.getOrElse {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown range: $range")
        }

    private fun parseLevels(levels: String): List<AppLogLevel> =
        levels.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map {
            runCatching { AppLogLevel.valueOf(it.uppercase()) }.getOrElse {
                throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown level: $it")
            }
        }

    // ─── Game scores ─────────────────────────────────────────────────────────

    data class ScoreUpdateRequest(
        val score: Long,
        val timeMillis: Long,
    )

    @GetMapping("/scores")
    fun getScores(
        @RequestParam(required = false) game: String?,
        @RequestParam(required = false) difficulty: String?,
        @RequestParam(required = false) userId: String?,
        @RequestParam(defaultValue = "DATE") sort: String,
        @RequestParam(defaultValue = "false") ascending: Boolean,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") pageSize: Int,
    ): AdminScorePage {
        adminGuard.requireAdmin()
        require(ValidationUtils.validatePaginationPage(page)) { "Invalid page number" }
        require(ValidationUtils.validatePaginationPageSize(pageSize)) { "Invalid page size" }

        val parsedGame = game?.takeIf { it.isNotBlank() }?.let {
            Game.fromId(it) ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown game: $it")
        }
        val parsedDifficulty = difficulty?.takeIf { it.isNotBlank() }?.let {
            Difficulty.fromId(it) ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown difficulty: $it")
        }
        val parsedUserId = userId?.takeIf { it.isNotBlank() }?.let {
            require(ValidationUtils.validateObjectId(it)) { "Invalid user id" }
            ObjectId(it)
        }
        val parsedSort = runCatching { ScoreSort.valueOf(sort.uppercase()) }.getOrElse {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown sort: $sort")
        }

        return adminScoreService.getScores(parsedGame, parsedDifficulty, parsedUserId, parsedSort, ascending, page, pageSize)
    }

    @GetMapping("/scores/games")
    fun getGames(): Map<String, List<String>> {
        adminGuard.requireAdmin()
        return mapOf(
            "games" to Game.entries.map { it.name },
            "difficulties" to Difficulty.entries.map { it.name },
        )
    }

    @PutMapping("/scores/{id}")
    fun updateScore(@PathVariable id: String, @RequestBody request: ScoreUpdateRequest): AdminScoreResponse {
        adminGuard.requireAdmin()
        require(ValidationUtils.validateObjectId(id)) { "Invalid score id" }
        return adminScoreService.updateScore(ObjectId(id), request.score, request.timeMillis)
    }

    @DeleteMapping("/scores/{id}")
    fun deleteScore(@PathVariable id: String) {
        adminGuard.requireAdmin()
        require(ValidationUtils.validateObjectId(id)) { "Invalid score id" }
        adminScoreService.deleteScore(ObjectId(id))
    }

    // ─── Users ───────────────────────────────────────────────────────────────

    @GetMapping("/users")
    fun getUsers(): List<AdminUserResponse> {
        adminGuard.requireAdmin()
        return adminUserService.listUsers()
    }

    @PostMapping("/users/{id}/logout")
    fun forceLogout(@PathVariable id: String) {
        adminGuard.requireAdmin()
        require(ValidationUtils.validateObjectId(id)) { "Invalid user id" }
        adminUserService.forceLogout(ObjectId(id))
    }

    // ─── Friends tree ────────────────────────────────────────────────────────

    @GetMapping("/friends-tree")
    fun getFriendsTree(): FriendsTreeResponse {
        adminGuard.requireAdmin()
        return friendsTreeService.buildTree()
    }

    // ─── Server update flag ──────────────────────────────────────────────────
    // The panel's "Update anfordern" button. The app never touches Docker itself (that would need
    // the host's Docker socket inside a public-facing container); it only sets a key in Redis that
    // the host's update script consumes with `redis-cli GETDEL`.

    @PostMapping("/server/update")
    fun requestServerUpdate() {
        val adminId = adminGuard.requireAdmin()
        redisTemplate.opsForValue().set(SERVER_UPDATE_KEY, "1")
        AppLogger.info("ADMIN: Server update requested", user = adminId)
    }

    @DeleteMapping("/server/update")
    fun cancelServerUpdate() {
        val adminId = adminGuard.requireAdmin()
        redisTemplate.delete(SERVER_UPDATE_KEY)
        AppLogger.info("ADMIN: Server update request cancelled", user = adminId)
    }

    companion object {
        /** Read and cleared by the host's update script; changing it breaks that script. */
        const val SERVER_UPDATE_KEY = "schneaggchat:deploy:requested"
    }
}
