package com.lerchenflo.schneaggchatv3server.games.live.blockfall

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
@Order(10)
class BlockfallLiveDefinition : LiveGameDefinition {

    override val gameId = "BLOCKFALL_LIVE"
    override val minPlayers = 2
    override val maxPlayers = 8

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }
    internal var pieces: (Random) -> Iterator<Piece> = { random -> generateSequence { Piece.entries.random(random) }.iterator() }

    private val specs = listOf(
        SettingSpec.choice("difficulty", BlockfallDifficulty.entries.map { it.name }, BlockfallDifficulty.MEDIUM.name, resetsReady = true),
        SettingSpec.bool("garbage", true, resetsReady = true),
        SettingSpec.choice("minutes", listOf("3", "5", "10"), "5", resetsReady = true),
        botCountSetting(maxPlayers),
        joinRunningSetting(),
    )

    override fun partySettings(players: Int): Map<String, Any> = mapOf("minutes" to "3")

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame {
        val random = Random(seed)
        return BlockfallMatch(
            context = context,
            playerIds = players.map { it.userId },
            difficulty = BlockfallDifficulty.valueOf(settings.getValue("difficulty") as String),
            hasGarbage = settings.getValue("garbage") as Boolean,
            matchMillis = (settings.getValue("minutes") as String).toLong() * 60_000,
            random = random,
            pieces = pieces(random),
            now = now,
        )
    }
}
