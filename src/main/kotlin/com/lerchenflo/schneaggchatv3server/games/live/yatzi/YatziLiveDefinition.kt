package com.lerchenflo.schneaggchatv3server.games.live.yatzi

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
@Order(5)
class YatziLiveDefinition : LiveGameDefinition {

    override val gameId = "YATZI_LIVE"
    override val minPlayers = 2
    override val maxPlayers = 6

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    /** For the whole turn, with all its rolls. */
    private val specs = listOf(
        SettingSpec.choice("moveSeconds", listOf("30", "60", "90"), "60", resetsReady = true),
        botCountSetting(maxPlayers),
        joinRunningSetting(),
    )

    /** Thirteen turns for everybody take too long with more people. */
    override fun partySettings(players: Int): Map<String, Any>? = if (players == 2) mapOf("moveSeconds" to "30") else null

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame = YatziMatch(
        context = context,
        playerIds = players.map { it.userId },
        turnMillis = (settings.getValue("moveSeconds") as String).toLong() * 1000,
        random = Random(seed),
        now = now,
    )
}
