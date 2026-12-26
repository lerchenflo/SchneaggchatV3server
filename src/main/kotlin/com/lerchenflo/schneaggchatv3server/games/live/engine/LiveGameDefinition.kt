package com.lerchenflo.schneaggchatv3server.games.live.engine

import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.PlayerLook
import org.bson.types.ObjectId

data class LobbyPlayer(val userId: ObjectId, val team: Int?, val look: PlayerLook? = null)

/** One game of the catalog. Every Spring bean of this type is offered in the lobbies. */
interface LiveGameDefinition {
    val gameId: String

    /** Without any bots; [peopleNeeded] is what counts for a lobby. */
    val minPlayers: Int
    val maxPlayers: Int
    val supportsTeams: Boolean get() = false

    /** Older apps can't show a match with more than [seatsWithoutFeature] seats, neither as players nor as watchers. Null: all apps can. */
    val featureForAllSeats: String? get() = null
    val seatsWithoutFeature: Int get() = maxPlayers

    /** Apps without this feature don't know the game: they neither see nor join its lobbies. Null: all apps do. */
    val requiredFeature: String? get() = null

    /** Called often and under the lobby lock, so it must not wait for anything. */
    fun settings(): List<SettingSpec>

    /** May read the database; called without a lock before the settings are used for a new connection or lobby. */
    fun refreshSettings() {}

    fun defaults(): Map<String, Any> = settings().associate { it.key to it.default }

    fun patch(current: Map<String, Any>, patch: Map<String, Any>): Map<String, Any> = settings().applyPatch(current, patch)

    /** At most [maxPlayers]; whoever finds no seat watches. */
    fun seatLimit(settings: Map<String, Any>): Int = maxPlayers

    /**
     * What differs from [defaults] in a party with so many people, for a match of about 3 to 6 minutes, without computer players
     * where that works. Teams are not chosen there. Null: not a game for a party of this size.
     */
    fun partySettings(players: Int): Map<String, Any>? = null

    /** How many teams a player can choose from; 0 when these settings have no teams. */
    fun teamCount(settings: Map<String, Any>): Int = 0

    fun playersPickTeams(settings: Map<String, Any>): Boolean = false

    /** How many people have to play with these settings, bots fill the other seats. */
    fun peopleNeeded(settings: Map<String, Any>): Int = (minPlayers - wantedBots(settings)).coerceAtLeast(1)

    /** Bots that would play along with these players, shown in the lobby. */
    fun botCount(players: List<LobbyPlayer>, settings: Map<String, Any>): Int =
        minOf(wantedBots(settings), seatLimit(settings) - players.size).coerceAtLeast(0)

    /** True: bots are normal players of the match with an id from [BotIds]. False: the game seats them by itself. */
    val haveBotsSeats: Boolean get() = settings().any { it.key == BOT_COUNT_SETTING }

    /** Null when the match can start. The number of players is already checked. */
    fun startCheck(players: List<LobbyPlayer>, settings: Map<String, Any>): ErrorCode? = null

    /** Must not wait: slow preparation runs through [LiveGameContext.runInBackground]. */
    fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame
}

fun LiveGameDefinition.isKnownTo(features: Set<String>): Boolean = requiredFeature.let { it == null || it in features }
