package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.user.notificationareas.NotificationAreaRules
import com.lerchenflo.schneaggchatv3server.user.usermodel.AreaFeature
import com.lerchenflo.schneaggchatv3server.user.usermodel.NotificationArea
import com.lerchenflo.schneaggchatv3server.util.ValidationUtils
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The "near a place" rule (docs/done/LOCATION_NOTIFICATIONS_SERVER_PLAN.md section 2) and the area checks. */
class NotificationAreaRulesTest {

    /** Points as (long, lat), like x/y on the map. */
    private fun poly(vararg xy: Pair<Double, Double>) = xy.map { (x, y) -> LatLong(lat = y, long = x) }
    private fun at(x: Double, y: Double) = LatLong(lat = y, long = x)

    private val square = poly(0.0 to 0.0, 2.0 to 0.0, 2.0 to 2.0, 0.0 to 2.0)
    private val farSquare = poly(10.0 to 10.0, 12.0 to 10.0, 12.0 to 12.0, 10.0 to 12.0)

    private fun area(
        polygon: List<LatLong> = square,
        name: String? = null,
        enabled: Boolean = true,
        features: Set<AreaFeature> = setOf(AreaFeature.RADAR, AreaFeature.EVENTS),
        id: String = "a",
    ) = NotificationArea(id = id, name = name, polygon = polygon, enabled = enabled, features = features)

    @Test
    fun `inside, outside, edge and vertex`() {
        assertTrue(NotificationAreaRules.inside(at(1.0, 1.0), square))
        assertFalse(NotificationAreaRules.inside(at(3.0, 1.0), square))
        assertFalse(NotificationAreaRules.inside(at(-0.5, 1.0), square))
        assertTrue(NotificationAreaRules.inside(at(1.0, 0.0), square), "on the bottom edge")
        assertTrue(NotificationAreaRules.inside(at(0.0, 1.0), square), "on the closing edge (last -> first)")
        assertTrue(NotificationAreaRules.inside(at(2.0, 2.0), square), "on a vertex")
    }

    @Test
    fun `concave shape leaves its notch out`() {
        val u = poly(0.0 to 0.0, 3.0 to 0.0, 3.0 to 3.0, 2.0 to 3.0, 2.0 to 1.0, 1.0 to 1.0, 1.0 to 3.0, 0.0 to 3.0)
        assertFalse(NotificationAreaRules.inside(at(1.5, 2.0), u))
        assertTrue(NotificationAreaRules.inside(at(0.5, 2.0), u))
        assertTrue(NotificationAreaRules.inside(at(1.5, 0.5), u))
    }

    @Test
    fun `self-crossing shape follows the even-odd rule`() {
        val bowTie = poly(0.0 to 0.0, 2.0 to 2.0, 2.0 to 0.0, 0.0 to 2.0)
        assertTrue(NotificationAreaRules.inside(at(0.3, 1.0), bowTie))
        assertTrue(NotificationAreaRules.inside(at(1.7, 1.0), bowTie))
        assertFalse(NotificationAreaRules.inside(at(1.0, 0.3), bowTie))
    }

    @Test
    fun `no area ticked for the feature reaches from everywhere`() {
        val inside = at(1.0, 1.0)
        val outside = at(5.0, 5.0)
        assertTrue(NotificationAreaRules.reaches(emptyList(), AreaFeature.RADAR, outside))
        val eventsOnly = listOf(area(features = setOf(AreaFeature.EVENTS)))
        assertTrue(NotificationAreaRules.reaches(eventsOnly, AreaFeature.RADAR, outside), "an EVENTS area does not limit radar")
        assertFalse(NotificationAreaRules.reaches(eventsOnly, AreaFeature.EVENTS, outside))
        assertTrue(NotificationAreaRules.reaches(eventsOnly, AreaFeature.EVENTS, inside))
        val noFeatures = listOf(area(features = emptySet()))
        assertTrue(NotificationAreaRules.reaches(noFeatures, AreaFeature.EVENTS, outside), "an area without ticks counts for nothing")
    }

