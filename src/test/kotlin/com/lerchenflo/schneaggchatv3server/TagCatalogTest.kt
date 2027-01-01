package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.tags.TagCatalog
import com.lerchenflo.schneaggchatv3server.tags.TagSeedService
import com.lerchenflo.schneaggchatv3server.tags.model.Tag
import com.lerchenflo.schneaggchatv3server.tags.model.TagGroupRules
import com.lerchenflo.schneaggchatv3server.tags.model.TagNames
import com.lerchenflo.schneaggchatv3server.tags.withMissingNames
import com.lerchenflo.schneaggchatv3server.util.Json
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import org.springframework.core.io.ClassPathResource
import tools.jackson.core.type.TypeReference
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

/** Depth rule of the catalog (docs/done/TAG_BRANCHES_PLAN.md: group -> branch -> tag) and the seed layout. */
class TagCatalogTest {

    private val now = Clock.System.now()
    private val creator = ObjectId()

    private fun entry(id: String, parentId: String?, group: TagGroupRules? = null) = Tag(
        id = id, parentId = parentId, nameEn = id, group = group,
        version = 1, createdBy = creator, createdAt = now, updatedAt = now,
    )

    private fun group(id: String) = entry(id, null, TagGroupRules())

    @Test
    fun `depth counts the levels below the group`() {
        val catalog = TagCatalog(listOf(
            group("sport"),
            entry("winter", "sport"),
            entry("skiing", "winter"),
            entry("chess", "sport"),
            entry("too-deep", "skiing"),
            entry("orphan", "gone"),
            entry("loop-a", "loop-b"),
            entry("loop-b", "loop-a"),
        ))
        assertEquals(0, catalog.depthOf("sport"))
        assertEquals(1, catalog.depthOf("winter"))
        assertEquals(2, catalog.depthOf("skiing"))
        assertEquals(3, catalog.depthOf("too-deep"))
        assertNull(catalog.depthOf("unknown"))
        assertNull(catalog.depthOf("orphan"), "parent not in the catalog")
        assertNull(catalog.depthOf("loop-a"), "cyclic chain")
        assertTrue(catalog.isBranch("winter"))
        assertFalse(catalog.isBranch("chess"), "a leaf directly below the group")
        assertFalse(catalog.isBranch("sport"), "a group")
        assertFalse(catalog.isBranch("skiing"), "an entry below a branch, even with children")
    }

    @Test
    fun `fits below only within group, branch, tag`() {
        val catalog = TagCatalog(listOf(
            group("sport"),
            entry("winter", "sport"),
            entry("skiing", "winter"),
            entry("chess", "sport"),
        ))
        assertEquals(2, catalog.heightOf("sport"))
        assertEquals(1, catalog.heightOf("winter"))
        assertEquals(0, catalog.heightOf("chess"))
        assertEquals(0, catalog.heightOf("unknown"))

        assertTrue(catalog.fitsBelow("sport"), "a tag below a group")
        assertTrue(catalog.fitsBelow("winter"), "a tag below a branch")
        assertTrue(catalog.fitsBelow("chess"), "a leaf below a leaf of the group makes it a branch")
        assertFalse(catalog.fitsBelow("skiing"), "below a branch's tag")
        assertTrue(catalog.fitsBelow("sport", catalog.heightOf("winter")), "a branch directly below a group")
        assertFalse(catalog.fitsBelow("chess", catalog.heightOf("winter")), "a branch below a tag")
        assertFalse(catalog.fitsBelow("unknown"))
    }

    @Test
    fun `stored entries only take the names they lack from the seed`() {
        val seed = TagNames("Hiking", "Wandern", "Escursionismo", "Wandra")
        val stored = entry("hiking", "outdoor").copy(nameEn = "Hiking", nameDe = "Wandern", nameIt = "Escursionismo")

        assertEquals(stored.copy(nameDeAt = "Wandra"), stored.withMissingNames(seed))
        assertEquals(
            stored.copy(nameIt = "Trekking", nameDeAt = "Wandra"),
            stored.copy(nameIt = "Trekking").withMissingNames(seed),
            "an admin's translation stays",
        )
        assertEquals(
            stored.copy(nameDeAt = "Wandra"),
            stored.copy(nameDe = null, nameIt = null).withMissingNames(seed),
            "all missing names at once",
        )
        assertNull(stored.copy(nameDeAt = "Wandara").withMissingNames(seed), "nothing missing")
        assertNull(stored.copy(nameEn = "Trail walks").withMissingNames(seed), "renamed in English")
        assertNull(stored.copy(nameDe = "Bergwandern").withMissingNames(seed), "renamed in German")
        assertNull(stored.withMissingNames(seed.copy(nameDeAt = null)), "the seed has no name either")
    }

    @Test
    fun `seed has its branches and nothing deeper`() {
        val seeds = ClassPathResource("seed/tags.json").inputStream.use {
            Json.mapper.readValue(it, object : TypeReference<List<TagSeedService.TagSeed>>() {})
        }
        val catalog = TagCatalog(seeds.map { entry(it.id, it.parentId, it.group) })

        assertEquals(176, seeds.size)
        assertEquals(176, seeds.map { it.id }.toSet().size, "unique ids")
        assertEquals(20, catalog.groups.size)
        assertFalse(catalog.groups.any { it.id == "winter-sports" }, "Wintersport is no group any more")

        seeds.forEach { seed ->
            val depth = catalog.depthOf(seed.id)
            assertTrue(depth != null && depth <= TagCatalog.MAX_TAG_DEPTH, "'${seed.id}' depth $depth")
        }

        val branches = seeds.filter { catalog.isBranch(it.id) }
        assertEquals(
            mapOf<String?, Set<String>>(
                "sport" to setOf("ball-sports", "winter-sports", "water-sports", "mountain-sports", "fitness-endurance", "cycling"),
                "motor" to setOf("motorcycling"),
                "music" to setOf("making-music"),
                "work" to setOf("trades"),
            ),
            branches.groupBy({ it.parentId }, { it.id }).mapValues { it.value.toSet() },
        )
        assertTrue(branches.all { it.group == null }, "branches have no group rules")
        assertEquals(
            setOf("skiing", "snowboarding", "ski-touring", "cross-country-skiing", "ice-skating", "sledding", "ice-hockey"),
            catalog.children("winter-sports").map { it.id }.toSet(),
        )
        assertTrue("skiing" in catalog.subtreeIds(setOf("winter-sports")), "a branch matches its tags")
        assertEquals(emptyList<String>(), catalog.children("sport").filter { !catalog.isBranch(it.id) }.map { it.id }, "no loose tags in Sport")
        assertEquals(
            setOf("hiking", "camping", "fishing", "hunting", "gardening"),
            catalog.children("outdoor").map { it.id }.toSet(),
        )
    }
}
