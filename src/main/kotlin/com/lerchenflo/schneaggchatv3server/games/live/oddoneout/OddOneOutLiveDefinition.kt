package com.lerchenflo.schneaggchatv3server.games.live.oddoneout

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

/** No highscores: the app has to know the odd tile to draw it, so a changed app could always win. */
@Component
@Order(4)
class OddOneOutLiveDefinition : LiveGameDefinition {

    override val gameId = "ODD_ONE_OUT_LIVE"
    override val minPlayers = 2
    override val maxPlayers = 50

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("rounds", listOf("10", "20", "30"), "20", resetsReady = true),
        SettingSpec.choice("difficulty", OddOneOutLevel.entries.map { it.name }, OddOneOutLevel.MEDIUM.name, resetsReady = true),
        botCountSetting(maxPlayers),
        joinRunningSetting(),
    )

    override fun partySettings(players: Int): Map<String, Any> = emptyMap()

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame = OddOneOutMatch(
        context = context,
        playerIds = players.map { it.userId },
        level = OddOneOutLevel.valueOf(settings.getValue("difficulty") as String),
        rounds = (settings.getValue("rounds") as String).toInt(),
        random = Random(seed),
        now = now,
    )
}
