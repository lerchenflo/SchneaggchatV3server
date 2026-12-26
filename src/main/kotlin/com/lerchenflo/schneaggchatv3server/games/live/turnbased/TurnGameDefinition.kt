package com.lerchenflo.schneaggchatv3server.games.live.turnbased

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.engine.botCountSetting
import com.lerchenflo.schneaggchatv3server.games.live.engine.joinRunningSetting
import kotlin.random.Random
import kotlin.time.Clock

/** What all turn-based games share: two seats, a series of rounds, a move timer, and [twists] that can be switched on. */
abstract class TurnGameDefinition<Position : Any>(final override val gameId: String, private val twists: List<String>) : LiveGameDefinition {

    final override val minPlayers = 2
    final override val maxPlayers = 2

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("bestOf", listOf("1", "3", "5"), "3", resetsReady = true),
        SettingSpec.choice("moveSeconds", listOf("10", "20", "30", "60"), "30", resetsReady = true),
    ) + twists.map { SettingSpec.bool(it, default = false, resetsReady = true) } + botCountSetting(maxPlayers) + joinRunningSetting()

    final override fun partySettings(players: Int): Map<String, Any> = mapOf("moveSeconds" to "20")

    final override fun settings(): List<SettingSpec> = specs

    /** [twists]: the ones that are switched on. Everything random comes from [random]. */
    protected abstract fun rules(twists: Set<String>, random: Random): TurnRules<Position>

    final override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame {
        val random = Random(seed)
        return TurnMatch(
            context = context,
            playerIds = players.map { it.userId },
            rules = rules(twists.filter { settings.getValue(it) as Boolean }.toSet(), random),
            bestOf = (settings.getValue("bestOf") as String).toInt(),
            moveMillis = (settings.getValue("moveSeconds") as String).toLong() * 1000,
            random = random,
            now = now,
        )
    }
}
