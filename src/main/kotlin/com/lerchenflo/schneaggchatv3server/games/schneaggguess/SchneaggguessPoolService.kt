package com.lerchenflo.schneaggchatv3server.games.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.MapillaryImage
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.DAILY_REGION_ID
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.PhotoContent
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.RegionLevel
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessSeen
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.AppLogger
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * Keeps a pool of Mapillary photos per region (docs/schneaggguess-plan.md, S1, S2, S7, S23, S26, S27, S32, S33):
 * games pick from the pool, so a start needs no search. Photos come from towns and villages, spread
 * evenly over the region. Photos with buildings come first, pure nature is only taken so that a region doesn't
 * disappear; of each kind panoramas come before normal photos. At most [MAX_PHOTOS_PER_CELL] photos per ~200 m, so a street doesn't come back again and again.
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
        val failedRegionIds = ConcurrentLinkedQueue<String>()
        try {
            logStart()
            // A busy search takes seconds; a few regions side by side stay far below Mapillary's limit
            Executors.newFixedThreadPool(PARALLEL_REGIONS, Thread.ofVirtual().name("schneaggguess-pool-", 0).factory()).use { executor ->
                regionService.regions.forEach { region ->
                    executor.execute {
                        try {
                            val result = refreshRegion(region, onlyEmpty)
                            if (result != null) results.add(result)
                            // At startup null means already filled, in the weekly run that Mapillary didn't answer
                            else if (!onlyEmpty) failedRegionIds.add(region.id)
                        } catch (e: Exception) {
                            failedRegionIds.add(region.id)
                            AppLogger.error("Schneaggguess pool ${region.id} not refreshed: ${e.message}", tag = "schneaggguess_pool_failed", error = e)
                        }
                    }
                }
            }
        } finally {
            refreshing.set(false)
        }
        logOutcome(results.toList(), failedRegionIds.toList(), clock.now() - started)
    }

    internal data class PoolRefresh(val regionId: String, val size: Int, val target: Int, val added: Int, val removed: Int, val searches: Int)

    /** The fill runs either way: the check can also fail because of a short outage. */
    private fun logStart() {
        if (mapillaryClient.tokenWorks()) AppLogger.info("Mapillary token works, Schneaggguess photo fill started")
        else AppLogger.warn("Mapillary token is set but its check failed, Schneaggguess photo fill started anyway", tag = "schneaggguess_pool_token_check_failed")
    }

    /** Exactly one line per run: finished, incomplete or FAILED. */
    private fun logOutcome(results: List<PoolRefresh>, failedRegionIds: List<String>, took: Duration) {
        val summary = poolSummary(results, failedRegionIds, took)
        when (outcomeOf(results, failedRegionIds)) {
            PoolOutcome.FINISHED -> AppLogger.success("Schneaggguess photo pools finished: $summary")
            PoolOutcome.INCOMPLETE -> AppLogger.warn("Schneaggguess photo pools incomplete: $summary", tag = "schneaggguess_pool_incomplete")
            PoolOutcome.FAILED -> AppLogger.error("Schneaggguess photo pools FAILED: $summary", tag = "schneaggguess_pool_failed")
        }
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
        val ground = SchneaggguessPhotoGround(region, regionService.settlementsOf(region))
        // A new seed file can move the outlines
        val [usable, unwanted] = published.partition { ground.accepts(it.position()) && it.photographer !in HIDDEN_PHOTOGRAPHERS }
        val search = searchNewImages(ground, usable, target)
        val [change, contents] = planWithRecognition(usable, search.found.shuffled(random), target, ground.areaMeters)

        val removed = unwanted + change.removed
        if (removed.isNotEmpty()) photoRepository.deleteAll(removed)
        if (change.added.isNotEmpty()) photoRepository.saveAll(newPhotos(change.added, contents, region.id, now))

        return PoolRefresh(
            regionId = region.id,
            size = published.size - removed.size + change.added.size,
            target = target,
            added = change.added.size,
            removed = removed.size,
            searches = search.searches,
        )
    }

    /**
     * [planPool] with what Mapillary recognised in the photos, and without ski slopes. Asking is slow, so only the chosen photos are
     * asked, as if they had buildings. Others take the place of those without and are asked in turn, until every chosen one is known
     * or [RECOGNISED_PER_PHOTO] times the [target] were asked. When Mapillary doesn't answer, the photos not asked yet stay unknown.
     *
     * @return the change, and what is known about the found photos by their id
     * Keywords: plan, pool, recognition, building, nature, ski slope, budget
     */
    private fun planWithRecognition(
        stored: List<SchneaggguessPhoto>,
        found: List<MapillaryImage>,
        target: Int,
        areaMeters: Double,
    ): Pair<PoolChange, Map<String, PhotoContent>> {
        val contents = HashMap<String, PhotoContent>()
        var candidates = found
        while (true) {
            val change = planPool(stored, candidates, target, areaMeters) { contents[it.imageId] ?: PhotoContent.BUILDINGS }
            val unasked = change.added.map { it.imageId }.filter { it !in contents }
            if (unasked.isEmpty()) return change to contents

            val budget = target * RECOGNISED_PER_PHOTO - contents.size
            if (budget <= 0) {
                candidates = candidates.filter { it.imageId in contents }
                continue
            }
            val slopes = HashSet<String>()
            for (batch in unasked.take(budget).chunked(MapillaryClient.MAX_IDS_PER_RECOGNITION_CALL)) {
                val recognised = mapillaryClient.recognise(batch)
                if (recognised == null) {
                    candidates.forEach { contents.putIfAbsent(it.imageId, PhotoContent.UNKNOWN) }
                    break
                }
                batch.associateWithTo(contents) { recognised[it]?.content ?: PhotoContent.UNKNOWN }
                recognised.filterValues { it.isSkiSlope }.keys.let(slopes::addAll)
            }
            candidates = candidates.filter { it.imageId !in slopes }
        }
    }

    /** URLs live about 30 days and this runs every 7, so a game start normally needs no Mapillary call (S3). */
    private fun keepPublished(stored: List<SchneaggguessPhoto>, now: Instant): List<SchneaggguessPhoto>? {
        val urls = mapillaryClient.photoUrls(stored.map { it.imageId }, retry = true) ?: return null
        val [published, gone] = stored.partition { it.imageId in urls }
        if (gone.isNotEmpty()) photoRepository.deleteAll(gone)
        photoUpdates.storeUrls(published.associate { it.id to urls.getValue(it.imageId) }, checkedAt = now)
        return published
    }

    /** A photo Mapillary gives no URL for right now gets one at its first game. */
    private fun newPhotos(images: List<MapillaryImage>, contents: Map<String, PhotoContent>, regionId: String, now: Instant): List<SchneaggguessPhoto> {
        val urls = mapillaryClient.photoUrls(images.map { it.imageId }, retry = true).orEmpty()
        return images.map { it.toPhoto(contents.getValue(it.imageId), regionId, now, urls[it.imageId]) }
    }

    private class SearchArea(val cell: GridCell, val spots: ArrayDeque<LatLong>) {
        var searches = 0
    }

    /**
     * Searches every area of the region once, then goes on with the emptiest ones until the region holds [FOUND_PER_PHOTO] times
     * [target] panoramas, because many of them turn out to show nature; or until it has as many photos and searches that found photos stopped bringing new
     * panoramas, or until every spot was searched or the run's budget is used up. A photo is usable while
     * its ~200 m cell is not full.
     */
    private fun searchNewImages(ground: SchneaggguessPhotoGround, pool: List<SchneaggguessPhoto>, target: Int): SearchResult {
        val known = pool.mapTo(HashSet()) { it.imageId }
        val found = LinkedHashMap<String, MapillaryImage>()
        val panoramas = CellCounter()
        val photos = CellCounter()
        val photosPerArea = HashMap<GridCell, Int>()

        /** True when the photo is a usable new panorama. */
        fun addToCounts(position: LatLong, panorama: Boolean): Boolean {
            val cell = gridCellOf(position, CELL_METERS)
            if (photos.tryAdd(cell)) photosPerArea.merge(ground.areaOf(position), 1, Int::plus)
            return panorama && panoramas.tryAdd(cell)
        }
        pool.forEach { addToCounts(it.position(), it.panorama) }

        val areas = ground.searchSpots().map { (cell, spots) -> SearchArea(cell, ArrayDeque(spots.shuffled(random))) }.shuffled(random)
        var searches = 0
        var failedInARow = 0
        var searchesWithoutPanorama = 0
        val wanted = target * FOUND_PER_PHOTO
        fun enough() = panoramas.usable >= wanted ||
            (photos.usable >= wanted && searchesWithoutPanorama >= MAX_SEARCHES_WITHOUT_PANORAMA)

        while (searches < SEARCHES_PER_RUN && failedInARow < MAX_FAILED_SEARCHES_IN_A_ROW) {
            val area = areas.filter { it.spots.isNotEmpty() }
                .minWithOrNull(compareBy({ it.searches }, { photosPerArea[it.cell] ?: 0 })) ?: break
            if (area.searches > 0 && enough()) break

            val images = mapillaryClient.searchImages(ground.searchBoxAround(area.spots.removeFirst()), SEARCH_LIMIT)
            area.searches++
            searches++
            if (images == null) {
                failedInARow++
                continue
            }
            failedInARow = 0

            val new = images.filter {
                it.imageId !in known && it.imageId !in found && it.photographer !in HIDDEN_PHOTOGRAPHERS && ground.accepts(it.position)
            }
            found += new.associateBy { it.imageId }
            val newPanoramas = new.count { addToCounts(it.position, it.panorama) }
            // An empty spot says nothing about how many panoramas the region still has
            if (images.isNotEmpty()) searchesWithoutPanorama = if (newPanoramas > 0) 0 else searchesWithoutPanorama + 1
        }
        return SearchResult(found.values.toList(), searches)
    }

    /** Photos per ~200 m cell, counting up to the cell's limit. */
    private class CellCounter {
        private val perCell = HashMap<GridCell, Int>()
        var usable = 0
            private set

        fun tryAdd(cell: GridCell): Boolean {
            val count = perCell[cell] ?: 0
            if (count >= MAX_PHOTOS_PER_CELL) return false
            perCell[cell] = count + 1
            usable++
            return true
        }
    }

    private fun MapillaryImage.toPhoto(content: PhotoContent, regionId: String, now: Instant, url: MapillaryClient.PhotoUrl?) = SchneaggguessPhoto(
        regionId = regionId,
        imageId = imageId,
        lat = position.lat,
        long = position.long,
        photographer = photographer,
        panorama = panorama,
        compassAngle = compassAngle,
        content = content,
        addedAt = now,
        lastCheckedAt = now,
        url = url?.url,
        urlExpiresAt = url?.expiresAt,
    )

    internal companion object {
        const val DEFAULT_POOL_SIZE = 300
        const val LARGE_POOL_SIZE = 1000

        // World and continents need a big pool for variety
        val LARGE_POOL_LEVELS = setOf(RegionLevel.WORLD, RegionLevel.CONTINENT)

        // A big advertising banner covers the lower part of their panoramas
        val HIDDEN_PHOTOGRAPHERS = setOf("trekviewed")

        const val MAX_PHOTOS_PER_CELL = 3
        const val CELL_METERS = 200.0

        // Enough for every area of the World (about 400) and some second tries
        const val SEARCHES_PER_RUN = 500
        const val MAX_SEARCHES_WITHOUT_PANORAMA = 10

        // A third of the photos of the World and 45 % of Austria's show buildings (2026-12-31)
        const val FOUND_PER_PHOTO = 3
        const val RECOGNISED_PER_PHOTO = 4
        const val MAX_FAILED_SEARCHES_IN_A_ROW = 3
        const val PARALLEL_REGIONS = 4
        const val SEARCH_LIMIT = 1000

        fun targetPoolSize(region: SchneaggguessRegion): Int =
            // The daily uses up 5 photos a day
            if (region.level in LARGE_POOL_LEVELS || region.id == DAILY_REGION_ID) LARGE_POOL_SIZE else DEFAULT_POOL_SIZE
    }
}

