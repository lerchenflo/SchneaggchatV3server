package com.lerchenflo.schneaggchatv3server.games.live.wordle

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
        SettingSpec.choice("roundSeconds", listOf("60", "120", "180", "300"), "120", resetsReady = true),
        botCountSetting(maxPlayers),
        joinRunningSetting(),
    )

    override fun partySettings(players: Int): Map<String, Any> = emptyMap()

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame {
        fun text(key: String) = settings.getValue(key) as String
        val random = Random(seed)
        val language = WordleLanguage.valueOf(text("language"))
        return WordleMatch(
            context = context,
            playerIds = players.map { it.userId },
            solutions = WordleWords.pick(language, text("rounds").toInt(), random),
            vocabulary = WordleWords.all(language),
            roundMillis = text("roundSeconds").toLong() * 1000,
            random = random,
            now = now,
        )
    }
}
