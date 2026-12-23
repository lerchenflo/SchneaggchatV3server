package com.lerchenflo.schneaggchatv3server.games.live.wordle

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
@Order(9)
class WordleLiveDefinition : LiveGameDefinition {

    override val gameId = "WORDLE_LIVE"
    override val minPlayers = 2
    override val maxPlayers = 10

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("language", WordleLanguage.entries.map { it.name }, WordleLanguage.DE.name, resetsReady = true),
        SettingSpec.choice("rounds", listOf("1", "3", "5"), "3", resetsReady = true),
        SettingSpec.choice("roundSeconds", listOf("120", "180", "300"), "180", resetsReady = true),
    )

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame {
        fun text(key: String) = settings.getValue(key) as String
        return WordleMatch(
            context = context,
            playerIds = players.map { it.userId },
            solutions = WordleWords.pick(WordleLanguage.valueOf(text("language")), text("rounds").toInt(), Random(seed)),
            roundMillis = text("roundSeconds").toLong() * 1000,
            now = now,
        )
    }
}
