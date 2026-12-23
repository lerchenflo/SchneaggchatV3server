package com.lerchenflo.schneaggchatv3server.games.live

import com.lerchenflo.schneaggchatv3server.core.security.requireAuth
import com.lerchenflo.schneaggchatv3server.games.live.lobby.LiveOverview
import com.lerchenflo.schneaggchatv3server.games.live.lobby.LobbyManager
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** What the app asks without opening the game socket. */
@RestController
@RequestMapping("/games/live")
class LiveGameController(private val lobbyManager: LobbyManager, private val friends: LiveFriends) {

    @GetMapping("/overview")
    fun getOverview(): LiveOverview {
        val requesterId = requireAuth()
        return lobbyManager.overview(requesterId, friends.of(requesterId))
    }
}
