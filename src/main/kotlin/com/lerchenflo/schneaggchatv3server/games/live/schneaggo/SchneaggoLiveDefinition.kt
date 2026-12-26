package com.lerchenflo.schneaggchatv3server.games.live.schneaggo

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
@Order(19)
class SchneaggoLiveDefinition : LiveGameDefinition {

    override val gameId = "SCHNEAGGO_LIVE"
    override val minPlayers = 2
    override val maxPlayers = 50

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("rounds", listOf("1", "3", "5"), "3", resetsReady = true),
        SettingSpec.choice("moveSeconds", listOf("10", "15", "30"), "15", resetsReady = true),
        SettingSpec.bool("stacking", default = true, resetsReady = true),
        SettingSpec.bool("throwIn", default = false, resetsReady = true),
        SettingSpec.bool("schneaggCards", default = true, resetsReady = true),
        SettingSpec.choice("penaltyCards", (0..10).map { it.toString() }, "2", resetsReady = true),
        SettingSpec.bool("messyPile", default = false, resetsReady = true),
        botCountSetting(maxPlayers),
        SettingSpec.choice("botLevel", SchneaggoBotLevel.entries.map { it.name }, SchneaggoBotLevel.MEDIUM.name, resetsReady = true),
        joinRunningSetting(),
    )

    override fun partySettings(players: Int): Map<String, Any> = mapOf("rounds" to "1", "moveSeconds" to "10")

    override fun settings(): List<SettingSpec> = specs

    /** Who sits where is drawn by lot, so the computer players are spread over the table. */
    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame {
        fun number(key: String) = (settings.getValue(key) as String).toInt()
        fun isOn(key: String) = settings.getValue(key) as Boolean
        val random = Random(seed)
        return SchneaggoMatch(
            context = context,
            playerIds = players.map { it.userId }.shuffled(random),
            setup = SchneaggoSetup(
                rounds = number("rounds"),
                moveMillis = number("moveSeconds") * 1000L,
                rules = SchneaggoRules(stacking = isOn("stacking"), throwIn = isOn("throwIn"), penaltyCards = number("penaltyCards")),
                withSchneaggCards = isOn("schneaggCards"),
                hasMessyPile = isOn("messyPile"),
                botLevel = SchneaggoBotLevel.valueOf(settings.getValue("botLevel") as String),
            ),
            random = random,
            now = now,
        )
    }
}
