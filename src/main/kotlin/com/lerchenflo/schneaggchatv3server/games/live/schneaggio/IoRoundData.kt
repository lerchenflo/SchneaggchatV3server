package com.lerchenflo.schneaggchatv3server.games.live.schneaggio

/*
 * What a round tells the outside: plain data the game frames are built from.
 * Slots and teams count from 0; an owner or team of -1 means "nobody".
 */

/** [shade] tells the members of a team apart. [standIn]: a bot steers for a disconnected human. */
data class IoSlot(val slot: Int, val userId: String?, val standIn: Boolean, val team: Int, val shade: Int, val slice: Int) {
    val isBot: Boolean get() = userId == null
}

data class SnailRow(val slot: Int, val x: Double, val y: Double, val angle: Double, val isProtected: Boolean, val isBoosted: Boolean)

data class TrailTiles(val slot: Int, val tiles: List<Int>)

/** [length] tiles from index [start] on belong to [ownerSlot]. */
data class OwnerRun(val ownerSlot: Int, val start: Int, val length: Int)

data class ScoreRow(val slot: Int, val points: Int, val kills: Int)

data class RegionOwner(val regionId: Int, val team: Int)

/** [respawnAt] is null when the snail stays dead. */
data class DeadRow(val slot: Int, val respawnAt: Long?)

/** An extra on the ground. */
data class Pickup(val id: Int, val type: ExtraType, val tile: Int, val expiresAt: Long)

/** Each snail holds one at most. */
data class HeldExtra(val slot: Int, val type: ExtraType, val expiresAt: Long)

data class ExtraEffect(val slot: Int, val type: ExtraType, val until: Long)

data class ExtraState(val pickups: List<Pickup>, val held: List<HeldExtra>, val effects: List<ExtraEffect>)

// The enum names are the values on the wire.
enum class ExtraType { EXTRA_LIFE, BOOST, LANTERN }

/** [ENCLOSED]: somebody closed a loop around the snail. */
enum class FeedType { TRAIL_CUT, ENCLOSED, EXTRA_SAVED, SELF_CRASH, ZONE_DEATH, ZONE_WARNING, ZONE_PHASE, REGION_TAKEN, TEAM_OUT, NEW_HOME, RESPAWN, BOT_TAKEN }

/** [slot] is who it happened to, [by] who did it; for [FeedType.BOT_TAKEN] the bot's slot and the one the player had before. [phase] counts from 1. */
data class FeedEvent(
    val type: FeedType,
    val slot: Int? = null,
    val by: Int? = null,
    val team: Int? = null,
    val regionId: Int? = null,
    val phase: Int? = null,
)

/**
 * Everything that changed in one tick. Order for the receiver: first remove the trails in [clearedTrails], then add
 * [addedTrails]. Nullable lists are only set when something in them changed.
 */
data class TickResult(
    val tick: Long,
    /** Every living snail, every tick. */
    val snails: List<SnailRow>,
    val clearedTrails: List<Int>,
    val addedTrails: List<TrailTiles>,
    val ownerChanges: List<OwnerRun>,
    val scores: List<ScoreRow>?,
    val regionOwners: List<RegionOwner>?,
    val pickups: List<Pickup>?,
    val held: List<HeldExtra>?,
    val effects: List<ExtraEffect>?,
    /** All slots, when a stand-in took over or a human came back. */
    val slots: List<IoSlot>?,
    val feed: List<FeedEvent>,
    /** Set in the last tick of the round. */
    val roundEnd: RoundResult?,
)

/** The whole state, for somebody who joins or comes back in the middle of a round. */
data class RoundSnapshot(
    val tick: Long,
    val owners: List<OwnerRun>,
    /** Land farther from the middle than this is frozen; null while nothing is. */
    val frozenRadius: Double?,
    val trails: List<TrailTiles>,
    val snails: List<SnailRow>,
    val scores: List<ScoreRow>,
    val regionOwners: List<RegionOwner>,
    val extras: ExtraState,
    val slots: List<IoSlot>,
    val dead: List<DeadRow>,
)

enum class EndReason { LAST_TEAM, TIMER, ABORTED }

data class SlotResult(val slot: Int, val points: Int, val kills: Int, val landTiles: Int)

data class TeamResult(val team: Int, val score: Int, val isAlive: Boolean)

/** [winnerTeam] is null for a draw or an aborted round. */
data class RoundResult(
    val winnerTeam: Int?,
    val reason: EndReason,
    val results: List<SlotResult>,
    val teamResults: List<TeamResult>,
)
