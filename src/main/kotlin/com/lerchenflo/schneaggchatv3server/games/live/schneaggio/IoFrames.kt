package com.lerchenflo.schneaggchatv3server.games.live.schneaggio

import com.fasterxml.jackson.annotation.JsonInclude
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.RegionType
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.map.Ring

/**
 * Payloads of the `game` frames (docs/LIVE_GAMES_SERVER_PLAN.md, section 7.3). Rows are plain number
 * lists, because a [Tick] goes out 15 times a second.
 */
sealed class IoFrame(val t: String) {

    data class RoundStart(
        val round: Int,
        val roundsToWin: Int,
        /** Rows [team, rounds won so far]. */
        val roundsWon: List<List<Int>>,
        val startsAt: Long,
        val protectionUntil: Long,
        val endsAt: Long,
        val map: MapInfo,
        val slots: List<Slot>,
        val teams: Int,
        val zone: List<ZoneStep>,
        val tuning: Tuning,
    ) : IoFrame("roundStart")

    /** Rows: owners [ownerSlot, start, length], trails [slot, tile...], snails as in [Tick], scores [slot, points, kills], dead [slot, respawnAt?]. */
    data class Snapshot(
        val tick: Long,
        val owners: List<List<Int>>,
        val frozenRadius: Double?,
        val trails: List<List<Int>>,
        val snails: List<List<Number>>,
        val scores: List<List<Int>>,
        val regionOwners: List<List<Int>>,
        val pickups: List<Pickup>,
        val held: List<HeldExtra>,
        val effects: List<ExtraEffect>,
        val dead: List<List<Number?>>,
    ) : IoFrame("snapshot")

    /** Rows: snails [slot, x, y, angle, flags], the others as in [Snapshot]. What didn't change is left out. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    data class Tick(
        val tick: Long,
        val snails: List<List<Number>>,
        val trailAdd: List<List<Int>>,
        val trailClear: List<Int>,
        val own: List<List<Int>>,
        val scores: List<List<Int>>?,
        val regionOwners: List<List<Int>>?,
        val pickups: List<Pickup>?,
        val held: List<HeldExtra>?,
        val effects: List<ExtraEffect>?,
        val slots: List<Slot>?,
        val feed: List<Event>,
    ) : IoFrame("tick")

    data class RoundEnd(
        val round: Int,
        val winnerTeam: Int?,
        val reason: EndReason,
        val results: List<PlayerResult>,
        val teamResults: List<Team>,
        /** When the next round is announced, null after the last one. */
        val nextAt: Long?,
    ) : IoFrame("roundEnd")

    data class MatchEnd(
        val winnerTeam: Int?,
        val countsForHighscore: Boolean,
        val results: List<PlayerResult>,
        val teamResults: List<Team>,
    ) : IoFrame("matchEnd")

    /** [tiles] has one character per tile, [regionIds] is base64 with one byte per tile. */
    data class MapInfo(
        val size: Int,
        val radius: Double,
        val sizeModifier: Double,
        val theme: String,
        val tiles: String,
        val regionIds: String,
        val regions: List<Region>,
    )

    /** [points] is what the region pays its owner every payout. */
    data class Region(val id: Int, val type: RegionType, val ring: Ring, val slice: Int?, val points: Int)

    data class Slot(val slot: Int, val userId: String?, val bot: Boolean, val standIn: Boolean, val team: Int, val shade: Int, val slice: Int)

    /** [idx] is the tile it lies on. */
    data class Pickup(val id: Int, val type: ExtraType, val idx: Int, val expiresAt: Long)

    data class ZoneStep(val startAt: Long, val endAt: Long, val fromRadius: Double, val toRadius: Double)

    /** What the app needs to predict its own snail. */
    data class Tuning(
        val tickMillis: Long,
        val speed: Double,
        val turnRate: Double,
        val boostFactor: Double,
        val hillFactor: Double,
        val protectionMs: Long,
        val respawnMs: Long,
    )

    @JsonInclude(JsonInclude.Include.NON_NULL)
    data class Event(val e: FeedType, val slot: Int?, val by: Int?, val team: Int?, val regionId: Int?, val phase: Int?)

    /** [team] is null in a solo match. */
    data class PlayerResult(val slot: Int, val userId: String?, val team: Int?, val points: Int, val kills: Int, val landTiles: Int)

    data class Team(val team: Int, val score: Int, val alive: Boolean, val roundsWon: Int)
}
