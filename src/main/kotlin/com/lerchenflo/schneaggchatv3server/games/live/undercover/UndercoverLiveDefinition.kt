package com.lerchenflo.schneaggchatv3server.games.live.undercover

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.random.Random
import kotlin.time.Clock

@Component
@Order(6)
class UndercoverLiveDefinition : LiveGameDefinition {

    override val gameId = "UNDERCOVER_LIVE"
    override val minPlayers = 3
    override val maxPlayers = 12

    /** Replaced in tests. */
    internal var now: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    private val specs = listOf(
        SettingSpec.choice("language", UndercoverLanguage.entries.map { it.name }, UndercoverLanguage.DE.name, resetsReady = true),
        SettingSpec.choice("undercovers", listOf("0", "1", "2", "3"), "1", resetsReady = true),
        SettingSpec.choice("mrWhites", listOf("0", "1", "2"), "0", resetsReady = true),
        SettingSpec.bool("mrWhiteTip", default = false, resetsReady = true),
        SettingSpec.choice("clueSeconds", listOf("30", "60", "90"), "60", resetsReady = true),
        SettingSpec.choice("voteSeconds", listOf("30", "60", "90"), "60", resetsReady = true),
    )

    /** Everybody says a word in every round: with more people it takes too long. */
    override fun partySettings(players: Int): Map<String, Any>? =
        if (players <= 6) mapOf("clueSeconds" to "30", "voteSeconds" to "30") else null

    override fun settings(): List<SettingSpec> = specs

    override fun peopleNeeded(settings: Map<String, Any>): Int =
        maxOf(minPlayers, setupOf(settings).let { it.undercovers + it.mrWhites } + MIN_CIVILIANS)

    /** With only one civilian the match would be over at once. */
    override fun startCheck(players: List<LobbyPlayer>, settings: Map<String, Any>): ErrorCode? {
        val special = setupOf(settings).let { it.undercovers + it.mrWhites }
        return ErrorCode.BAD_SETTINGS.takeIf { special == 0 || players.size - special < MIN_CIVILIANS }
    }

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame = UndercoverMatch(
        context = context,
        playerIds = players.map { it.userId },
        setup = setupOf(settings),
        random = Random(seed),
        now = now,
    )

    private fun setupOf(settings: Map<String, Any>): UndercoverSetup {
        fun number(key: String) = (settings.getValue(key) as String).toInt()
        return UndercoverSetup(
            language = UndercoverLanguage.valueOf(settings.getValue("language") as String),
            undercovers = number("undercovers"),
            mrWhites = number("mrWhites"),
            hasTip = settings.getValue("mrWhiteTip") as Boolean,
            clueMillis = number("clueSeconds") * 1000L,
            voteMillis = number("voteSeconds") * 1000L,
        )
    }

    private companion object {
        const val MIN_CIVILIANS = 2
    }
}
