package com.lerchenflo.schneaggchatv3server.games.live.elements

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.engine.joinRunningSetting
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import org.bson.types.ObjectId
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.random.Random
import kotlin.time.Clock

/** No highscores: a phone moves its own figure, so a changed app could always win. */
@Component
@Order(25)
class ElementsLiveDefinition : LiveGameDefinition {

    override val gameId = "ELEMENTS_LIVE"
    override val minPlayers = 2
    override val maxPlayers = LARGEST_TEAM * RACING_TEAMS
    override val supportsTeams = true

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }
    internal var levelsForTeamOf: (Int) -> List<ElementsLevelFile> = ElementsLevels::forTeamOf

    private val specs = listOf(
        SettingSpec.choice("mode", ElementsMode.entries.map { it.name }, ElementsMode.TOGETHER.name, resetsReady = true),
        SettingSpec.choice("levels", listOf("3", "5", "10"), "3", resetsReady = true),
        SettingSpec.choice("difficulty", ElementsDifficulty.entries.map { it.name }, ElementsDifficulty.EASY.name, resetsReady = true),
        SettingSpec.choice("onDeath", ElementsOnDeath.entries.map { it.name }, ElementsOnDeath.RESTART.name, resetsReady = true),
        joinRunningSetting(),
    )

    override fun settings(): List<SettingSpec> = specs

    /** Only so many as there are levels for. */
    override fun seatLimit(settings: Map<String, Any>): Int = teamsIn(settings) * ((LARGEST_TEAM downTo SMALLEST_TEAM).firstOrNull(::hasLevels) ?: SMALLEST_TEAM)

    override fun teamCount(settings: Map<String, Any>): Int = if (isRace(settings)) RACING_TEAMS else 0

    override fun playersPickTeams(settings: Map<String, Any>): Boolean = isRace(settings)

    override fun peopleNeeded(settings: Map<String, Any>): Int = teamsIn(settings) * SMALLEST_TEAM

    override fun startCheck(players: List<LobbyPlayer>, settings: Map<String, Any>): ErrorCode? {
        val teams = teamsIn(settings)
        val teamSize = players.size / teams
        return when {
            players.size % teams != 0 -> ErrorCode.TOO_FEW_PLAYERS
            isRace(settings) && (0 until teams).any { team -> players.count { it.team == team } > teamSize } -> ErrorCode.TOO_MANY_PLAYERS
            !hasLevels(teamSize) -> ErrorCode.BAD_SETTINGS
            else -> null
        }
    }

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame {
        val random = Random(seed)
        val teams = if (isRace(settings)) racingTeams(players, random) else listOf(players.map { it.userId })
        val journey = levelsForTeamOf(teams.first().size).journey(
            count = (settings.getValue("levels") as String).toInt(),
            difficulty = ElementsDifficulty.valueOf(settings.getValue("difficulty") as String),
        )
        val elements = journey.first().level.elements
        return ElementsMatch(
            context = context,
            seatsOfTeams = teams.map { team -> team.shuffled(random).zip(elements, ::ElementsSeat) },
            journey = journey,
            isRespawning = settings.getValue("onDeath") == ElementsOnDeath.RESPAWN.name,
            now = now,
        )
    }

    /** Whoever picked no team goes to the smaller one. */
    private fun racingTeams(players: List<LobbyPlayer>, random: Random): List<List<ObjectId>> {
        val teams = List(RACING_TEAMS) { team -> players.filter { it.team == team }.map { it.userId }.toMutableList() }
        players.filter { it.team == null }.shuffled(random).forEach { player -> teams.minBy { it.size } += player.userId }
        return teams
    }

    private fun hasLevels(teamSize: Int): Boolean = levelsForTeamOf(teamSize).isNotEmpty()

    private fun isRace(settings: Map<String, Any>): Boolean = settings.getValue("mode") == ElementsMode.RACE.name

    private fun teamsIn(settings: Map<String, Any>): Int = if (isRace(settings)) RACING_TEAMS else 1

    private companion object {
        const val SMALLEST_TEAM = 2
        const val LARGEST_TEAM = 4
        const val RACING_TEAMS = 2
    }
}

/** The names are values of a lobby setting. [RESTART]: the whole team starts the level again. */
enum class ElementsOnDeath { RESTART, RESPAWN }