    @Test
    fun `ticked areas all off is a pause`() {
        val off = listOf(area(enabled = false), area(polygon = farSquare, enabled = false, id = "b"))
        assertFalse(NotificationAreaRules.reaches(off, AreaFeature.RADAR, at(1.0, 1.0)))
        assertFalse(NotificationAreaRules.reaches(off, AreaFeature.RADAR, at(11.0, 11.0)))
        val oneOn = listOf(area(enabled = false), area(polygon = farSquare, id = "b"))
        assertFalse(NotificationAreaRules.reaches(oneOn, AreaFeature.RADAR, at(1.0, 1.0)))
        assertTrue(NotificationAreaRules.reaches(oneOn, AreaFeature.RADAR, at(11.0, 11.0)))
    }

    @Test
    fun `no place reaches everyone`() {
        val off = listOf(area(enabled = false))
        assertTrue(NotificationAreaRules.reaches(off, AreaFeature.EVENTS, null))
        assertNull(NotificationAreaRules.matchingAreaName(listOf(area(name = "Home")), AreaFeature.EVENTS, null))
    }

    @Test
    fun `area name is the first enabled named matching area`() {
        val p = at(1.0, 1.0)
        val areas = listOf(
            area(name = "Off", enabled = false, id = "1"),
            area(name = null, id = "2"),
            area(name = "Radar only", features = setOf(AreaFeature.RADAR), id = "3"),
            area(name = "Far", polygon = farSquare, id = "4"),
            area(name = "Home", id = "5"),
            area(name = "Second", id = "6"),
        )
        assertEquals("Home", NotificationAreaRules.matchingAreaName(areas, AreaFeature.EVENTS, p))
        assertEquals("Radar only", NotificationAreaRules.matchingAreaName(areas, AreaFeature.RADAR, p))
        assertNull(NotificationAreaRules.matchingAreaName(areas, AreaFeature.EVENTS, at(5.0, 5.0)))
    }

    @Test
    fun `settings check refuses bad areas`() {
        assertNull(ValidationUtils.validateNotificationAreas(listOf(area(), area(id = "b"))))
        assertNull(ValidationUtils.validateNotificationAreas(emptyList()))
        assertEquals("Too many notification areas", ValidationUtils.validateNotificationAreas((1..11).map { area(id = "$it") }))
        assertEquals("Duplicate notification area ID", ValidationUtils.validateNotificationAreas(listOf(area(), area())))
        assertEquals("Invalid notification area ID", ValidationUtils.validateNotificationAreas(listOf(area(id = " "))))
        assertEquals("Invalid notification area ID", ValidationUtils.validateNotificationAreas(listOf(area(id = "x".repeat(37)))))
        assertEquals("Notification area name too long", ValidationUtils.validateNotificationAreas(listOf(area(name = "n".repeat(41)))))
        assertNull(ValidationUtils.validateNotificationAreas(listOf(area(name = " " + "n".repeat(40) + " "))))
        assertEquals("Notification area needs 3 to 100 points", ValidationUtils.validateNotificationAreas(listOf(area(polygon = square.take(2)))))
        val tooMany = (0 until 101).map { i -> at(kotlin.math.cos(i * 0.06), kotlin.math.sin(i * 0.06)) }
        assertEquals("Notification area needs 3 to 100 points", ValidationUtils.validateNotificationAreas(listOf(area(polygon = tooMany))))
        assertEquals("Invalid notification area point", ValidationUtils.validateNotificationAreas(listOf(area(polygon = square + at(0.0, 91.0)))))
        val line = poly(0.0 to 0.0, 1.0 to 1.0, 2.0 to 2.0)
        assertEquals("Notification area has no area", ValidationUtils.validateNotificationAreas(listOf(area(polygon = line))))
        @Suppress("UNCHECKED_CAST")
        val nullPoint = (square + listOf<LatLong?>(null)) as List<LatLong>
        assertEquals("Invalid notification area point", ValidationUtils.validateNotificationAreas(listOf(area(polygon = nullPoint))))
        assertEquals("Invalid notification area", ValidationUtils.validateNotificationAreas(listOf(null)))
    }
}
