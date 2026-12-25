package com.lerchenflo.schneaggchatv3server.games.live.salt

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
@Order(16)
class SaltLiveDefinition : LiveGameDefinition {

    override val gameId = "SALT_LIVE"
    override val minPlayers = 4
    override val maxPlayers = 10

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("impostors", listOf("1", "2"), "1", resetsReady = true),
        SettingSpec.choice("tasks", listOf("3", "4", "5"), "4", resetsReady = true),
        SettingSpec.choice("meetingSeconds", listOf("30", "60", "90"), "60", resetsReady = true),
        SettingSpec.bool("vents", default = true, resetsReady = true),
    )

    override fun partySettings(players: Int): Map<String, Any> = mapOf("tasks" to "3", "meetingSeconds" to "30")

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame = SaltMatch(
        context = context,
        playerIds = players.map { it.userId },
        setup = SaltSetup(
            impostors = (settings.getValue("impostors") as String).toInt(),
            tasks = (settings.getValue("tasks") as String).toInt(),
            meetingSeconds = (settings.getValue("meetingSeconds") as String).toInt(),
            hasVents = settings.getValue("vents") as Boolean,
        ),
        random = Random(seed),
        now = now,
    )
}
