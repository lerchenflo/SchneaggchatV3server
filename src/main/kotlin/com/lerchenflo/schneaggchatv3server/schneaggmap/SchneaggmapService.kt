@file:OptIn(ExperimentalTime::class)

package com.lerchenflo.schneaggchatv3server.schneaggmap

import com.lerchenflo.schneaggchatv3server.notifications.NotificationService
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.*
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.LogType
import com.lerchenflo.schneaggchatv3server.util.LoggingService
import com.lerchenflo.schneaggchatv3server.util.withOptimisticRetry
import org.bson.types.ObjectId
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import kotlin.collections.forEach
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

data class MapSyncResponse(
    val updatedEntries: List<MapEntryResponse>,
    /** Entry ids. */
    val deletedEntries: List<String>,
    /** The client's next `since`. Below the one it sent: the server started over. */
    val newVersion: Long,
    /** True: call again with [newVersion]. */
    val moreEntries: Boolean,
)


@Service
class SchneaggmapService(
    private val mapEntryLookupService: MapEntryLookupService,
    private val notificationService: NotificationService,
    private val loggingService: LoggingService,
    private val mapEntryVersionService: MapEntryVersionService,
) {

    // ─── Validation ──────────────────────────────────────────────────────────

    fun validate(data: LocationData) {
        val errors = mutableListOf<String>()

        for (def in data.schema()) {
            // Optional attributes may be absent, but a present value is always type/range checked
            val value = data.getValueByKey(def.key)
            if (value == null) {
                if (def.required) errors += "${def.key}: required field is missing"
                continue
            }

            when (def) {
                is AttributeDefinition.IntDef -> {
                    val v = (value as? AttributeValue.IntValue)?.value
                        ?: run { errors += "${def.key}: expected int"; continue }
                    def.min?.let { if (v < it) errors += "${def.key}: $v is below minimum $it" }
                    def.max?.let { if (v > it) errors += "${def.key}: $v exceeds maximum $it" }
                }
                is AttributeDefinition.DoubleDef -> {
                    val v = (value as? AttributeValue.DoubleValue)?.value
                        ?: run { errors += "${def.key}: expected double"; continue }
                    def.min?.let { if (v < it) errors += "${def.key}: $v is below minimum $it" }
                    def.max?.let { if (v > it) errors += "${def.key}: $v exceeds maximum $it" }
                }
                is AttributeDefinition.StringDef -> {
                    val v = (value as? AttributeValue.StringValue)?.value
                        ?: run { errors += "${def.key}: expected string"; continue }
                    def.maxLength?.let { if (v.length > it) errors += "${def.key}: length ${v.length} exceeds maximum $it" }
                }
                is AttributeDefinition.BoolDef -> {
                    if (value !is AttributeValue.BoolValue)
                        errors += "${def.key}: expected bool"
                }

                is AttributeDefinition.LongDef -> {
                    val v = (value as? AttributeValue.LongValue)?.value
                        ?: run { errors += "${def.key}: expected long"; continue }
                    def.min?.let { if (v < it) errors += "${def.key}: $v is below minimum $it" }
                    def.max?.let { if (v > it) errors += "${def.key}: $v exceeds maximum $it" }
                }

                is AttributeDefinition.EnumDef -> {
                    val v = (value as? AttributeValue.StringValue)?.value
                        ?: run { errors += "${def.key}: expected enum string"; continue }
                    if (v !in def.options) errors += "${def.key}: '$v' is not one of ${def.options}"
                }

                is AttributeDefinition.DateTimeDef -> {
                    if (value !is AttributeValue.LongValue)
                        errors += "${def.key}: expected datetime (long)"
                }

                is AttributeDefinition.PriceDef -> {
                    val v = (value as? AttributeValue.DoubleValue)?.value
                        ?: run { errors += "${def.key}: expected price (double)"; continue }
                    if (v < 0.0) errors += "${def.key}: $v is negative"
                    def.max?.let { if (v > it) errors += "${def.key}: $v exceeds maximum $it" }
                }

                is AttributeDefinition.DistanceDef -> {
                    val v = (value as? AttributeValue.DoubleValue)?.value
                        ?: run { errors += "${def.key}: expected distance (double)"; continue }
                    if (v < 0.0) errors += "${def.key}: $v is negative"
                    def.max?.let { if (v > it) errors += "${def.key}: $v exceeds maximum $it" }
                }

                is AttributeDefinition.RatingDef -> {
                    val v = (value as? AttributeValue.IntValue)?.value
                        ?: run { errors += "${def.key}: expected rating (int)"; continue }
                    if (v !in def.min..def.max) errors += "${def.key}: $v is not within ${def.min}..${def.max}"
                }

                is AttributeDefinition.SecretDef -> {
                    val v = (value as? AttributeValue.StringValue)?.value
                        ?: run { errors += "${def.key}: expected secret string"; continue }
                    def.maxLength?.let { if (v.length > it) errors += "${def.key}: length ${v.length} exceeds maximum $it" }
                }
            }
        }

        if (errors.isNotEmpty()) {
            throw ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Invalid ${data::class.simpleName}: ${errors.joinToString("; ")}"
            )
        }
    }

    // ─── CRUD ─────────────────────────────────────────────────────────────────

    /**
     * Creates an entry ([entryId] null) or edits one. An edit without a change saves and sends nothing,
     * the answer is the unchanged entry. A deleted entry can not be edited: that would bring it back.
     */
    fun upsertMapEntry(
        entryId: ObjectId? = null,
        name: String,
        description: String,
        coordinates: LatLong,
        locationDatas: List<LocationData>,
        requesterId: ObjectId,
    ): MapEntry {
        return withOptimisticRetry {
            val existing = entryId?.let {
                mapEntryLookupService.findById(it)?.takeUnless { entry -> entry.deleted }
                    ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Map entry not found")
            }

            val cleanedData = locationDatas.map { it.withoutStaleLastSeen() }
            cleanedData.forEach { locationData ->
                validate(locationData)
            }

            val now = Clock.System.now()
            val saved = if (existing == null) {
                val entry = MapEntry(
                    name         = name,
                    description  = description,
                    coordinates  = coordinates,
                    locationData = cleanedData,
                    createdBy    = requesterId,
                    createdAt    = now,
                    updatedBy    = requesterId,
                    updatedAt    = now,
                )
                mapEntryLookupService.insertAll(listOf(entry)).single()
            } else {
                val edited = existing.copy(
                    name         = name,
                    description  = description,
                    coordinates  = coordinates,
                    locationData = cleanedData,
                )
                if (edited == existing) return@withOptimisticRetry existing
                mapEntryLookupService.saveIfUnchanged(
                    read = existing,
                    changed = edited.copy(updatedBy = requesterId, updatedAt = now),
                )
            }

            // Only after the save: a retry must not log the same edit twice
            AppLogger.info("MAP: ENTRY \"$name\" ${if (existing != null) "updated" else "created"}", user = requesterId)

            loggingService.log(
                userId = requesterId,
                logType = if (existing == null) LogType.MAP_ENTRY_CREATED else LogType.MAP_ENTRY_EDITED,
            )
            if (existing == null) {
                mapEntryVersionService.recordCreate(saved, requesterId)
            } else {
                mapEntryVersionService.recordUpdate(existing, saved, requesterId)
            }
            notificationService.notifyMapUpdate(saved, newEntry = existing == null, deleted = false, excludeUserId = requesterId) //Exclude creator, he gets the new entry with the response when upserting
            newSighting(existing, saved, now)?.let { sighting ->
                // The entry is already saved: a failed push must not turn the request into an error,
                // or the client retries and creates a duplicate entry.
                try {
                    notificationService.notifyMapSighting(saved, sighting, requesterId)
                } catch (e: Exception) {
                    AppLogger.error("MAP: sighting push for \"${saved.name}\" failed", user = requesterId, error = e)
                }
            }
            saved
        }
    }

    /** Deleting an entry that is already deleted does nothing. */
    fun deleteMapEntry(entryId: ObjectId, requesterId: ObjectId) {
        val saved = withOptimisticRetry {
            val existing = mapEntryLookupService.findById(entryId)
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Map entry not found")
            if (existing.deleted) return
            mapEntryLookupService.saveIfUnchanged(
                read = existing,
                changed = existing.copy(deleted = true, updatedBy = requesterId, updatedAt = Clock.System.now()),
            )
        }
        mapEntryVersionService.recordDelete(saved, requesterId)
        notificationService.notifyMapUpdate(saved, newEntry = false, deleted = true, excludeUserId = requesterId) //Notify all users of the deleted entry
        loggingService.log(
            userId = requesterId,
            logType = LogType.MAP_ENTRY_DELETED,
        )
    }

    /**
     * Version-based sync, the same entries for every user: everything with a version above [since],
     * oldest change first, [pageSize] at a time. An entry that changes while a client is paging comes
     * again on a later page.
     *
     * A first sync ([since] 0) leaves the deleted entries out. Once the last page is out,
     * [MapSyncResponse.newVersion] is the watermark itself, so they never come back on the next sync.
     */
    fun mapSync(since: Long, pageSize: Int): MapSyncResponse {
        val watermark = mapEntryLookupService.syncWatermark()
        // A client ahead of the server (database reset or restored) would never get anything again: full resync
        val from = if (since > watermark) 0L else since

        val fetched = mapEntryLookupService.findChangedSince(
            since = from,
            watermark = watermark,
            limit = pageSize + 1,
            includeDeleted = from > 0,
        )
        val page = fetched.take(pageSize)
        val moreEntries = fetched.size > pageSize

        val (deleted, live) = page.partition { it.deleted }

        return MapSyncResponse(
            updatedEntries = live.map { it.toMapEntryResponse() },
            deletedEntries = deleted.map { it.id.toHexString() },
            newVersion = if (moreEntries) page.last().version else watermark,
            moreEntries = moreEntries,
        )
    }

}
