package com.lerchenflo.schneaggchatv3server.games.live.racer

import com.lerchenflo.schneaggchatv3server.games.live.engine.BOT_COUNT_SETTING
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.engine.applyPatch
import com.lerchenflo.schneaggchatv3server.games.live.engine.botCountSetting
import com.lerchenflo.schneaggchatv3server.games.live.engine.joinRunningSetting
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.random.Random
import kotlin.time.Clock

/** So big a number stays exact in every JSON parser. */
private const val MOST_ROADS = 1L shl 53

/** No highscores: a phone drives its own car, so a changed app could always win. */
@Component
@Order(23)
class RacerLiveDefinition : LiveGameDefinition {

    override val gameId = "RACER_LIVE"
    override val minPlayers = 1
    override val maxPlayers = RacerMatch.MOST_DRIVERS

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("mode", RacerMode.entries.map { it.name }, RacerMode.FINISH.name, resetsReady = true),
        SettingSpec.choice("kilometers", listOf("3", "5", "8"), "5", resetsReady = true),
        SettingSpec.choice("traffic", TrafficDensity.entries.map { it.name }, TrafficDensity.NORMAL.name, resetsReady = true),
        SettingSpec.choice("lanes", (1..MOST_LANES).map { it.toString() }, NORMAL_LANES.toString(), resetsReady = true),
        SettingSpec.choice("curves", RoadCurves.entries.map { it.name }, RoadCurves.NORMAL.name, resetsReady = true),
        SettingSpec.choice("impact", CrashImpact.entries.map { it.name }, CrashImpact.NORMAL.name, resetsReady = true),
        SettingSpec.bool("drift", default = true, resetsReady = true),
        // Off by default as soon as the app says that its side of the land is ready
        SettingSpec.bool("rails", default = true, resetsReady = true),
        SettingSpec.choice("surface", RoadSurface.entries.map { it.name }, RoadSurface.ASPHALT.name, resetsReady = true),
        botCountSetting(maxPlayers, default = 3),
        SettingSpec.choice("botLevel", RacerBotLevel.entries.map { it.name }, RacerBotLevel.MEDIUM.name, resetsReady = true),
        // Only a free ride has seats to give, see RacerMatch.botSeats
        joinRunningSetting(),
    )

    override fun partySettings(players: Int): Map<String, Any> = mapOf(BOT_COUNT_SETTING to "0")

    override fun settings(): List<SettingSpec> = specs

    /** A free ride starts without traffic and a race with it again, unless the host says otherwise. */
    override fun patch(current: Map<String, Any>, patch: Map<String, Any>): Map<String, Any> {
        val next = specs.applyPatch(current, patch)
        val wasFree = current["mode"] == RacerMode.FREE.name
        val isFree = next["mode"] == RacerMode.FREE.name
        val preset = when {
            !wasFree && isFree -> mapOf("traffic" to TrafficDensity.NONE.name)
            wasFree && !isFree && current["traffic"] == TrafficDensity.NONE.name -> mapOf("traffic" to TrafficDensity.NORMAL.name)
            else -> emptyMap()
        }
        return next + (preset - patch.keys)
    }

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame {
        val random = Random(seed)
        val mode = RacerMode.valueOf(settings.getValue("mode") as String)
        val lanes = (settings.getValue("lanes") as String).toInt()
        val finish = if (mode == RacerMode.FINISH) (settings.getValue("kilometers") as String).toDouble() * 1000 else null
        // Not the seed of the match, that one decides about the traffic too
        val road = RacerRoad(random.nextLong(MOST_ROADS), RoadCurves.valueOf(settings.getValue("curves") as String), finish, lanes)
        val surface = RoadSurface.valueOf(settings.getValue("surface") as String)
        // A dirt track has no lanes the traffic could drive in
        val density = if (surface == RoadSurface.DIRT) TrafficDensity.NONE else TrafficDensity.valueOf(settings.getValue("traffic") as String)
        val rules = RaceRules(lanes, CrashImpact.valueOf(settings.getValue("impact") as String), road, hasDrift = settings.getValue("drift") as Boolean, hasTraffic = density.hasTraffic, hasRails = settings.getValue("rails") as Boolean, surface = surface, hasLot = mode == RacerMode.FREE)
        return RacerMatch(
            context = context,
            driverIds = players.map { it.userId }.shuffled(random),
            looks = players.mapNotNull { player -> player.look?.let { player.userId to it } }.toMap(),
            mode = mode,
            finish = finish,
            flow = RacerFlow(density, random, isEndless = mode != RacerMode.FINISH, lanes, rules),
            rules = rules,
            random = random,
            now = now,
            botLevel = RacerBotLevel.valueOf(settings.getValue("botLevel") as String),
        )
    }
}
