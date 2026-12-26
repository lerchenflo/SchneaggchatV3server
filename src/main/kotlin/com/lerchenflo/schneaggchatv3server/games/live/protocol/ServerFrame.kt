package com.lerchenflo.schneaggchatv3server.games.live.protocol

import com.fasterxml.jackson.annotation.JsonProperty
import com.lerchenflo.schneaggchatv3server.games.live.engine.SettingSpec

/** Everything the server sends on `/gamews` (plan section 4.2). Ids are hex strings, times epoch millis. */
sealed class ServerFrame(@get:JsonProperty("type") val type: String) {

    /** [lobbyId]: the lobby the user is still a member of, null when there is none (any more). */
    data class Welcome(
        val protocol: Int,
        val userId: String,
        val serverTime: Long,
        val games: List<GameInfo>,
        val lobbyId: String?,
        /** What an app may use beyond the first version of protocol 1, see [LiveFeatures]. */
        val features: List<String>,
    ) : ServerFrame("welcome")

    data class Time(val id: Int, val serverTime: Long) : ServerFrame("time")

    data class Online(val friendIds: List<String>, val total: Int) : ServerFrame("online")

    data class Lobbies(val items: List<LobbyListItem>) : ServerFrame("lobbies")

    data class LobbyState(
        val lobbyId: String,
        val version: Long,
        val gameId: String,
        val visibility: Visibility,
        val hostId: String,
        val phase: LobbyPhase,
        val startsAt: Long?,
        val settings: Map<String, Any>,
        val members: List<Member>,
        /** People needed to start with the current settings. */
        val minPlayers: Int,
        /** Seats with the current settings, at most the limit of the game. */
        val maxPlayers: Int,
        val botCount: Int,
        val invites: List<InviteState>,
        val suggestions: List<Suggestion>,
        val results: Any?,
        /** Players who want to play again, only in phase ENDED. */
        val rematch: List<String>,
        val kickVotes: List<KickVoteState>,
        /** Viewers, and players who are out, for whom `joinMatch` works right now. */
        val canJoin: List<String>,
        /** Who gets the seat of a computer player at the end of the round. */
        val waitsToJoin: List<String>,
        /** Null outside of a party, also before its first countdown. */
        val party: PartyState?,
    ) : ServerFrame("lobby")

    data class LobbyLeft(val lobbyId: String, val reason: LeaveReason) : ServerFrame("lobbyLeft")

    /** [message]: the inviter's own text, "" = none. */
    data class Invite(val lobbyId: String, val gameId: String, val fromUserId: String, val expiresAt: Long, val message: String) : ServerFrame("invite")

    data class InviteGone(val lobbyId: String) : ServerFrame("inviteGone")

    /** To everybody who is still in the lobby; the vote is no longer in [LobbyState.kickVotes]. */
    data class KickVoteEnded(val lobbyId: String, val userId: String, val result: KickVoteResult) : ServerFrame("kickVoteEnded")

    /** Goes out once and is not kept anywhere. [outOnly]: only players who are out and watchers got it. */
    data class Chat(val lobbyId: String, val userId: String, val text: String, val outOnly: Boolean) : ServerFrame("chat")

    data class Game(val lobbyId: String, val payload: Any) : ServerFrame("game")

    /** [code]: an [ErrorCode] or a code of the running game. */
    data class Error(val code: String, val message: String, val ref: String?) : ServerFrame("error")
}

/**
 * [number] from 1: the game that starts, runs or has just ended, the last one of [games]. [winners]: of every game that is over.
 * [wins]: of everybody who has played along. [nextAt]: when the next countdown begins at the latest. [winnerIds] is null
 * until the party is over.
 */
data class PartyState(
    val number: Int,
    val total: Int,
    val games: List<String>,
    val winners: List<List<String>>,
    val wins: Map<String, Int>,
    val nextAt: Long?,
    val winnerIds: List<String>?,
)

data class GameInfo(
    val gameId: String,
    val minPlayers: Int,
    val maxPlayers: Int,
    val supportsTeams: Boolean,
    val settings: List<SettingSpec>,
)

enum class JoinAs { PLAYER, SPECTATOR, NONE }

data class LobbyListItem(
    val lobbyId: String,
    val gameId: String,
    val hostId: String,
    val visibility: Visibility,
    val phase: LobbyPhase,
    val players: Int,
    val maxPlayers: Int,
    val spectators: Int,
    val joinAs: JoinAs,
    val invited: Boolean,
)

data class Member(
    val userId: String,
    val role: MemberRole,
    val ready: Boolean,
    val team: Int?,
    val connected: Boolean,
    val joinedAt: Long,
    /** Null: nothing chosen. */
    val look: PlayerLook?,
)

/** Only for friends of [userId], for [invitedBy] and for whoever was invited to the lobby as well. */
data class InviteState(val userId: String, val invitedBy: String, val expiresAt: Long, val declined: Boolean)

/** A running vote against [userId]. [voters] are the votes that count right now, [needed] of them kick. */
data class KickVoteState(val userId: String, val startedBy: String, val voters: List<String>, val needed: Int, val expiresAt: Long)

/** [WITHDRAWN]: no vote is left. [LEFT]: the person went by themselves. [CLEARED]: a match started or ended. */
enum class KickVoteResult { KICKED, EXPIRED, WITHDRAWN, LEFT, CLEARED }

data class Suggestion(val userId: String, val gameId: String)

/** [REPLACED]: the user created or joined another lobby. */
enum class LeaveReason { LEFT, KICKED, CLOSED, REPLACED }