internal enum class PoolOutcome { FINISHED, INCOMPLETE, FAILED }

/** FAILED when no refreshed region has a photo, INCOMPLETE when some regions got none or could not be refreshed. */
internal fun outcomeOf(results: List<SchneaggguessPoolService.PoolRefresh>, failedRegionIds: List<String>): PoolOutcome = when {
    failedRegionIds.isEmpty() && results.all { it.size > 0 } -> PoolOutcome.FINISHED
    results.none { it.size > 0 } -> PoolOutcome.FAILED
    else -> PoolOutcome.INCOMPLETE
}

internal fun poolSummary(results: List<SchneaggguessPoolService.PoolRefresh>, failedRegionIds: List<String>, took: Duration): String {
    if (results.isEmpty() && failedRegionIds.isEmpty()) return "every region already has photos, nothing to do"
    val notListed = results.filter { it.size < SchneaggguessService.MIN_LISTED_POOL_SIZE }.sortedBy { it.regionId }
    return "${results.size} regions, ${results.sumOf { it.size }} photos " +
        "(+${results.sumOf { it.added }} -${results.sumOf { it.removed }}), ${results.sumOf { it.searches }} searches, ${took.inWholeMinutes} min" +
        (if (notListed.isEmpty()) "" else "; too few photos to be listed: ${notListed.joinToString { "${it.regionId} ${it.size}" }}") +
        (if (failedRegionIds.isEmpty()) "" else "; not refreshed: ${failedRegionIds.sorted().joinToString()}")
}

