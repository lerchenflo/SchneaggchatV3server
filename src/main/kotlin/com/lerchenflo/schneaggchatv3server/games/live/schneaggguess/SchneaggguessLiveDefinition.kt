package com.lerchenflo.schneaggchatv3server.games.live.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.engine.botCountSetting
import com.lerchenflo.schneaggchatv3server.games.live.engine.joinRunningSetting
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessRegionService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessService
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.DAILY_REGION_ID
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.time.Clock

@Component
@Order(1)
class SchneaggguessLiveDefinition(
    private val schneaggguessService: SchneaggguessService,
    private val regionService: SchneaggguessRegionService,
    private val photos: GuessPhotos,
    /** Only for test runs: every round takes this long. 0 = the lobby's setting. */
    @param:Value("\${schneaggchat.livegames.test-round-seconds:0}") private val testRoundSeconds: Long,
) : LiveGameDefinition {

    override val gameId = "SCHNEAGGGUESS_LIVE"
    override val minPlayers = 1
    override val maxPlayers = 50

    private class Listed(val regionIds: List<String>, val readAt: Long)

    @Volatile private var listed = Listed(emptyList(), readAt = 0)

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    /** The region list costs one count per region, and it only changes when a pool fills up. One caller reads, the others wait. */
    @Synchronized
    override fun refreshSettings() {
        val maxAge = if (listed.regionIds.isEmpty()) EMPTY_LIST_AGE_MS else LIST_AGE_MS
        if (now() - listed.readAt < maxAge) return
        listed = Listed(schneaggguessService.listedRegions().map { it.id }, now())
    }

    override fun partySettings(players: Int): Map<String, Any> = emptyMap()

    override fun settings(): List<SettingSpec> {
        val regionIds = listed.regionIds
        return listOf(
            SettingSpec.choice("mode", GuessMode.entries.map { it.name }, GuessMode.POINTS.name, resetsReady = true),
            SettingSpec.choice("region", regionIds, DAILY_REGION_ID.takeIf { it in regionIds } ?: regionIds.firstOrNull().orEmpty(), resetsReady = true),
            SettingSpec.choice("roundSeconds", listOf("10", "20", "30", "60", "90", "120"), "30", resetsReady = false),
            SettingSpec.bool("rush", default = false, resetsReady = false),
            SettingSpec.bool("livePins", default = true, resetsReady = false),
            botCountSetting(maxPlayers),
            joinRunningSetting(),
        )
    }

    override fun startCheck(players: List<LobbyPlayer>, settings: Map<String, Any>): ErrorCode? =
        if (settings["region"] in listed.regionIds) null else ErrorCode.NO_REGION

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame {
        val seconds = testRoundSeconds.takeIf { it > 0 } ?: (settings.getValue("roundSeconds") as String).toLong()
        return GuessMatch(
            context = context,
            playerIds = players.map { it.userId },
            rules = GuessRules(
                mode = GuessMode.valueOf(settings.getValue("mode") as String),
                region = checkNotNull(regionService.find(settings.getValue("region") as String)),
                roundMillis = seconds * 1000,
                rush = settings.getValue("rush") as Boolean,
                livePins = settings.getValue("livePins") as Boolean,
            ),
            photos = photos,
            now = now,
        )
    }

    private companion object {
        const val LIST_AGE_MS = 60_000L
        const val EMPTY_LIST_AGE_MS = 5_000L
    }
}
