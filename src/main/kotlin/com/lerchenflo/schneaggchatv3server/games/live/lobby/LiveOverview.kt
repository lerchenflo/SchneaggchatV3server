package com.lerchenflo.schneaggchatv3server.games.live.lobby

/** What goes on right now. [openLobbies] are those the asking user may see and whose match has not started. */
data class LiveOverview(val playersOnline: Int, val openLobbies: Int, val runningMatches: Int)
