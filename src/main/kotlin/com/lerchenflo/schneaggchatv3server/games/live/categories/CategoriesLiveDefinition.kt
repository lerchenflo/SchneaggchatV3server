package com.lerchenflo.schneaggchatv3server.games.live.categories

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.random.Random
import kotlin.time.Clock

/** Stadt-Land-Fluss. */
@Component
@Order(26)
class CategoriesLiveDefinition : LiveGameDefinition {

    override val gameId = "CATEGORIES_LIVE"
    override val minPlayers = 2
    override val maxPlayers = 8

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("rounds", listOf("3", "5", "8", "10"), "5", resetsReady = true),
        SettingSpec.choice("writeSeconds", listOf("60", "90", "120", "180"), "120", resetsReady = true),
        SettingSpec.bool("rareLetters", default = false, resetsReady = true),
        SettingSpec.bool("stopEarly", default = true, resetsReady = true),
    )

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame = CategoriesMatch(
        context = context,
        playerIds = players.map { it.userId },
        setup = CategoriesSetup(
            rounds = (settings.getValue("rounds") as String).toInt(),
            writeMillis = (settings.getValue("writeSeconds") as String).toLong() * 1000,
            hasRareLetters = settings.getValue("rareLetters") as Boolean,
            stopsEarly = settings.getValue("stopEarly") as Boolean,
        ),
        random = Random(seed),
        now = now,
    )
}
