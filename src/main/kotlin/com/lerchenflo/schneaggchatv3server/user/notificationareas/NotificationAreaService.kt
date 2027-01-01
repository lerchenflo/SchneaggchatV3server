package com.lerchenflo.schneaggchatv3server.user.notificationareas

import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.user.UserLookupService
import com.lerchenflo.schneaggchatv3server.user.usermodel.AreaFeature
import com.lerchenflo.schneaggchatv3server.user.usermodel.NotificationArea
import com.lerchenflo.schneaggchatv3server.user.usermodel.UserAreas
import org.bson.types.ObjectId
import org.springframework.stereotype.Service

/** A push receiver picked by the area rule; [areaName] names the matching area in the push (D14). */
data class AreaMatch(val userId: ObjectId, val areaName: String?)

/**
 * Who gets a push for a place, by the users' notification areas (docs/done/LOCATION_NOTIFICATIONS_SERVER_PLAN.md).
 * The live position is never used. The rule itself is [NotificationAreaRules].
 */
@Service
class NotificationAreaService(
    private val userLookupService: UserLookupService,
) {

    /** Police / radar at [place]: everyone with `mapSightingPush` whose RADAR areas reach it. */
    fun sightingReceivers(place: LatLong): List<AreaMatch> =
        userLookupService.findMapSightingPushAreas().reaching(AreaFeature.RADAR, place)

    /**
     * New public event at [place], setting `ALL`: users with an enabled EVENTS area that contains it.
     * Users without such an area never match (they only get hobby matches).
     */
    fun nearbyEventReceivers(place: LatLong): List<AreaMatch> =
        userLookupService.findPublicEventAreaUsers()
            .filter { NotificationAreaRules.matchingArea(it.settings.notificationAreas, AreaFeature.EVENTS, place) != null }
            .map { AreaMatch(it.id, NotificationAreaRules.matchingAreaName(it.settings.notificationAreas, AreaFeature.EVENTS, place)) }

    private fun List<UserAreas>.reaching(feature: AreaFeature, place: LatLong): List<AreaMatch> =
        filter { NotificationAreaRules.reaches(it.settings.notificationAreas, feature, place) }
            .map { AreaMatch(it.id, NotificationAreaRules.matchingAreaName(it.settings.notificationAreas, feature, place)) }
}

/**
 * The one rule for "near a place", the same on server and client (plan section 2). Planar on
 * lat/long (x = long, y = lat), polygon closed implicitly, a point on an edge is inside,
 * self-crossing shapes follow the even-odd rule, no antimeridian handling.
 */
object NotificationAreaRules {
    private const val EPS = 1e-12

    /**
     * Whether a push of [feature] for [place] reaches a user with [areas]:
     * - no place (an event without location, hobby match only): yes (D7)
     * - no area ticked for [feature], switched on or not: yes, from everywhere (D5)
     * - else only inside an enabled area ticked for [feature]; ticked ones all off = no (D6)
     */
    fun reaches(areas: List<NotificationArea>, feature: AreaFeature, place: LatLong?): Boolean {
        if (place == null) return true
        val ticked = areas.filter { feature in it.features }
        if (ticked.isEmpty()) return true
        return ticked.any { it.enabled && inside(place, it.polygon) }
    }

    /** The first enabled area (list order) ticked for [feature] that contains [place], or null. */
    fun matchingArea(areas: List<NotificationArea>, feature: AreaFeature, place: LatLong?): NotificationArea? =
        place?.let { p -> areas.firstOrNull { it.enabled && feature in it.features && inside(p, it.polygon) } }

    /** Name of the first enabled named area (list order) ticked for [feature] that contains [place] (D14). */
    fun matchingAreaName(areas: List<NotificationArea>, feature: AreaFeature, place: LatLong?): String? =
        place?.let { p -> areas.firstOrNull { it.enabled && feature in it.features && it.name != null && inside(p, it.polygon) }?.name }

    fun inside(p: LatLong, poly: List<LatLong>): Boolean {
        val n = poly.size
        if (n < 3) return false
        for (i in 0 until n) {
            if (onSegment(p, poly[if (i == 0) n - 1 else i - 1], poly[i])) return true
        }
        var result = false
        var j = n - 1
        for (i in 0 until n) {
            val a = poly[i]
            val b = poly[j]
            if ((a.lat > p.lat) != (b.lat > p.lat) &&
                p.long < (b.long - a.long) * (p.lat - a.lat) / (b.lat - a.lat) + a.long
            ) {
                result = !result
            }
            j = i
        }
        return result
    }

    private fun onSegment(p: LatLong, a: LatLong, b: LatLong): Boolean =
        kotlin.math.abs((b.long - a.long) * (p.lat - a.lat) - (b.lat - a.lat) * (p.long - a.long)) <= EPS &&
            p.long in (minOf(a.long, b.long) - EPS)..(maxOf(a.long, b.long) + EPS) &&
            p.lat in (minOf(a.lat, b.lat) - EPS)..(maxOf(a.lat, b.lat) + EPS)
}
