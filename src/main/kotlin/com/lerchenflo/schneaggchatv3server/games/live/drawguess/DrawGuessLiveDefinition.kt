package com.lerchenflo.schneaggchatv3server.games.live.drawguess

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
@Order(20)
class DrawGuessLiveDefinition : LiveGameDefinition {

    override val gameId = "DRAW_GUESS_LIVE"
    override val minPlayers = 2
    override val maxPlayers = 12

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("language", DrawLanguage.entries.map { it.name }, DrawLanguage.DE.name, resetsReady = true),
        SettingSpec.choice("rounds", listOf("1", "2", "3", "4"), "2", resetsReady = true),
        SettingSpec.choice("drawSeconds", listOf("45", "60", "80", "120"), "80", resetsReady = true),
        SettingSpec.bool("hints", default = true, resetsReady = true),
        SettingSpec.bool("twists", default = true, resetsReady = true),
        joinRunningSetting(),
    )

    /** Everybody draws equally often: with more people it takes too long. */
    override fun partySettings(players: Int): Map<String, Any>? = when (players) {
        2 -> mapOf("rounds" to "2", "drawSeconds" to "60")
        3, 4 -> mapOf("rounds" to "1", "drawSeconds" to "60")
        5, 6 -> mapOf("rounds" to "1", "drawSeconds" to "45")
        else -> null
    }

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame = DrawGuessMatch(
        context = context,
        playerIds = players.map { it.userId },
        setup = DrawGuessSetup(
            language = DrawLanguage.valueOf(settings.getValue("language") as String),
            rounds = (settings.getValue("rounds") as String).toInt(),
            drawMillis = (settings.getValue("drawSeconds") as String).toLong() * 1000,
            hasHints = settings.getValue("hints") as Boolean,
            hasTwists = settings.getValue("twists") as Boolean,
            maxPlayers = maxPlayers,
        ),
        random = Random(seed),
        now = now,
    )
}
