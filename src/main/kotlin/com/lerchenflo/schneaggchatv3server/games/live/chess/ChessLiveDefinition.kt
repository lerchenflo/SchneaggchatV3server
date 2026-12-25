package com.lerchenflo.schneaggchatv3server.games.live.chess

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.engine.botCountSetting
import com.lerchenflo.schneaggchatv3server.games.live.engine.joinRunningSetting
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.random.Random
import kotlin.time.Clock

@Component
@Order(15)
class ChessLiveDefinition : LiveGameDefinition {

    override val gameId = "CHESS_LIVE"
    override val minPlayers = 2
    override val maxPlayers = 2

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        // Minutes for each player
        SettingSpec.choice("clock", listOf("3", "5", "10", "30"), "10", resetsReady = true),
        SettingSpec.choice("bestOf", listOf("1", "3", "5"), "1", resetsReady = true),
        botCountSetting(maxPlayers),
        joinRunningSetting(),
    )

    override fun partySettings(players: Int): Map<String, Any> = mapOf("clock" to "3")

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame = ChessMatch(
        context = context,
        playerIds = players.map { it.userId },
        setup = ChessSetup(
            clockMillis = (settings.getValue("clock") as String).toLong() * 60_000,
            bestOf = (settings.getValue("bestOf") as String).toInt(),
        ),
        random = Random(seed),
        now = now,
    )
}
