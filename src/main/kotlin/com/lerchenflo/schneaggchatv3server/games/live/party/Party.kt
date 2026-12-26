package com.lerchenflo.schneaggchatv3server.games.live.party

import com.lerchenflo.schneaggchatv3server.games.live.LiveLimits
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import org.bson.types.ObjectId
import kotlin.random.Random

/** [features] of the app this player has. */
class PartyGuest(val userId: ObjectId, val features: Set<String>)

class PartyGame(val definition: LiveGameDefinition, val settings: Map<String, Any>)

/** Random games in a row in one lobby, the most wins win. Only the server knows and changes any of this. */
class Party(val definition: LiveGameDefinition, private val catalog: Collection<LiveGameDefinition>, private val random: Random = Random) {
    private val drawn = mutableListOf<LiveGameDefinition>()

    /** Of every game that is over. */
    private val winnersOfGames = mutableListOf<Set<ObjectId>>()
    private val winsByUser = LinkedHashMap<ObjectId, Int>()

    val gameIds: List<String> get() = drawn.map { it.gameId }
    val winners: List<Set<ObjectId>> get() = winnersOfGames.toList()

    /** Of everybody who has played along. */
    val wins: Map<ObjectId, Int> get() = winsByUser.toMap()

    /** When the next countdown begins at the latest. Null while a game is drawn and not over, and after the party. */
    var nextAt: Long? = null
        private set

    /** Null until the party is over. */
    var winnerIds: Set<ObjectId>? = null
        private set

    val isBetweenGames: Boolean get() = nextAt != null

    /** From now on somebody who leaves doesn't stop it any more. */
    val isAfterFirstGame: Boolean get() = winnersOfGames.isNotEmpty()

    /** A random game for [guests] that was not in this party yet, or at least not just now. Null: there is none. */
    fun drawNext(guests: List<PartyGuest>): PartyGame? {
        val fitting = catalog.mapNotNull { gameFor(it, guests) }
        val next = fitting.filter { it.definition !in drawn }.ifEmpty { fitting.filter { it.definition !== drawn.lastOrNull() } }.randomOrNull(random) ?: return null
        drawn += next.definition
        nextAt = null
        return next
    }

    /** The drawn game with the settings for [guests], null when it is nothing for them. */
    fun currentFor(guests: List<PartyGuest>): PartyGame? = gameFor(drawn.last(), guests)

    /** Takes back a game that has not begun. Returns the one before. */
    fun undoDraw(): LiveGameDefinition? {
        drawn.removeLast()
        return drawn.lastOrNull()
    }

    private fun gameFor(game: LiveGameDefinition, guests: List<PartyGuest>): PartyGame? {
        if (guests.size < definition.minPlayers) return null
        val settings = game.patch(game.defaults(), game.partySettings(guests.size) ?: return null)
        val players = guests.map { LobbyPlayer(it.userId, team = null) }
        val seats = players.size + game.botCount(players, settings)
        val canAllShowIt = seats <= game.seatsWithoutFeature || guests.all { game.featureForAllSeats in it.features }
        val isPossible = players.size in game.peopleNeeded(settings)..game.seatLimit(settings) && canAllShowIt && game.startCheck(players, settings) == null
        return if (isPossible) PartyGame(game, settings) else null
    }

    fun playsAlong(userId: ObjectId) {
        winsByUser.putIfAbsent(userId, 0)
    }

    /** [present]: who can still win the party when this was the last game. */
    fun gameOver(winners: Set<ObjectId>, present: Set<ObjectId>, nextAt: Long) {
        winnersOfGames += winners
        winners.forEach { winsByUser.merge(it, 1, Int::plus) }
        if (winnersOfGames.size == LiveLimits.PARTY_GAMES) end(present) else this.nextAt = nextAt
    }

    fun end(present: Set<ObjectId>) {
        nextAt = null
        val most = present.maxOfOrNull { winsByUser[it] ?: 0 } ?: 0
        winnerIds = if (most == 0) emptySet() else present.filter { winsByUser[it] == most }.toSet()
    }
}
