package com.lerchenflo.schneaggchatv3server.games.live.schneaggio

import com.lerchenflo.schneaggchatv3server.games.live.engine.BOT_COUNT_SETTING
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.engine.applyPatch
import com.lerchenflo.schneaggchatv3server.games.live.engine.botCountSetting
import com.lerchenflo.schneaggchatv3server.games.live.engine.joinRunningSetting
import com.lerchenflo.schneaggchatv3server.games.live.engine.wantedBots
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.time.Clock

@Component
@Order(8)
class SchneaggIoLiveDefinition : LiveGameDefinition {

    override val gameId = "SCHNEAGG_IO"
    override val minPlayers = 1
    override val maxPlayers = IoTuning.MAX_SLOTS
    override val supportsTeams = true

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("mode", IoMode.entries.map { it.name }, IoMode.TEAMS.name, resetsReady = true),
        SettingSpec.choice("teamCount", listOf(AUTO, "2", "3", "4"), AUTO, resetsReady = true),
        SettingSpec.choice("teamAssignment", listOf(RANDOM, PICK), RANDOM, resetsReady = true),
        SettingSpec.choice("zone", ZoneMode.entries.map { it.name }, ZoneMode.SHRINK_AND_STOP.name, resetsReady = true),
        SettingSpec.choice("roundLength", listOf("120", ZONE_ROUND_SECONDS, "240", OPEN_ROUND_SECONDS), ZONE_ROUND_SECONDS, resetsReady = false),
        SettingSpec.choice("bestOf", listOf("1", "3"), "1", resetsReady = false),
        SettingSpec.choice("respawn", RespawnMode.entries.map { it.name }, RespawnMode.OFF.name, resetsReady = false),
        SettingSpec.bool("extras", default = true, resetsReady = false),
        SettingSpec.choice("mapSize", MapSize.entries.map { it.name }, MapSize.AUTO.name, resetsReady = true),
        botCountSetting(IoTuning.MAX_SLOTS, default = 3),
        SettingSpec.choice("botLevel", IoBotLevel.entries.map { it.name }, IoBotLevel.MEDIUM.name, resetsReady = true),
        joinRunningSetting(),
    )

    /** Two equal teams when that is possible, otherwise everybody alone. */
    override fun partySettings(players: Int): Map<String, Any> = mapOf(
        "mode" to (if (players >= 4 && players % 2 == 0) IoMode.TEAMS else IoMode.SOLO).name,
        "teamCount" to "2",
        BOT_COUNT_SETTING to "0",
    )

    override fun settings(): List<SettingSpec> = specs

    /** Without a zone nothing forces the snails together: longer rounds with respawn fit better, unless the host wants something else. */
    override fun patch(current: Map<String, Any>, patch: Map<String, Any>): Map<String, Any> {
        val next = specs.applyPatch(current, patch)
        val hadZone = hasZone(current)
        val preset = when {
            hadZone && !hasZone(next) -> mapOf("respawn" to RespawnMode.FREE.name, "roundLength" to OPEN_ROUND_SECONDS)
            !hadZone && hasZone(next) -> mapOf("respawn" to RespawnMode.OFF.name, "roundLength" to ZONE_ROUND_SECONDS)
            else -> emptyMap()
        }
        return next + (preset - patch.keys)
    }

    private fun hasZone(settings: Map<String, Any>): Boolean = settings["zone"] != ZoneMode.OFF.name

    override fun teamCount(settings: Map<String, Any>): Int = ioSettings(settings).let { if (it.mode == IoMode.TEAMS) it.teamCount else 0 }

    override fun playersPickTeams(settings: Map<String, Any>): Boolean = teamCount(settings) > 0 && settings["teamAssignment"] == PICK

    /** A null in a seat is a bot here, and a stand-in may take over any other seat. */
    override val haveBotsSeats = false

    override fun peopleNeeded(settings: Map<String, Any>): Int = when {
        wantedBots(settings) > 0 -> 1
        else -> ioSettings(settings).let { if (it.mode == IoMode.SOLO) IoTuning.MIN_SLOTS else it.teamCount }
    }

    override fun botCount(players: List<LobbyPlayer>, settings: Map<String, Any>): Int =
        SeatPlanner.botCount(humans(players, settings), ioSettings(settings)).coerceAtLeast(0)

    override fun startCheck(players: List<LobbyPlayer>, settings: Map<String, Any>): ErrorCode? =
        when (SeatPlanner.problem(humans(players, settings), ioSettings(settings))) {
            null -> null
            SeatProblem.TOO_MANY_PLAYERS -> ErrorCode.TOO_MANY_PLAYERS
            SeatProblem.NOT_ENOUGH_PLAYERS -> ErrorCode.TOO_FEW_PLAYERS
            SeatProblem.UNKNOWN_TEAM -> ErrorCode.BAD_SETTINGS
        }

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame {
        val ioSettings = ioSettings(settings)
        return SchneaggIoMatch(context, SeatPlanner.plan(humans(players, settings), ioSettings, seed), ioSettings, seed, now)
    }

    /** A team picked earlier doesn't count while the teams are random. */
    private fun humans(players: List<LobbyPlayer>, settings: Map<String, Any>): List<IoHuman> {
        val canPick = playersPickTeams(settings)
        return players.map { IoHuman(it.userId.toHexString(), it.team.takeIf { canPick }) }
    }

    private fun ioSettings(settings: Map<String, Any>): IoSettings {
        fun text(key: String) = settings.getValue(key) as String
        return IoSettings(
            mode = IoMode.valueOf(text("mode")),
            teamCount = text("teamCount").toIntOrNull() ?: AUTO_TEAMS,
            zone = ZoneMode.valueOf(text("zone")),
            roundSeconds = text("roundLength").toInt(),
            bestOf = text("bestOf").toInt(),
            respawn = RespawnMode.valueOf(text("respawn")),
            extras = settings.getValue("extras") as Boolean,
            mapSize = MapSize.valueOf(text("mapSize")),
            bots = wantedBots(settings),
            botLevel = IoBotLevel.valueOf(text("botLevel")),
        )
    }

    private companion object {
        const val AUTO = "AUTO"
        const val AUTO_TEAMS = 2
        const val RANDOM = "RANDOM"
        const val PICK = "PICK"
        const val ZONE_ROUND_SECONDS = "180"
        const val OPEN_ROUND_SECONDS = "300"
    }
}
