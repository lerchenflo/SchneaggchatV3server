package com.lerchenflo.schneaggchatv3server.games.live.tarock

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.engine.joinRunningSetting
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.random.Random
import kotlin.time.Clock

@Component
@Order(17)
class TarockLiveDefinition : LiveGameDefinition {

    override val gameId = "TAROCK_LIVE"
    override val minPlayers = 1
    override val maxPlayers = TAROCK_SEATS

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        // Everybody deals equally often
        SettingSpec.choice("rounds", listOf("4", "8", "12", "16"), "8", resetsReady = true),
        SettingSpec.choice("moveSeconds", listOf("80", "120", "240"), "120", resetsReady = true),
        SettingSpec.bool("bots", default = true, resetsReady = true),
        SettingSpec.choice("botLevel", TarockBotLevel.entries.map { it.name }, TarockBotLevel.MEDIUM.name, resetsReady = true),
        SettingSpec.bool("messyPile", default = false, resetsReady = true),
        joinRunningSetting(),
        SettingSpec.bool(DOUBLING, default = true, resetsReady = true),
    ) + SWITCHABLE_CONTRACTS.map { SettingSpec.bool(it.settingKey, default = true, resetsReady = true) }

    override fun settings(): List<SettingSpec> = specs

    override fun peopleNeeded(settings: Map<String, Any>): Int = if (hasBots(settings)) 1 else TAROCK_SEATS

    override fun botCount(players: List<LobbyPlayer>, settings: Map<String, Any>): Int =
        if (hasBots(settings)) (TAROCK_SEATS - players.size).coerceAtLeast(0) else 0

    override fun startCheck(players: List<LobbyPlayer>, settings: Map<String, Any>): ErrorCode? =
        if (players.size < peopleNeeded(settings)) ErrorCode.TOO_FEW_PLAYERS else null

    /** Who sits where is drawn by lot, as at a real table. */
    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame {
        val random = Random(seed)
        return TarockMatch(
            context = context,
            seatedPlayers = (players.map { it.userId } + List(TAROCK_SEATS - players.size) { null }).shuffled(random),
            setup = TarockSetup(
                rounds = (settings.getValue("rounds") as String).toInt(),
                moveMillis = (settings.getValue("moveSeconds") as String).toLong() * 1000,
                hasMessyPile = settings.getValue("messyPile") as Boolean,
                botLevel = TarockBotLevel.valueOf(settings.getValue("botLevel") as String),
                rules = TarockRules(
                    switchedOff = SWITCHABLE_CONTRACTS.filterNot { settings.getValue(it.settingKey) as Boolean }.toSet(),
                    hasDoubling = settings.getValue(DOUBLING) as Boolean,
                ),
            ),
            random = random,
            now = now,
        )
    }

    private fun hasBots(settings: Map<String, Any>): Boolean = settings.getValue("bots") as Boolean

    private companion object {
        const val DOUBLING = "doubling"
        val SWITCHABLE_CONTRACTS = TarockContract.entries - TarockContract.RUFER

        /** Part of the protocol. */
        val TarockContract.settingKey: String get() = "contract_$name"
    }
}
