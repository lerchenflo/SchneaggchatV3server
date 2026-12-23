package com.lerchenflo.schneaggchatv3server.games.live.undercover

/**
 * Payloads of the `game` frames (docs/live-undercover-frames.md). The words and roles are secret until
 * the end: [State] goes to everybody and has no field that could hold one of a living player, [Secret]
 * only ever goes to the player it belongs to.
 */
sealed class UndercoverFrame(val t: String) {

    /** After every change and to everybody who arrives. [step] grows with every phase and every clue. */
    data class State(
        val step: Int,
        val round: Int,
        val phase: UndercoverPhase,
        val phaseEndsAt: Long,
        val currentPlayerId: String?,
        val players: List<Player>,
        val clues: List<Clue>,
        val votedUserIds: List<String>,
        val lastVote: VoteResult?,
        val lastGuess: GuessResult?,
    ) : UndercoverFrame("state")

    /** [word] is null for Mr. White, who gets the [tip] if the host allowed it. */
    data class Secret(val word: String?, val isMrWhite: Boolean, val tip: String?) : UndercoverFrame("secret")

    data class MatchEnd(
        val winner: UndercoverWinner,
        val winnerIds: List<String>,
        val civilianWord: String,
        val undercoverWord: String,
        val players: List<RevealedPlayer>,
        val guesses: List<Guess>,
    ) : UndercoverFrame("matchEnd")

    /** [role] only of players who are out. [goneSince] is null while connected. */
    data class Player(val userId: String, val isAlive: Boolean, val role: UndercoverRole?, val goneSince: Long?)

    /** [text] is null when the time was up. */
    data class Clue(val round: Int, val userId: String, val text: String?)

    /** [outUserId] is null after a tie or without any vote. */
    data class VoteResult(val round: Int, val votes: List<Vote>, val outUserId: String?)

    data class Vote(val userId: String, val targetId: String)

    /** Without the text: an undercover reading their own word in a wrong guess would know their role. */
    data class GuessResult(val userId: String, val isRight: Boolean)

    data class RevealedPlayer(val userId: String, val role: UndercoverRole, val isAlive: Boolean)

    data class Guess(val userId: String, val text: String?, val isRight: Boolean)
}

enum class UndercoverRole { CIVILIAN, UNDERCOVER, MR_WHITE }

enum class UndercoverPhase { READ_WORD, CLUES, VOTING, VOTE_RESULT, MR_WHITE_GUESS }

/** UNDERCOVERS: together with every Mr. White. MR_WHITE: the one who guessed the civilians' word, alone. */
enum class UndercoverWinner { CIVILIANS, UNDERCOVERS, MR_WHITE }
