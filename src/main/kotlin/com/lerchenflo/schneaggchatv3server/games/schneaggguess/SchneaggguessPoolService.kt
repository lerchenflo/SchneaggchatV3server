package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.MapillaryImage
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.DAILY_REGION_ID
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessSeen
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import com.lerchenflo.schneaggchatv3server.util.GeoBounds
import com.lerchenflo.schneaggchatv3server.util.GeoUtils
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.cos
import kotlin.math.floor
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * Keeps a pool of Mapillary photos per region (docs/schneaggguess-plan.md, S1, S2, S7, S23): games
 * pick from the pool, so a start needs no search. Panoramas come first, normal photos only fill up
 * what is missing; at most [MAX_PHOTOS_PER_CELL] photos per ~200 m, so a street doesn't come back
 * again and again.
 */
@Service
class SchneaggguessPoolService(
    private val regionService: SchneaggguessRegionService,
    private val mapillaryClient: MapillaryClient,
    private val photoRepository: SchneaggguessPhotoRepository,
    private val photoUpdates: SchneaggguessPhotoUpdates,
) {

    /** Replaced in tests. */
    internal var clock: Clock = Clock.System
    internal var random: Random = Random.Default

    private val refreshing = AtomicBoolean(false)

    private class SearchResult(val found: List<MapillaryImage>, val searches: Int)

    /** A new region gets its pool at the next start; filling takes minutes, so the start doesn't wait. */
    @EventListener(ApplicationReadyEvent::class)
    fun fillEmptyPoolsAtStartup() {
        Thread.ofVirtual().name("schneaggguess-pool").start { refreshPools(onlyEmpty = true) }
    }

    /**
     * Drops photos Mapillary no longer publishes, renews the photo URLs, forgets who saw a photo long ago,
     * tops the pools up and swaps normal photos for new panoramas.
     */
    @Scheduled(cron = "0 30 3 * * MON", zone = "Europe/Vienna")
    fun refreshWeekly() = refreshPools(onlyEmpty = false)

    internal fun refreshPools(onlyEmpty: Boolean) {
        if (!mapillaryClient.isConfigured) {
            AppLogger.warn("No Mapillary token: the Schneaggguess photo pools are not filled", tag = "schneaggguess_pool_no_token")
            return
        }
        if (!refreshing.compareAndSet(false, true)) return
        val started = clock.now()
        val results = ConcurrentLinkedQueue<PoolRefresh>()
        try {
            // A busy search takes seconds; a few regions side by side stay far below Mapillary's limit
            Executors.newFixedThreadPool(PARALLEL_REGIONS, Thread.ofVirtual().name("schneaggguess-pool-", 0).factory()).use { executor ->
                regionService.regions.forEach { region ->
                    executor.execute { refreshRegionLogged(region, onlyEmpty)?.let(results::add) }
                }
            }
        } finally {
            refreshing.set(false)
        }
        if (results.isNotEmpty()) logSummary(results.toList(), clock.now() - started)
    }

    internal data class PoolRefresh(val regionId: String, val size: Int, val target: Int, val added: Int, val removed: Int, val searches: Int)

    private fun logSummary(results: List<PoolRefresh>, took: Duration) {
        val belowTarget = results.filter { it.size < it.target }.sortedBy { it.regionId }
            .joinToString { "${it.regionId} ${it.size}/${it.target}" }
        AppLogger.info(
            "Schneaggguess pools refreshed in ${took.inWholeMinutes} min: ${results.size} regions, ${results.sumOf { it.size }} photos " +
                "(+${results.sumOf { it.added }} -${results.sumOf { it.removed }}), ${results.sumOf { it.searches }} searches" +
                if (belowTarget.isEmpty()) "" else "; below target: $belowTarget",
        )
    }

    private fun refreshRegionLogged(region: SchneaggguessRegion, onlyEmpty: Boolean): PoolRefresh? = try {
        refreshRegion(region, onlyEmpty)
    } catch (e: Exception) {
        AppLogger.error("Schneaggguess pool ${region.id} not refreshed: ${e.message}", tag = "schneaggguess_pool_failed", error = e)
        null
    }

    /** Null when the region was left as it is (already filled at startup, or Mapillary not answering). */
    internal fun refreshRegion(region: SchneaggguessRegion, onlyEmpty: Boolean): PoolRefresh? {
        val stored = photoRepository.findByRegionId(region.id)
        if (onlyEmpty && stored.isNotEmpty()) return null

        val now = clock.now()
        if (stored.isNotEmpty()) photoUpdates.forgetSeenBefore(region.id, now - SchneaggguessSeen.MEMORY)
        // When Mapillary can't say which photos still exist, the pool stays as it is until next week
        val published = if (stored.isEmpty()) stored else keepPublished(stored, now) ?: return null
        val target = targetPoolSize(region)
        val search = searchNewImages(region, published, target)
        val change = planPool(published, search.found.shuffled(random), target)

        if (change.removed.isNotEmpty()) photoRepository.deleteAll(change.removed)
        if (change.added.isNotEmpty()) photoRepository.saveAll(newPhotos(change.added, region.id, now))

        return PoolRefresh(
            regionId = region.id,
            size = published.size - change.removed.size + change.added.size,
            target = target,
            added = change.added.size,
            removed = change.removed.size,
            searches = search.searches,
        )
    }

    /** URLs live about 30 days and this runs every 7, so a game start normally needs no Mapillary call (S3). */
    private fun keepPublished(stored: List<SchneaggguessPhoto>, now: Instant): List<SchneaggguessPhoto>? {
        val urls = mapillaryClient.photoUrls(stored.map { it.imageId }) ?: return null
        val [published, gone] = stored.partition { it.imageId in urls }
        if (gone.isNotEmpty()) photoRepository.deleteAll(gone)
        photoUpdates.storeUrls(published.associate { it.id to urls.getValue(it.imageId) }, checkedAt = now)
        return published
    }

    /** A photo Mapillary gives no URL for right now gets one at its first game. */
    private fun newPhotos(images: List<MapillaryImage>, regionId: String, now: Instant): List<SchneaggguessPhoto> {
        val urls = mapillaryClient.photoUrls(images.map { it.imageId }).orEmpty()
        return images.map { it.toPhoto(regionId, now, urls[it.imageId]) }
    }

    /**
     * Searches random spots of the region until it holds [target] panoramas, or until it is full and
     * searches that found photos stopped bringing new panoramas, or until searches stop bringing anything
     * usable, or the run's budget is used up. A photo is usable while its ~200 m cell is not full.
     */
    private fun searchNewImages(region: SchneaggguessRegion, pool: List<SchneaggguessPhoto>, target: Int): SearchResult {
        val known = pool.mapTo(HashSet()) { it.imageId }
        val found = LinkedHashMap<String, MapillaryImage>()
        val panoramas = CellCounter()
        val photos = CellCounter()
        pool.forEach { photo ->
            val cell = cellOf(LatLong(photo.lat, photo.long))
            if (photo.panorama) panoramas.tryAdd(cell)
            photos.tryAdd(cell)
        }

        var searches = 0
        var searchesWithoutPanorama = 0
        var searchesWithoutAnything = 0
        fun done() = panoramas.usable >= target ||
            (photos.usable >= target && searchesWithoutPanorama >= MAX_SEARCHES_WITHOUT_PANORAMA) ||
            searchesWithoutAnything >= MAX_FRUITLESS_SEARCHES ||
            searches >= SEARCHES_PER_RUN

        while (!done()) {
            val box = randomSearchBox(region) ?: break
            val images = mapillaryClient.searchImages(box, SEARCH_LIMIT) ?: break
            searches++

            var newPanorama = false
            var newPhoto = false
            images.filter { it.imageId !in known && it.imageId !in found && region.accepts(it.position) }.forEach { image ->
                found[image.imageId] = image
                val cell = cellOf(image.position)
                if (image.panorama && panoramas.tryAdd(cell)) newPanorama = true
                if (photos.tryAdd(cell)) newPhoto = true
            }
            // An empty spot (mountains, lakes) says nothing about how many panoramas the region still has
            if (images.isNotEmpty()) searchesWithoutPanorama = if (newPanorama) 0 else searchesWithoutPanorama + 1
            searchesWithoutAnything = if (newPanorama || newPhoto) 0 else searchesWithoutAnything + 1
        }
        return SearchResult(found.values.toList(), searches)
    }

    /** Photos per ~200 m cell, counting up to the cell's limit. */
    private class CellCounter {
        private val perCell = HashMap<PhotoCell, Int>()
        var usable = 0
            private set

        fun tryAdd(cell: PhotoCell): Boolean {
            val count = perCell[cell] ?: 0
            if (count >= MAX_PHOTOS_PER_CELL) return false
            perCell[cell] = count + 1
            usable++
            return true
        }
    }

    /** Around a populated place for the huge regions (most random points there are sea or wilderness). */
    private fun randomSearchBox(region: SchneaggguessRegion): GeoBounds? {
        val [long, lat] = region.samplePoints.randomOrNull(random)
            ?: region.outline?.let { randomPointIn(it) }?.let { listOf(it.long, it.lat) }
            ?: return null
        return GeoBounds(
            south = (lat - SEARCH_BOX_HALF_DEGREES).coerceAtLeast(-90.0),
            west = (long - SEARCH_BOX_HALF_DEGREES).coerceAtLeast(-180.0),
            north = (lat + SEARCH_BOX_HALF_DEGREES).coerceAtMost(90.0),
            east = (long + SEARCH_BOX_HALF_DEGREES).coerceAtMost(180.0),
        )
    }

    private fun randomPointIn(outline: List<List<List<List<Double>>>>): LatLong? {
        (val south, val west, val north, val east) = GeoUtils.boundsOf(outline)
        return generateSequence {
            LatLong(lat = random.nextDouble(south, north), long = random.nextDouble(west, east))
        }.take(MAX_RANDOM_POINT_TRIES).firstOrNull { GeoUtils.contains(outline, it) }
    }

    private fun SchneaggguessRegion.accepts(position: LatLong): Boolean =
        outline?.let { GeoUtils.contains(it, position) } ?: true

    private fun MapillaryImage.toPhoto(regionId: String, now: Instant, url: MapillaryClient.PhotoUrl?) = SchneaggguessPhoto(
        regionId = regionId,
        imageId = imageId,
        lat = position.lat,
        long = position.long,
        photographer = photographer,
        panorama = panorama,
        compassAngle = compassAngle,
        addedAt = now,
        lastCheckedAt = now,
        url = url?.url,
        urlExpiresAt = url?.expiresAt,
    )

    internal companion object {
        const val DEFAULT_POOL_SIZE = 300
        const val LARGE_POOL_SIZE = 1000

        // The daily uses up 5 photos a day, World and Europe need a big pool for variety
        val LARGE_POOL_REGIONS = setOf("world", "europe", DAILY_REGION_ID)

        const val MAX_PHOTOS_PER_CELL = 3
        const val SEARCHES_PER_RUN = 150
        const val MAX_FRUITLESS_SEARCHES = 15
        const val MAX_SEARCHES_WITHOUT_PANORAMA = 10
        const val PARALLEL_REGIONS = 4
        const val SEARCH_LIMIT = 1000

        // 0.02° x 0.02°: about 2 x 1.5 km in Vorarlberg, far below Mapillary's 0.01 square degrees
        const val SEARCH_BOX_HALF_DEGREES = 0.01
        const val MAX_RANDOM_POINT_TRIES = 1000

        fun targetPoolSize(region: SchneaggguessRegion): Int =
            if (region.id in LARGE_POOL_REGIONS) LARGE_POOL_SIZE else DEFAULT_POOL_SIZE
    }
}

