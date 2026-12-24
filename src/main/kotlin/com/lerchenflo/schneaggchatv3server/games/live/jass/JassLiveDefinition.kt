package com.lerchenflo.schneaggchatv3server.games.live.jass

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.engine.applyPatch
import com.lerchenflo.schneaggchatv3server.games.live.engine.joinRunningSetting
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
    override val maxPlayers = STEIGERN_FIVE_SEATS
    override val supportsTeams = true

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("variant", JassVariant.entries.map { it.name }, JassVariant.KREUZJASS.name, resetsReady = true),
        SettingSpec.choice("seats", GOALS_BY_SEATS.keys.toList(), STEIGERN_SEATS.toString(), resetsReady = true),
        SettingSpec.choice("minBid", GOALS.map { it.toString() }, GOALS_BY_SEATS.getValue(STEIGERN_SEATS.toString()).getValue("minBid"), resetsReady = true),
        SettingSpec.choice("target", GOALS.map { it.toString() }, GOALS_BY_SEATS.getValue(STEIGERN_SEATS.toString()).getValue("target"), resetsReady = true),
        SettingSpec.bool("noTrump", default = true, resetsReady = true),
        SettingSpec.bool("firstRoundTrumpOnly", default = true, resetsReady = true),
        SettingSpec.choice("moveSeconds", listOf("20", "30", "60"), "30", resetsReady = true),
        SettingSpec.bool("bots", default = true, resetsReady = true),
        SettingSpec.choice("botLevel", JassBotLevel.entries.map { it.name }, JassBotLevel.MEDIUM.name, resetsReady = true),
        SettingSpec.bool("messyPile", default = false, resetsReady = true),
        joinRunningSetting(),
    )

    override fun settings(): List<SettingSpec> = specs

    /** Five players reach other goals than three, unless the host wants something else. */
    override fun patch(current: Map<String, Any>, patch: Map<String, Any>): Map<String, Any> {
        val next = specs.applyPatch(current, patch)
        val goals = if (next["seats"] == current["seats"]) emptyMap() else GOALS_BY_SEATS.getValue(next.getValue("seats") as String)
        return next + (goals - patch.keys)
    }

    override fun seatLimit(settings: Map<String, Any>): Int =
        if (variantOf(settings) == JassVariant.KREUZJASS) JASS_SEATS else (settings.getValue("seats") as String).toInt()

    /** In Steigern the bidding makes the teams. */
    override fun teamCount(settings: Map<String, Any>): Int = if (variantOf(settings) == JassVariant.KREUZJASS) JassMatch.TEAMS else 0

    override fun playersPickTeams(settings: Map<String, Any>): Boolean = teamCount(settings) > 0

    override fun peopleNeeded(settings: Map<String, Any>): Int = if (hasBots(settings)) 1 else seatLimit(settings)

    override fun botCount(players: List<LobbyPlayer>, settings: Map<String, Any>): Int =
        if (hasBots(settings)) (seatLimit(settings) - players.size).coerceAtLeast(0) else 0

    override fun startCheck(players: List<LobbyPlayer>, settings: Map<String, Any>): ErrorCode? = when {
        players.size < seatLimit(settings) && !hasBots(settings) -> ErrorCode.TOO_FEW_PLAYERS
        players.groupBy { it.team }.any { (team, partners) -> team != null && partners.size > SEATS_PER_TEAM } -> ErrorCode.TOO_MANY_PLAYERS
        else -> null
    }

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame = JassMatch(
        context = context,
        seatedPlayers = seatPlayers(if (variantOf(settings) == JassVariant.KREUZJASS) pairedUp(players) else players, seatLimit(settings)),
        rules = JassRules(
            target = (settings.getValue("target") as String).toInt(),
            isNoTrumpAllowed = settings.getValue("noTrump") as Boolean,
            isFirstRoundTrumpOnly = settings.getValue("firstRoundTrumpOnly") as Boolean,
            moveMillis = (settings.getValue("moveSeconds") as String).toLong() * 1000,
            botLevel = JassBotLevel.valueOf(settings.getValue("botLevel") as String),
            hasMessyPile = settings.getValue("messyPile") as Boolean,
            minBid = (settings.getValue("minBid") as String).toInt().takeIf { variantOf(settings) == JassVariant.STEIGERN },
        ),
        random = Random(seed),
        now = now,
    )

    /** Two people play together against two computer players, unless both picked a team. */
    internal fun pairedUp(players: List<LobbyPlayer>): List<LobbyPlayer> {
        if (players.size != 2) return players
        val team = players.firstNotNullOfOrNull { it.team } ?: 0
        return players.map { it.copy(team = it.team ?: team) }
    }

    /** Whoever picked a team sits in it, the others take the free seats clockwise. Null is a computer player. */
    internal fun seatPlayers(players: List<LobbyPlayer>, seatCount: Int = JASS_SEATS): List<ObjectId?> {
        val seats = arrayOfNulls<ObjectId>(seatCount)
        players.sortedBy { it.team == null }.forEach { player ->
            val seat = seats.indices.first { seats[it] == null && (player.team == null || teamOf(it) == player.team) }
            seats[seat] = player.userId
        }
        return seats.toList()
    }

    private fun variantOf(settings: Map<String, Any>) = JassVariant.valueOf(settings.getValue("variant") as String)

    private fun hasBots(settings: Map<String, Any>): Boolean = settings.getValue("bots") as Boolean

    private companion object {
        /** In steps of 50, the app shows a list this long with a minus and a plus button. */
        val GOALS = 500..2000 step 50

        /** What usually is played with this many seats in Steigern. */
        val GOALS_BY_SEATS = mapOf(
            STEIGERN_SEATS.toString() to mapOf("minBid" to "850", "target" to "1000"),
            STEIGERN_FIVE_SEATS.toString() to mapOf("minBid" to "1100", "target" to "1200"),
        )

        const val SEATS_PER_TEAM = JASS_SEATS / JassMatch.TEAMS
    }
}

/** The names are values of a lobby setting. */
enum class JassVariant { KREUZJASS, STEIGERN }