internal class PoolChange(val removed: List<SchneaggguessPhoto>, val added: List<MapillaryImage>)

/**
 * The pool after a search, [target] photos in total: by [PhotoContent], of each kind panoramas before normal photos, and of those
 * one per area, then a second one per area and so on, stored photos before found ones. Nature only fills up to
 * [SchneaggguessService.MIN_LISTED_POOL_SIZE], so that a region is still listed (S33). At most
 * [SchneaggguessPoolService.MAX_PHOTOS_PER_CELL] per ~200 m. Stored photos make room for better ones and for areas with fewer photos.
 *
 * @param contentOf what a found photo shows
 * Keywords: plan, pool, choose, photos, building, nature, panorama, area, spread
 */
internal fun planPool(
    stored: List<SchneaggguessPhoto>,
    found: List<MapillaryImage>,
    target: Int,
    areaMeters: Double,
    contentOf: (MapillaryImage) -> PhotoContent,
): PoolChange {
    class Candidate(val position: LatLong, val content: PhotoContent, val panorama: Boolean, val stored: SchneaggguessPhoto?, val found: MapillaryImage?)

    val bestKindFirst = compareBy<Candidate> { it.content }.thenByDescending { it.panorama }
    val candidates = stored.map { Candidate(it.position(), it.content, it.panorama, it, null) } +
        found.map { Candidate(it.position, contentOf(it), it.panorama, null, it) }
    val photosPerCell = HashMap<GridCell, Int>()
    val photosPerArea = HashMap<GridCell, Int>()
    val [nature, others] = candidates
        .sortedWith(bestKindFirst.thenBy { it.stored == null })
        .filter { candidate ->
            val cell = gridCellOf(candidate.position, SchneaggguessPoolService.CELL_METERS)
            val fits = (photosPerCell[cell] ?: 0) < SchneaggguessPoolService.MAX_PHOTOS_PER_CELL
            if (fits) photosPerCell.merge(cell, 1, Int::plus)
            fits
        }
        .map { candidate ->
            val area = gridCellOf(candidate.position, areaMeters)
            val placeInArea = photosPerArea[area] ?: 0
            photosPerArea[area] = placeInArea + 1
            candidate to placeInArea
        }
        .sortedWith(compareBy(bestKindFirst) { candidate: Pair<Candidate, Int> -> candidate.first }.thenBy { it.second })
        .map { it.first }
        .partition { it.content == PhotoContent.NATURE }
    val chosen = others.take(target).let { it + nature.take((minOf(target, SchneaggguessService.MIN_LISTED_POOL_SIZE) - it.size).coerceAtLeast(0)) }

    val keptIds = chosen.mapNotNullTo(HashSet()) { it.stored?.id }
    return PoolChange(removed = stored.filter { it.id !in keptIds }, added = chosen.mapNotNull { it.found })
}

private fun SchneaggguessPhoto.position() = LatLong(lat, long)
