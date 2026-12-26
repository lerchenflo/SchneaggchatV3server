package com.lerchenflo.schneaggchatv3server.games.live.whowroteit

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.random.Random
import kotlin.time.Clock

@Component
@Order(13)
class WhoWroteItLiveDefinition : LiveGameDefinition {

    override val gameId = "WHO_WROTE_IT_LIVE"
    override val minPlayers = 3
    override val maxPlayers = 10

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("rounds", listOf("1", "2", "3"), "1", resetsReady = true),
        SettingSpec.choice("writeSeconds", SECONDS, "120", resetsReady = true),
        SettingSpec.choice("guessSeconds", SECONDS, "120", resetsReady = true),
    )

    override fun partySettings(players: Int): Map<String, Any> = mapOf("writeSeconds" to "60", "guessSeconds" to "60")

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame = WhoWroteItMatch(
        context = context,
        playerIds = players.map { it.userId },
        setup = WhoWroteItSetup(
            rounds = (settings.getValue("rounds") as String).toInt(),
            writeMillis = (settings.getValue("writeSeconds") as String).toLong() * 1000,
            guessMillis = (settings.getValue("guessSeconds") as String).toLong() * 1000,
        ),
        random = Random(seed),
        now = now,
    )

    private companion object {
        val SECONDS = listOf("60", "120", "180")
    }
}
