package com.lerchenflo.schneaggchatv3server.schneaggmap

import com.lerchenflo.schneaggchatv3server.core.security.requireAuth
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.*
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.ValidationUtils
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.bson.types.ObjectId
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/map")
class SchneaggmapController(
    private val schneaggmapService: SchneaggmapService,
) {

    data class MapEntryRequest(
        val entryId: String?,
        @field:NotBlank(message = "Name must not be blank")
        @field:Size(max = 100, message = "Name too long")
        val name: String,
        @field:Size(max = 500, message = "Description too long")
        val description: String,
        val coordinates: LatLong,
        val locationData: List<LocationData>,
    )


    @PostMapping("/upsert")
    fun createMapEntry(@Valid @RequestBody request: MapEntryRequest): MapEntryResponse {
        val requesterId = requireAuth()
        return schneaggmapService.upsertMapEntry(
            entryId      = request.entryId?.let { ObjectId(it) },
            name         = request.name,
            description  = request.description,
            coordinates  = request.coordinates,
            locationDatas = request.locationData,
            requesterId  = requesterId,
        ).toMapEntryResponse()
    }


    @DeleteMapping("/delete")
    fun deleteMapEntry(@RequestParam entryid: String) {
        val requesterId = requireAuth()
        require(ValidationUtils.validateObjectId(entryid)) { "Invalid entry ID" }
        schneaggmapService.deleteMapEntry(ObjectId(entryid), requesterId)
    }

    /**
     * Delta sync of the saved entries, the same for everyone. The client sends the highest version it
     * has (0 on the first sync) and loops with `newVersion` until `moreEntries` is false.
     */
    @GetMapping("/sync")
    fun syncMapEntries(
        @RequestParam(value = "since", defaultValue = "0") since: Long,
        @RequestParam(value = "page_size", defaultValue = "400") pageSize: Int,
    ): MapSyncResponse {
        require(ValidationUtils.validateSyncVersion(since)) { "Invalid since version" }
        require(ValidationUtils.validatePaginationPageSize(pageSize)) { "Invalid page size" }
        requireAuth()
        return schneaggmapService.mapSync(since = since, pageSize = pageSize)
    }

}
