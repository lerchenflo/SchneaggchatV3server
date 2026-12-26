package com.lerchenflo.schneaggchatv3server.games.live.protocol

import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode

/** Everything a client may send on `/gamews` (plan section 4.1), checked for types and lengths by [ClientFrameParser]. */
sealed interface ClientFrame {
    /** Asks for the server's clock; [id] comes back with the answer. */
    data class Time(val id: Int) : ClientFrame
    /** [features]: what the app can do beyond the first version, see [LiveFeatures]. */
    data class Hello(val protocol: Int, val features: Set<String>) : ClientFrame
    data class CreateLobby(val gameId: String, val visibility: Visibility) : ClientFrame
    data class JoinLobby(val lobbyId: ObjectId, val asSpectator: Boolean) : ClientFrame
    data object LeaveLobby : ClientFrame
    data class SetVisibility(val visibility: Visibility) : ClientFrame
    data class SetGame(val gameId: String) : ClientFrame

    /** Values are String or Boolean. */
    data class SetSettings(val settings: Map<String, Any>) : ClientFrame
    data class SetTeam(val team: Int?) : ClientFrame
    data class AssignTeam(val userId: ObjectId, val team: Int?) : ClientFrame
    data object ShuffleTeams : ClientFrame
    data class SetReady(val ready: Boolean) : ClientFrame
    /** Null takes it back. */
    data class SetLook(val look: PlayerLook?) : ClientFrame
    data class SetRole(val role: MemberRole) : ClientFrame
    /** [message]: the inviter's own text, "" = none. */
    data class Invite(val userId: ObjectId, val message: String) : ClientFrame
    data class AnswerInvite(val lobbyId: ObjectId, val accept: Boolean) : ClientFrame
    data class Kick(val userId: ObjectId) : ClientFrame
    /** [vote] false takes the own vote back. */
    data class VoteKick(val userId: ObjectId, val vote: Boolean) : ClientFrame
    data class SuggestGame(val gameId: String?) : ClientFrame
    data class Chat(val text: String) : ClientFrame
    data object Start : ClientFrame
    data object CancelStart : ClientFrame
    data object ToLobby : ClientFrame
    data object Rematch : ClientFrame
    /** A viewer wants to play: for a computer player of the running match, or in the next match. [join] false takes a waiting join back. */
    data class JoinMatch(val join: Boolean) : ClientFrame
    data class Game(val payload: JsonNode) : ClientFrame
}

enum class Visibility { PUBLIC, FRIENDS, PRIVATE }

enum class MemberRole { PLAYER, SPECTATOR }

enum class LobbyPhase { LOBBY, STARTING, RUNNING, ENDED }
