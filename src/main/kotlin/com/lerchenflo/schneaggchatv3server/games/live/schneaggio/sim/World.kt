package com.lerchenflo.schneaggchatv3server.games.live.schneaggio.sim

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.IoTuning
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.OwnerRun
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.IoMap
import java.util.BitSet
import java.util.stream.IntStream

/** The board of a running round: who owns which tile, where the trails are and how far the zone reaches. */
class World(val map: IoMap, val snails: List<Snail>, val teamCount: Int) {
    val changes = ChangeLog()

    /** Land farther from the middle is frozen, heads there die. Infinite while the zone does nothing. */
    var zoneRadius: Double = Double.POSITIVE_INFINITY

    private val owners = IntArray(map.tileCount) { NOBODY }
    /** The same land once more by team, so nobody has to search the whole map for it. */
    private val teamLand = Array(teamCount) { BitSet(map.tileCount) }
    /** One bit per slot: teammates' and protected snails' trails may cross. */
    private val trailBits = IntArray(map.tileCount)
    private val landTiles = IntArray(snails.size)
    private val regionTiles = Array(map.regions.size) { IntArray(snails.size) }

    fun ownerAt(index: Int): Int = owners[index]

    fun teamAt(index: Int): Int = owners[index].let { if (it == NOBODY) NOBODY else snails[it].team }

    fun isFrozen(index: Int): Boolean = map.centerDistance(index) > zoneRadius

    /** Land that can still be claimed, lost or used as a home. */
    fun isUsableLandOf(team: Int, index: Int): Boolean = teamAt(index) == team && !isFrozen(index)

    /** Nobody's, and somebody could own it. */
    fun isFree(index: Int): Boolean = owners[index] == NOBODY && !map.isBlocking(index) && !isFrozen(index)

    fun tileOf(snail: Snail): Int = map.geometry.indexAt(snail.pose.point)

    /** All tiles of a team that are not frozen, in the order of the map. */
    fun usableLandOf(team: Int): IntStream = teamLand[team].stream().filter { !isFrozen(it) }

    fun hasUsableLand(team: Int): Boolean = usableLandOf(team).findFirst().isPresent

    fun landOf(slot: Int): Int = landTiles[slot]

    fun regionTilesOf(regionId: Int, slot: Int): Int = regionTiles[regionId][slot]

    /** Gives a tile to a slot, unless nobody can own it any more. */
    fun claimTile(index: Int, slot: Int) {
        if (map.isBlocking(index) || isFrozen(index) || owners[index] == slot) return
        val region = regionTiles[map.regionOf(index)]
        val before = owners[index]
        if (before != NOBODY) {
            landTiles[before]--
            region[before]--
            teamLand[snails[before].team].clear(index)
        }
        owners[index] = slot
        teamLand[snails[slot].team].set(index)
        landTiles[slot]++
        region[slot]++
        changes.ownerChanged(index)
        if (before != NOBODY) startTrailsOn(index, lostBy = snails[before].team)
    }

    /** Whoever stands on land their team just lost is outside from this tile on, else their trail would have a hole there. */
    private fun startTrailsOn(index: Int, lostBy: Int) {
        if (teamAt(index) == lostBy) return
        snails.filter { it.isAlive && it.team == lostBy && tileOf(it) == index }.forEach(::startTrailUnder)
    }

    /** Whoever survived on land that is not their team's is outside from here on. */
    fun startTrailUnder(snail: Snail) = tileOf(snail).let { if (teamAt(it) != snail.team) extendTrail(snail, it) }

    fun hasTrail(index: Int, slot: Int): Boolean = trailBits[index] and (1 shl slot) != 0

    /** True when the snail would die from its own trail on this tile. */
    fun isOwnTrailDeadly(snail: Snail, index: Int): Boolean =
        hasTrail(index, snail.slot) && index !in snail.trail.takeLast(IoTuning.SELF_CRASH_GRACE_TILES)

    /** Living enemies of [team] whose trail lies on this tile. */
    fun enemyTrailsAt(index: Int, team: Int): List<Snail> =
        if (trailBits[index] == 0) emptyList() else snails.filter { it.team != team && hasTrail(index, it.slot) }

    fun extendTrail(snail: Snail, index: Int) {
        if (hasTrail(index, snail.slot)) return
        trailBits[index] = trailBits[index] or (1 shl snail.slot)
        snail.trail.add(index)
        changes.trailAdded(snail.slot, index)
    }

    fun clearTrail(snail: Snail) {
        if (snail.trail.isEmpty()) return
        snail.trail.forEach { trailBits[it] = trailBits[it] and (1 shl snail.slot).inv() }
        snail.trail.clear()
        changes.trailCleared(snail.slot)
    }

    /** Runs of equal owners over all owned tiles. */
    fun ownerRuns(): List<OwnerRun> = ownerRuns(owners.indices.filter { owners[it] != NOBODY })

    /** Runs of equal owners over [tiles], which must be sorted. */
    fun ownerRuns(tiles: Collection<Int>): List<OwnerRun> {
        val runs = mutableListOf<OwnerRun>()
        tiles.forEach { index ->
            val last = runs.lastOrNull()
            if (last != null && last.ownerSlot == owners[index] && last.start + last.length == index) {
                runs[runs.lastIndex] = last.copy(length = last.length + 1)
            } else {
                runs.add(OwnerRun(owners[index], index, length = 1))
            }
        }
        return runs
    }

    companion object {
        const val NOBODY = -1
    }
}
