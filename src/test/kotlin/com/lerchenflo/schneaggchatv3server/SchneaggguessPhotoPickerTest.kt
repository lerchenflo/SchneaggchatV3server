package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.MapillaryClient.PhotoUrl
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoPicker
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoUpdates
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.PhotoContent
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessPhoto
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** The photo choice of one game, above all the distance between its photos (docs/schneaggguess-plan.md, S15, S28). */
class SchneaggguessPhotoPickerTest {

    private val now = Instant.fromEpochSeconds(1_800_000_000)
    private val mapillary = mockk<MapillaryClient>()
    private val picker = SchneaggguessPhotoPicker(mapillary, mockk<SchneaggguessPhotoUpdates>(relaxed = true), schneaggguessTestRegions)
        .apply { random = Random(7) }

    private fun photo(id: String, lat: Double, long: Double, regionId: String, hasUrl: Boolean = true) = SchneaggguessPhoto(
        regionId = regionId, imageId = id, lat = lat, long = long, photographer = "anna", panorama = true, compassAngle = null,
        addedAt = now, lastCheckedAt = now,
        url = if (hasUrl) "https://cdn.example/$id.jpg" else null, urlExpiresAt = if (hasUrl) now + 20.days else null,
    )

    /** [count] photos in a row to the east, about 300 m apart. */
    private fun row(prefix: String, count: Int, lat: Double, long: Double, regionId: String, hasUrl: Boolean = true) =
        (0 until count).map { photo("$prefix$it", lat, long + it * 0.004, regionId, hasUrl) }

    private fun pick(pool: List<SchneaggguessPhoto>, usedIds: Set<String> = emptySet(), count: Int = 5) = picker.pick(
        pool = pool, now = now, usedLatelyBefore = now - 30.days, lastUsed = { if (it.imageId in usedIds) now - 1.days else null },
        count = count,
    )?.map { it.photo.imageId }

    @Test
    fun `a World game never shows one city twice`() {
        // 10 cities, about 1,700 km from one to the next, with 10 photos each
        val pool = (0 until 10).flatMap { city -> row("${'a' + city}", 10, lat = 40.0, long = -90.0 + city * 20, regionId = "world") }

        repeat(20) {
            val cities = assertNotNull(pick(pool)).map { it.first() }
            assertEquals(5, cities.toSet().size, "$cities")
        }
    }

    @Test
    fun `a World pool with a single city still makes a game`() {
        val pool = row("a", 10, lat = 40.0, long = -90.0, regionId = "world")

        assertEquals(5, assertNotNull(pick(pool)).toSet().size)
    }

    @Test
    fun `unused photos close together win over used ones far away`() {
        val unused = row("new", 5, lat = 47.4130, long = 9.7300, regionId = "AT-8")
        val used = (0 until 20).map { photo("used$it", 47.20 + it * 0.02, 9.80, "AT-8") }

        assertEquals(unused.map { it.imageId }.toSet(), pick(used + unused, usedIds = used.map { it.imageId }.toSet())?.toSet())
    }

    @Test
    fun `nature comes last, also when the others are normal photos close together`() {
        fun List<SchneaggguessPhoto>.showing(content: PhotoContent, panorama: Boolean) = map { it.copy(content = content, panorama = panorama) }
        val buildings = row("house", 3, lat = 47.4130, long = 9.7300, regionId = "AT-8").showing(PhotoContent.BUILDINGS, panorama = false)
        val unknown = row("unknown", 2, lat = 47.4200, long = 9.7300, regionId = "AT-8").showing(PhotoContent.UNKNOWN, panorama = false)
        val nature = (0 until 20).map { photo("nature$it", 47.20 + it * 0.02, 9.80, "AT-8") }.showing(PhotoContent.NATURE, panorama = true)

        assertEquals((buildings + unknown).map { it.imageId }.toSet(), pick(nature + unknown + buildings)?.toSet())
    }

    @Test
    fun `every photo without a URL is asked once, however often the distance is lowered`() {
        val pool = row("a", 30, lat = 47.4130, long = 9.6500, regionId = "AT-8", hasUrl = false)
        val asked = mutableListOf<String>()
        // Mapillary no longer publishes any of them
        every { mapillary.photoUrls(any()) } answers {
            asked += firstArg<Collection<String>>()
            emptyMap()
        }

        assertNull(pick(pool))
        assertEquals(pool.map { it.imageId }.sorted(), asked.sorted())
    }

    @Test
    fun `a photo that is gone is replaced by the next one`() {
        val pool = row("a", 6, lat = 47.4130, long = 9.7300, regionId = "AT-8", hasUrl = false)
        every { mapillary.photoUrls(any()) } answers {
            firstArg<Collection<String>>().filter { it != "a3" }.associateWith { PhotoUrl("https://cdn.example/$it.jpg", now + 30.days) }
        }

        assertEquals(setOf("a0", "a1", "a2", "a4", "a5"), pick(pool)?.toSet())
    }

    @Test
    fun `a duel gets ten photos or none`() {
        assertEquals(10, pick(row("a", 12, lat = 47.4130, long = 9.7300, regionId = "AT-8"), count = 10)?.toSet()?.size)
        assertNull(pick(row("a", 9, lat = 47.4130, long = 9.7300, regionId = "AT-8"), count = 10))
    }

    @Test
    fun `an empty pool makes no game and asks nobody`() {
        assertNull(pick(emptyList()))
        verify(exactly = 0) { mapillary.photoUrls(any()) }
    }
}
