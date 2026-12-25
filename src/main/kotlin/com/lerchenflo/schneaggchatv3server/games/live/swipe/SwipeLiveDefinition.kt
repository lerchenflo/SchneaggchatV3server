package com.lerchenflo.schneaggchatv3server.games.live.swipe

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

/** No highscores: the app knows what is right before anybody swipes, so a changed app could always win. */
@Component
@Order(18)
class SwipeLiveDefinition : LiveGameDefinition {

    override val gameId = "SWIPE_LIVE"
    override val minPlayers = 2
    override val maxPlayers = 50

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(botCountSetting(maxPlayers), joinRunningSetting())

    override fun partySettings(players: Int): Map<String, Any> = emptyMap()

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame =
        SwipeMatch(context, players.map { it.userId }, Random(seed), now)
}
