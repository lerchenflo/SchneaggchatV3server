package com.lerchenflo.schneaggchatv3server.games.live.jass

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import org.bson.types.ObjectId
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.random.Random
import kotlin.time.Clock

@Component
@Order(7)
class JassLiveDefinition : LiveGameDefinition {

    override val gameId = "JASS_LIVE"
    override val minPlayers = 1
    override val maxPlayers = JASS_SEATS
    override val supportsTeams = true

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("target", TARGETS.map { it.toString() }, "1000", resetsReady = true),
        SettingSpec.bool("noTrump", default = true, resetsReady = true),
        SettingSpec.choice("moveSeconds", listOf("20", "30", "60"), "30", resetsReady = true),
        SettingSpec.bool("bots", default = true, resetsReady = true),
    )

    override fun settings(): List<SettingSpec> = specs

    override fun teamCount(settings: Map<String, Any>): Int = JassMatch.TEAMS

    override fun playersPickTeams(settings: Map<String, Any>): Boolean = true

    override fun botCount(players: List<LobbyPlayer>, settings: Map<String, Any>): Int =
        if (hasBots(settings)) (JASS_SEATS - players.size).coerceAtLeast(0) else 0

    override fun startCheck(players: List<LobbyPlayer>, settings: Map<String, Any>): ErrorCode? = when {
        players.size < JASS_SEATS && !hasBots(settings) -> ErrorCode.TOO_FEW_PLAYERS
        players.groupBy { it.team }.any { (team, partners) -> team != null && partners.size > SEATS_PER_TEAM } -> ErrorCode.TOO_MANY_PLAYERS
        else -> null
    }

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame = JassMatch(
        context = context,
        seatedPlayers = seatPlayers(players),
        target = (settings.getValue("target") as String).toInt(),
        isNoTrumpAllowed = settings.getValue("noTrump") as Boolean,
        moveMillis = (settings.getValue("moveSeconds") as String).toLong() * 1000,
        random = Random(seed),
        now = now,
    )

    /** Whoever picked a team sits in it, the others take the free seats clockwise. Null is a computer player. */
    internal fun seatPlayers(players: List<LobbyPlayer>): List<ObjectId?> {
        val seats = arrayOfNulls<ObjectId>(JASS_SEATS)
        players.sortedBy { it.team == null }.forEach { player ->
            val seat = seats.indices.first { seats[it] == null && (player.team == null || teamOf(it) == player.team) }
            seats[seat] = player.userId
        }
        return seats.toList()
    }

    private fun hasBots(settings: Map<String, Any>): Boolean = settings.getValue("bots") as Boolean

    private companion object {
        /** In steps of 50, the app shows a list this long with a minus and a plus button. */
        val TARGETS = 500..2000 step 50
        const val SEATS_PER_TEAM = JASS_SEATS / JassMatch.TEAMS
    }
}
