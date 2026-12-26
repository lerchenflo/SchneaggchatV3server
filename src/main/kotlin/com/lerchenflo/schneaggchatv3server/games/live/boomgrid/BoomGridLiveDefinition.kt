package com.lerchenflo.schneaggchatv3server.games.live.boomgrid

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.engine.botCountSetting
import com.lerchenflo.schneaggchatv3server.games.live.engine.joinRunningSetting
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LiveFeatures
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.random.Random
import kotlin.time.Clock

@Component
@Order(12)
class BoomGridLiveDefinition : LiveGameDefinition {

    override val gameId = "BOOM_GRID_LIVE"
    override val minPlayers = 2
    override val maxPlayers = MOST_PLAYERS

    override val featureForAllSeats = LiveFeatures.BOOM_GRID_SIZE
    override val seatsWithoutFeature = PLAYERS_ON_SMALLEST_GRID

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("rounds", listOf("1", "3", "5"), "3", resetsReady = true),
        SettingSpec.bool("mustMove", default = false, resetsReady = true),
        botCountSetting(maxPlayers),
        joinRunningSetting(),
    )

    override fun partySettings(players: Int): Map<String, Any> = emptyMap()

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame =
        BoomGridMatch(
            context = context,
            playerIds = players.map { it.userId },
            setup = BoomGridSetup(rounds = (settings.getValue("rounds") as String).toInt(), mustMove = settings.getValue("mustMove") as Boolean),
            random = Random(seed),
            now = now,
        )
}
