package com.lerchenflo.schneaggchatv3server.games.live.protocol

/** What a member chose for themselves in the lobby, like a car. Only the app knows what the numbers mean, for each game something else. */
data class PlayerLook(val model: Int, val paint: Int) {
    companion object {
        private val NUMBERS = 0..99

        fun isPossible(model: Int, paint: Int): Boolean = model in NUMBERS && paint in NUMBERS
    }
}
