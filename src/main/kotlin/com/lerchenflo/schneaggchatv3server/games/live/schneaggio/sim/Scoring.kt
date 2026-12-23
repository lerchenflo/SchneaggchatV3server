package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.EndReason
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedEvent
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.FeedType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.RegionOwner
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.RoundResult
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.ScoreRow
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.SlotResult
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.TeamResult
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.IoRegion
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.Ring

/** Who owns which region, what that pays and who wins in the end. */
class Scoring(private val world: World, startsAt: Long) {
    private val regions = world.map.regions
    private val members = List(world.teamCount) { team -> world.snails.filter { it.team == team } }
    private val regionOwners = IntArray(regions.size) { World.NOBODY }
    private var nextIncomeAt = startsAt + IoTuning.INCOME_MILLIS

    /** Regions that changed their owner since the last call. */
    fun updateRegionOwners(): List<RegionOwner> = regions
        .filter { teamHolding(it) != regionOwners[it.id] }
        .map { region ->
            val team = teamHolding(region)
            regionOwners[region.id] = team
            if (team != World.NOBODY) world.changes.happened(FeedEvent(FeedType.REGION_TAKEN, team = team, regionId = region.id))
            RegionOwner(region.id, team)
        }

    fun ownedRegions(): List<RegionOwner> =
        regions.filter { regionOwners[it.id] != World.NOBODY }.map { RegionOwner(it.id, regionOwners[it.id]) }

    fun payIncomeWhenDue(now: Long) {
        while (now >= nextIncomeAt) {
            nextIncomeAt += IoTuning.INCOME_MILLIS
            regions.forEach(::pay)
        }
    }

    fun rows(): List<ScoreRow> = world.snails.map { ScoreRow(it.slot, it.points, it.kills) }

    /** Picks the winner among [candidates]: most points, then most land in the center, then most land. */
    fun result(reason: EndReason, candidates: Collection<Int>, aliveTeams: Collection<Int>): RoundResult {
        val ranking = compareBy<Int>(::score, ::centerLand, ::land)
        val best = candidates.maxWithOrNull(ranking)
        val isDraw = best != null && candidates.count { ranking.compare(it, best) == 0 } > 1
        return RoundResult(
            winnerTeam = best.takeUnless { isDraw },
            reason = reason,
            results = world.snails.map { SlotResult(it.slot, it.points, it.kills, world.landOf(it.slot)) },
            teamResults = List(world.teamCount) { TeamResult(it, score(it), isAlive = it in aliveTeams) },
        )
    }

    private fun pay(region: IoRegion) {
        val team = regionOwners[region.id]
        if (team == World.NOBODY) return
        members[team].maxBy { world.regionTilesOf(region.id, it.slot) }.points += region.points
    }

    /** The team with more than half of the region's claimable tiles. */
    private fun teamHolding(region: IoRegion): Int = (0 until world.teamCount).firstOrNull { team ->
        2 * members[team].sumOf { world.regionTilesOf(region.id, it.slot) } > region.claimableTiles
    } ?: World.NOBODY

    private fun score(team: Int): Int = members[team].sumOf { it.points }

    private fun land(team: Int): Int = members[team].sumOf { world.landOf(it.slot) }

    private fun centerLand(team: Int): Int = regions.filter { it.ring == Ring.CENTER }
        .sumOf { region -> members[team].sumOf { world.regionTilesOf(region.id, it.slot) } }
}
