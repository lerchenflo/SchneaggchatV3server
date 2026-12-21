package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessRegionService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.RegionLevel
import com.lerchenflo.schneaggchatv3server.repository.SchneaggguessPhotoRepository
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** GET /games/schneaggguess/regions (docs/schneaggguess-plan.md, S7, S14). */
class SchneaggguessRegionsTest {

    private val photoRepository = mockk<SchneaggguessPhotoRepository>()
    private val service = SchneaggguessService(SchneaggguessRegionService(), photoRepository)

    private fun poolSizes(vararg sizes: Pair<String, Long>) {
        val byRegion = sizes.toMap()
        every { photoRepository.countByRegionId(any()) } answers { byRegion[firstArg()] ?: 0 }
    }

    @Test
    fun `only regions with at least 100 photos are listed`() {
        poolSizes("world" to 150, "europe" to 99, "AT-8" to 100)

        val regions = assertNotNull(service.regions(knownVersion = null).regions)

        assertEquals(listOf("world", "AT-8"), regions.map { it.id })
        val world = regions.first()
        assertNull(world.outline)
        assertNull(world.parentId)
        assertEquals(RegionLevel.WORLD, world.level)
        val vorarlberg = regions.last()
        assertEquals("AT", vorarlberg.parentId)
        assertEquals("Vorarlberg", vorarlberg.names.de)
        assertEquals(99_491, vorarlberg.diagonalMeters)
    }

    @Test
    fun `an app with the current version gets no regions`() {
        poolSizes("AT-8" to 500)
        val current = service.regions(knownVersion = null).version

        val answer = service.regions(knownVersion = current)

        assertEquals(current, answer.version)
        assertNull(answer.regions)
        assertNotNull(service.regions(knownVersion = "0123456789abcdef").regions)
    }

    @Test
    fun `the version changes when a region gets listed`() {
        poolSizes("AT-8" to 500)
        val before = service.regions(knownVersion = null).version

        poolSizes("AT-8" to 500, "AT-8-80301" to 120)

        assertNotEquals(before, service.regions(knownVersion = before).version)
        assertEquals(2, service.regions(knownVersion = before).regions?.size)
    }
}
