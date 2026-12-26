package com.lerchenflo.schneaggchatv3server.games.live.maze

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.engine.joinRunningSetting
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.random.Random
import kotlin.time.Clock

@Component
@Order(14)
class MazeLiveDefinition : LiveGameDefinition {

    override val gameId = "MAZE_LIVE"
    override val minPlayers = 2
    override val maxPlayers = 10

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("runners", Maze.RUNNER_STARTS.indices.map { (it + 1).toString() }, "1", resetsReady = true),
        SettingSpec.choice("rounds", listOf("1", "3", "5"), "3", resetsReady = true),
        SettingSpec.choice("roundSeconds", listOf("60", "90", "120"), "90", resetsReady = true),
        SettingSpec.bool("fillWithBots", default = true, resetsReady = true),
        joinRunningSetting(),
    )

    override fun partySettings(players: Int): Map<String, Any> = mapOf("fillWithBots" to (players < 4))

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame = MazeMatch(
        context = context,
        playerIds = players.map { it.userId },
        setup = MazeSetup(
            runners = (settings.getValue("runners") as String).toInt(),
            rounds = (settings.getValue("rounds") as String).toInt(),
            roundMillis = (settings.getValue("roundSeconds") as String).toLong() * 1000,
            fillWithBots = settings.getValue("fillWithBots") as Boolean,
        ),
        random = Random(seed),
        now = now,
    )
}
