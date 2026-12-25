package com.lerchenflo.schneaggchatv3server.games.live.tower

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

/** No highscores: the app knows where the bar is, so a changed app could always hit. */
@Component
@Order(11)
class TowerLiveDefinition : LiveGameDefinition {

    override val gameId = "TOWER_LIVE"
    override val minPlayers = 2
    override val maxPlayers = 10

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("towers", listOf("1", "3", "5"), "3", resetsReady = true),
        SettingSpec.choice("difficulty", TowerLevel.entries.map { it.name }, TowerLevel.MEDIUM.name, resetsReady = true),
        SettingSpec.choice("turnSeconds", listOf("5", "10", "20"), "10", resetsReady = true),
        botCountSetting(maxPlayers),
        joinRunningSetting(),
    )

    override fun partySettings(players: Int): Map<String, Any> = mapOf("towers" to if (players <= 3) "3" else "1")

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame = TowerMatch(
        context = context,
        playerIds = players.map { it.userId }.shuffled(Random(seed)),
        startSpeed = TowerLevel.valueOf(settings.getValue("difficulty") as String).startSpeed,
        towers = (settings.getValue("towers") as String).toInt(),
        turnMillis = (settings.getValue("turnSeconds") as String).toLong() * 1000,
        now = now,
    )
}

/** The names are values of a lobby setting. [startSpeed] in units per second, about as fast as the offline game. */
enum class TowerLevel(val startSpeed: Double) { LOW(90.0), MEDIUM(120.0), HIGH(180.0) }
