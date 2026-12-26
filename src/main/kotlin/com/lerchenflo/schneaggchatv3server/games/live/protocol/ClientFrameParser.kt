package com.lerchenflo.schneaggchatv3server.games.live.protocol

import com.lerchenflo.schneaggchatv3server.games.live.LiveLimits
import com.lerchenflo.schneaggchatv3server.util.Json
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode

object ClientFrameParser {

    private const val MAX_REF_LENGTH = 32
    private const val MAX_SETTINGS = 20
    private const val MAX_FEATURES = 50

    /** [ref] is echoed in an error this frame causes. */
    class Envelope(val node: JsonNode, val ref: String?)

    fun open(text: String): Envelope {
        val node = try {
            Json.mapper.readTree(text)
        } catch (_: JacksonException) {
            refuse(ErrorCode.BAD_MESSAGE, "Not a JSON object")
        }
        if (node == null || !node.isObject) refuse(ErrorCode.BAD_MESSAGE, "Not a JSON object")
        val ref = node.get("ref")?.takeIf { it.isString }?.stringValue()?.takeIf { it.length <= MAX_REF_LENGTH }
        return Envelope(node, ref)
    }

    fun parse(node: JsonNode): ClientFrame {
        val fields = FrameFields(node)
        return when (val type = fields.string("type")) {
            "hello" -> ClientFrame.Hello(fields.int("protocol"), if (fields.has("features")) fields.strings("features", MAX_FEATURES).toSet() else emptySet())
            "time" -> ClientFrame.Time(fields.int("id"))
            "createLobby" -> ClientFrame.CreateLobby(fields.string("gameId"), fields.enum("visibility"))
            "joinLobby" -> ClientFrame.JoinLobby(
                lobbyId = fields.id("lobbyId"),
                asSpectator = if (node.has("asSpectator")) fields.boolean("asSpectator") else false,
            )
            "leaveLobby" -> ClientFrame.LeaveLobby
            "setVisibility" -> ClientFrame.SetVisibility(fields.enum("visibility"))
            "setGame" -> ClientFrame.SetGame(fields.string("gameId"))
            "setSettings" -> ClientFrame.SetSettings(settings(fields))
            "setTeam" -> ClientFrame.SetTeam(if (fields.has("team")) fields.int("team") else null)
            "assignTeam" -> ClientFrame.AssignTeam(fields.id("userId"), if (fields.has("team")) fields.int("team") else null)
            "shuffleTeams" -> ClientFrame.ShuffleTeams
            "setReady" -> ClientFrame.SetReady(fields.boolean("ready"))
            "setLook" -> ClientFrame.SetLook(if (fields.has("model") || fields.has("paint")) look(fields) else null)
            "setRole" -> ClientFrame.SetRole(fields.enum("role"))
            "invite" -> ClientFrame.Invite(fields.id("userId"), fields.optionalLine("message", LiveLimits.MAX_INVITE_MESSAGE))
            "answerInvite" -> ClientFrame.AnswerInvite(fields.id("lobbyId"), fields.boolean("accept"))
            "kick" -> ClientFrame.Kick(fields.id("userId"))
            "voteKick" -> ClientFrame.VoteKick(fields.id("userId"), fields.boolean("vote"))
            "suggestGame" -> ClientFrame.SuggestGame(if (fields.has("gameId")) fields.string("gameId") else null)
            "chat" -> ClientFrame.Chat(fields.optionalLine("text", LiveLimits.MAX_CHAT_TEXT))
            "start" -> ClientFrame.Start
            "cancelStart" -> ClientFrame.CancelStart
            "toLobby" -> ClientFrame.ToLobby
            "rematch" -> ClientFrame.Rematch
            "joinMatch" -> ClientFrame.JoinMatch(fields.boolean("join"))
            "game" -> ClientFrame.Game(fields.obj("payload"))
            else -> fields.bad("Unknown type ${type.take(20)}")
        }
    }

    private fun look(fields: FrameFields): PlayerLook {
        val (model, paint) = fields.int("model") to fields.int("paint")
        if (!PlayerLook.isPossible(model, paint)) fields.bad("Unknown look")
        return PlayerLook(model, paint)
    }

    private fun settings(fields: FrameFields): Map<String, Any> {
        val patch = fields.obj("settings")
        if (patch.size() !in 1..MAX_SETTINGS) fields.bad("settings must have 1 to $MAX_SETTINGS entries")
        return patch.properties().associate { (key, value) ->
            key to when {
                value.isBoolean -> value.booleanValue()
                value.isString -> value.stringValue()
                else -> fields.bad("A setting must be a text, true or false")
            }
        }
    }
}
