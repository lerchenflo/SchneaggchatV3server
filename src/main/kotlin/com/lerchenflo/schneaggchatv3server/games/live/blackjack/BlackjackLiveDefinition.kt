package com.lerchenflo.schneaggchatv3server.games.live.blackjack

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

/** The chips only exist for one match. */
@Component
@Order(24)
class BlackjackLiveDefinition : LiveGameDefinition {

    override val gameId = "BLACKJACK_LIVE"
    override val minPlayers = 1
    override val maxPlayers = 7

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }
    internal var newShoe: (Random) -> BlackjackShoe = { BlackjackShoe(it) }

    private val specs = listOf(
        SettingSpec.choice("rounds", listOf("5", "10", "20"), "10", resetsReady = true),
        SettingSpec.choice("startChips", listOf("100", "200", "500", "1000", "2000", "5000", "10000"), "1000", resetsReady = true),
        SettingSpec.choice("moveSeconds", listOf("15", "30", "45", "60"), "30", resetsReady = true),
        botCountSetting(maxPlayers),
        joinRunningSetting(),
    )

    override fun partySettings(players: Int): Map<String, Any>? = if (players <= maxPlayers) mapOf("rounds" to "5", "moveSeconds" to "15", "startChips" to "1000") else null

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame {
        fun number(key: String) = (settings.getValue(key) as String).toInt()
        val random = Random(seed)
        return BlackjackMatch(
            context = context,
            playerIds = players.map { it.userId }.shuffled(random),
            rounds = number("rounds"),
            startChips = number("startChips"),
            moveMillis = number("moveSeconds") * 1000L,
            shoe = newShoe(random),
            random = random,
            now = now,
        )
    }
}
