package com.lerchenflo.schneaggchatv3server.games.live.party

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LobbyPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LiveFeatures
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component

/** Chosen like a game, but its matches are those of the games a [Party] draws. */
@Component
@Order(0)
class PartyLiveDefinition : LiveGameDefinition {

    override val gameId = "PARTY_LIVE"
    override val minPlayers = 2
    override val maxPlayers = 8
    override val requiredFeature = LiveFeatures.PARTY

    override fun settings(): List<SettingSpec> = emptyList()

    override fun create(context: LiveGameContext, players: List<LobbyPlayer>, settings: Map<String, Any>, seed: Long): LiveGame =
        error("A party has no match of its own")
}
