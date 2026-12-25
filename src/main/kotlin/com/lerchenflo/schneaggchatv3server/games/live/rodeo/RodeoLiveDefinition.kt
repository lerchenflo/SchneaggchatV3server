package com.lerchenflo.schneaggchatv3server.games.live.rodeo

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.engine.botCountSetting
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.random.Random
import kotlin.time.Clock

/** No setting for joining a running match: a run can't be taken over from a computer player. */
@Component
@Order(21)
class RodeoLiveDefinition : LiveGameDefinition {

    override val gameId = "SCHNEAGG_RODEO_LIVE"
    override val minPlayers = 2
    override val maxPlayers = 8

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("mode", RodeoMode.entries.map { it.name }, RodeoMode.LAST_RIDER.name, resetsReady = true),
        SettingSpec.choice("level", RodeoLevel.entries.map { it.name }, RodeoLevel.MEDIUM.name, resetsReady = true),
        SettingSpec.bool("attacks", true, resetsReady = true),
        botCountSetting(maxPlayers),
    )

    override fun partySettings(players: Int): Map<String, Any> = emptyMap()

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame = RodeoMatch(
        context = context,
        playerIds = players.map { it.userId },
        mode = RodeoMode.valueOf(settings.getValue("mode") as String),
        level = RodeoLevel.valueOf(settings.getValue("level") as String),
        isAttackOn = settings.getValue("attacks") as Boolean,
        random = Random(seed),
        now = now,
    )
}
