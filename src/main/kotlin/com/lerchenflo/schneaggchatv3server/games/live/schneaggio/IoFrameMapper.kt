package com.lerchenflo.schneaggchatv3server.games.live.schneaggio

import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.IoMap
import kotlin.math.round

private const val FLAG_PROTECTED = 1
private const val FLAG_BOOSTED = 2

/** Only one so far; the app draws every map the same. */
private const val THEME = "DEFAULT"

/** Hills are as fast as the rest. */
private const val NO_CHANGE = 1.0

fun SchneaggIoRound.toRoundStart(roundNumber: Int, score: MatchScore) = IoFrame.RoundStart(
    round = roundNumber,
    roundsToWin = score.roundsToWin,
    roundsWon = List(teamCount) { team -> listOf(team, score.roundsWon(team)) },
    startsAt = startsAt,
    protectionUntil = protectionUntil,
    endsAt = endsAt,
    map = map.toFrame(),
    slots = slots.map { it.toFrame() },
    teams = teamCount,
    zone = zonePhases.map { IoFrame.ZoneStep(it.startAt, it.endAt, it.fromRadius, it.toRadius) },
    tuning = IoFrame.Tuning(
        tickMillis = IoTuning.TICK_MILLIS,
        speed = IoTuning.SPEED,
        turnRate = IoTuning.TURN_RATE,
        boostFactor = IoTuning.BOOST_FACTOR,
        hillFactor = NO_CHANGE,
        protectionMs = IoTuning.START_PROTECTION_MILLIS,
        respawnMs = IoTuning.RESPAWN_MILLIS,
    ),
)

private fun IoMap.toFrame() = IoFrame.MapInfo(
    size = size,
    radius = radius,
    sizeModifier = sizeModifier,
    theme = THEME,
    tiles = encodeTiles(),
    regionIds = encodeRegionIds(),
    regions = regions.map { IoFrame.Region(it.id, it.type, it.ring, it.slice, it.points) },
)

fun RoundSnapshot.toFrame() = IoFrame.Snapshot(
    tick = tick,
    owners = owners.map { it.toRow() },
    frozenRadius = frozenRadius,
    trails = trails.map { it.toRow() },
    snails = snails.map { it.toRow() },
    scores = scores.map { it.toRow() },
    regionOwners = regionOwners.map { it.toRow() },
    pickups = extras.pickups.map { it.toFrame() },
    held = extras.held,
    effects = extras.effects,
    dead = dead.map { listOf(it.slot, it.respawnAt) },
)

fun TickResult.toFrame() = IoFrame.Tick(
    tick = tick,
    snails = snails.map { it.toRow() },
    trailAdd = addedTrails.map { it.toRow() },
    trailClear = clearedTrails,
    own = ownerChanges.map { it.toRow() },
    scores = scores?.map { it.toRow() },
    regionOwners = regionOwners?.map { it.toRow() },
    pickups = pickups?.map { it.toFrame() },
    held = held,
    effects = effects,
    slots = slots?.map { it.toFrame() },
    feed = feed.map { IoFrame.Event(it.type, it.slot, it.by, it.team, it.regionId, it.phase) },
)

fun RoundResult.toRoundEnd(roundNumber: Int, slots: List<IoSlot>, mode: IoMode, score: MatchScore, nextAt: Long?) =
    IoFrame.RoundEnd(roundNumber, winnerTeam, reason, playerResults(slots, mode), teamFrames(score), nextAt)

/** Online wins are on no board yet. */
fun MatchScore.toMatchEnd(slots: List<IoSlot>, mode: IoMode): IoFrame.MatchEnd =
    total().let { IoFrame.MatchEnd(it.winnerTeam, countsForHighscore = false, it.playerResults(slots, mode), it.teamFrames(this)) }

private fun RoundResult.playerResults(slots: List<IoSlot>, mode: IoMode) = results.map {
    val slot = slots[it.slot]
    IoFrame.PlayerResult(it.slot, slot.userId, slot.team.takeIf { mode == IoMode.TEAMS }, it.points, it.kills, it.landTiles)
}

private fun RoundResult.teamFrames(score: MatchScore) =
    teamResults.map { IoFrame.Team(it.team, it.score, it.isAlive, score.roundsWon(it.team)) }

private fun Pickup.toFrame() = IoFrame.Pickup(id, type, tile, expiresAt)

private fun IoSlot.toFrame() = IoFrame.Slot(slot, userId, isBot, standIn, team, shade, slice)

/** Two decimals of a tile are less than a pixel; three of an angle are 0.06 degrees. */
private fun SnailRow.toRow(): List<Number> = listOf(slot, rounded(x, 100), rounded(y, 100), rounded(angle, 1000), flags())

private fun SnailRow.flags(): Int = (if (isProtected) FLAG_PROTECTED else 0) or (if (isBoosted) FLAG_BOOSTED else 0)

private fun rounded(value: Double, steps: Int): Double = round(value * steps) / steps

private fun TrailTiles.toRow(): List<Int> = listOf(slot) + tiles

private fun OwnerRun.toRow(): List<Int> = listOf(ownerSlot, start, length)

private fun ScoreRow.toRow(): List<Int> = listOf(slot, points, kills)

private fun RegionOwner.toRow(): List<Int> = listOf(regionId, team)
