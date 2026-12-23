package com.lerchenflo.schneaggchatv3server.games.live.schneaggguess

/** Payloads of the `game` frames (contract "SCHNEAGGGUESS_LIVE"). Only [RoundEnd] tells where a photo was taken. */
sealed class GuessFrame(val t: String) {

    data class RoundStart(
        val round: Int,
        val rounds: Int?,
        val mode: GuessMode,
        val regionId: String,
        val photo: Photo,
        val startsAt: Long,
        val endsAt: Long,
        val multiplier: Double,
        val standings: List<Standing>,
    ) : GuessFrame("roundStart")

    /** [endsAt] changes with rush. */
    data class Guessed(val round: Int, val userId: String, val endsAt: Long) : GuessFrame("guessed")

    /** Where a player thinks about guessing. Only for those who watch. */
    data class Pin(val round: Int, val userId: String, val lat: Double, val long: Double) : GuessFrame("pin")

    /** [nextAt] is null after the last round. */
    data class RoundEnd(
        val round: Int,
        val imageId: String,
        val lat: Double,
        val long: Double,
        val mapillaryUrl: String,
        val guesses: List<Guess>,
        val standings: List<Standing>,
        val nextAt: Long?,
    ) : GuessFrame("roundEnd")

    data class Snapshot(
        val round: Int,
        val rounds: Int?,
        val mode: GuessMode,
        val regionId: String,
        val photo: Photo,
        val startsAt: Long,
        val endsAt: Long,
        val multiplier: Double,
        val standings: List<Standing>,
        val guessedUserIds: List<String>,
        val myGuess: Position?,
        val lastRoundEnd: RoundEnd?,
        /** Empty for everybody who still plays. */
        val pins: List<PlayerPin>,
    ) : GuessFrame("snapshot")

    data class MatchEnd(
        val mode: GuessMode,
        val regionId: String,
        val winnerIds: List<String>,
        val standings: List<Standing>,
        val countsForHighscore: Boolean,
    ) : GuessFrame("matchEnd")

    data class Photo(val url: String, val urlExpiresAt: Long, val photographer: String, val panorama: Boolean, val compassAngle: Double?)

    data class PlayerPin(val userId: String, val lat: Double, val long: Double)

    data class Position(val lat: Double, val long: Double)

    data class Guess(val userId: String, val lat: Double?, val long: Double?, val points: Int, val timeMillis: Long?, val damage: Int)

    data class Standing(val userId: String, val place: Int, val totalPoints: Int, val health: Int?, val eliminated: Boolean)
}

enum class GuessMode { POINTS, DUEL }
