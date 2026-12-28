package com.lerchenflo.schneaggchatv3server.games.live.runner

import com.lerchenflo.schneaggchatv3server.games.live.engine.BOT_COUNT_SETTING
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
@Order(22)
class RunnerLiveDefinition : LiveGameDefinition {

    override val gameId = "RUNNER_LIVE"
    override val minPlayers = 2
    override val maxPlayers = 8

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }
    internal var track: (RunnerSpeed, List<RunnerItem>, Random, lanes: Int) -> RunnerTrack = ::RunnerTrack

    private val specs = listOf(
        SettingSpec.choice("mode", RunnerMode.entries.map { it.name }, RunnerMode.LAST_RUNNER.name, resetsReady = true),
        SettingSpec.choice("seconds", listOf("90", "120", "180"), "120", resetsReady = true),
        SettingSpec.choice("speed", RunnerSpeed.entries.map { it.name }, RunnerSpeed.NORMAL.name, resetsReady = true),
        SettingSpec.choice("trackLanes", LANE_COUNTS.map { it.toString() }, LANES.toString(), resetsReady = true),
        SettingSpec.bool("items", true, resetsReady = true),
        SettingSpec.bool("pushing", true, resetsReady = true),
        botCountSetting(maxPlayers, default = 3),
        joinRunningSetting(),
    )

    override fun partySettings(players: Int): Map<String, Any> = mapOf(BOT_COUNT_SETTING to "0")

    override fun settings(): List<SettingSpec> = specs

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame {
        val random = Random(seed)
        val speed = RunnerSpeed.valueOf(settings.getValue("speed") as String)
        val mode = RunnerMode.valueOf(settings.getValue("mode") as String)
        val isPushing = settings.getValue("pushing") as Boolean
        val lanes = (settings.getValue("trackLanes") as String).toInt()
        return RunnerMatch(
            context = context,
            playerIds = players.map { it.userId },
            mode = mode,
            speed = speed,
            matchMillis = if (mode == RunnerMode.POINTS) (settings.getValue("seconds") as String).toLong() * 1000 else RunnerMatch.LONGEST_MS,
            track = track(speed, if (settings.getValue("items") as Boolean) mode.items(isPushing) else emptyList(), random, lanes),
            lanes = lanes,
            isPushing = isPushing,
            random = random,
            now = now,
        )
    }
}