internal class PoolChange(val removed: List<SchneaggguessPhoto>, val added: List<MapillaryImage>)

/**
 * The pool after a search: panoramas before normal photos, stored photos before found ones of the same
 * kind, at most [SchneaggguessPoolService.MAX_PHOTOS_PER_CELL] per cell, [target] in total. A stored
 * normal photo makes room for a new panorama.
 */
internal fun planPool(stored: List<SchneaggguessPhoto>, found: List<MapillaryImage>, target: Int): PoolChange {
    class Candidate(val position: LatLong, val panorama: Boolean, val stored: SchneaggguessPhoto?, val found: MapillaryImage?)

    val candidates = stored.map { Candidate(LatLong(it.lat, it.long), it.panorama, it, null) } +
        found.map { Candidate(it.position, it.panorama, null, it) }
    val photosPerCell = HashMap<PhotoCell, Int>()
    val chosen = candidates
        .sortedWith(compareByDescending<Candidate> { it.panorama }.thenBy { it.stored == null })
        .filter { candidate ->
            val cell = cellOf(candidate.position)
            val fits = (photosPerCell[cell] ?: 0) < SchneaggguessPoolService.MAX_PHOTOS_PER_CELL
            if (fits) photosPerCell.merge(cell, 1, Int::plus)
            fits
        }
        .take(target)

    val keptIds = chosen.mapNotNullTo(HashSet()) { it.stored?.id }
    return PoolChange(removed = stored.filter { it.id !in keptIds }, added = chosen.mapNotNull { it.found })
}

private data class PhotoCell(val row: Long, val column: Long)

// 200 m north-south; east-west the cells get as wide in degrees as needed to stay about 200 m
private const val CELL_HEIGHT_DEGREES = 200.0 / 111_320.0
private const val MIN_COSINE = 0.01

private fun cellOf(position: LatLong): PhotoCell {
    val row = floor(position.lat / CELL_HEIGHT_DEGREES).toLong()
    val rowLatitude = Math.toRadians((row + 0.5) * CELL_HEIGHT_DEGREES)
    val cellWidthDegrees = CELL_HEIGHT_DEGREES / cos(rowLatitude).coerceAtLeast(MIN_COSINE)
    return PhotoCell(row, floor(position.long / cellWidthDegrees).toLong())
}
