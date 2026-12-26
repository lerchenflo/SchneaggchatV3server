package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.blockfall.BlockfallLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.drawguess.DrawGuessLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.oddoneout.OddOneOutLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ClientFrameParser
import com.lerchenflo.schneaggchatv3server.games.live.protocol.LiveRefusal
import com.lerchenflo.schneaggchatv3server.games.live.rodeo.RodeoLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.runner.RunnerLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.schneaggio.SchneaggIoLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.fourinarow.FourInARowLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe.TicTacToeLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.undercover.UndercoverLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.wordle.WordleLiveDefinition
import com.lerchenflo.schneaggchatv3server.games.live.yatzi.YatziCategory
import com.lerchenflo.schneaggchatv3server.games.live.yatzi.YatziLiveDefinition
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode

/** No frame of a client may end the match of the others. */
class LiveHostileInputTest {

    private fun attack(definition: LiveGameDefinition, setClock: (() -> Long) -> Unit, players: Int, stateFrame: String, vararg frames: HostileFrame, settings: String? = null) {
        val world = LiveWorld(definition)
        setClock { world.time }
        val everybody = List(players) { world.player("player$it") }
        world.surviveHostileInput(definition.gameId, everybody, world.player("watcher"), stateFrame, settings, *frames)
    }

    private fun field(name: String): Pair<String, (JsonNode) -> List<Any?>> = name to { state -> listOf(state.get(name)) }
    private fun numbers(name: String, range: IntRange): Pair<String, (JsonNode) -> List<Any?>> = name to { range.toList() }
    private fun texts(name: String, vararg values: String): Pair<String, (JsonNode) -> List<Any?>> = name to { values.map { "\"$it\"" } }

    @Test
    fun `tic tac toe`() = TicTacToeLiveDefinition().let { game ->
        val move = HostileFrame("move", field("round"), field("turn"), texts("kind", "PLACE", "PLACE", "BOMB"), numbers("row", 0..2), numbers("column", 0..2))
        attack(game, { game.now = it }, 2, "state", move, HostileFrame("continue", field("round")), settings = """{"vanishing":true,"gravity":true,"bombs":true,"chaos":true}""")
    }

    @Test
    fun `four in a row`() = FourInARowLiveDefinition().let { game ->
        val move = HostileFrame("move", field("round"), field("turn"), texts("kind", "DROP", "DROP", "POP_OUT"), numbers("column", 0..6), "power" to { listOf("null", "null", "\"BOMB\"") })
        attack(game, { game.now = it }, 2, "state", move, HostileFrame("continue", field("round")), settings = """{"powerDiscs":true,"boardTwist":true,"popOut":true}""")
    }

    @Test
    fun `odd one out`() = OddOneOutLiveDefinition().let { game ->
        attack(game, { game.now = it }, 3, "roundStart", HostileFrame("tap", field("round"), numbers("index", 0..15), numbers("reactionMillis", 100..900)))
    }

    @Test
    fun yatzi() = YatziLiveDefinition().let { game ->
        attack(
            game, { game.now = it }, 3, "state",
            HostileFrame("roll", field("turn"), "keep" to { listOf("[]", "[0]", "[1,4]") }),
            HostileFrame("score", field("turn"), texts("category", *YatziCategory.entries.map { it.name }.toTypedArray())),
        )
    }

    @Test
    fun undercover() = UndercoverLiveDefinition().let { game ->
        val somebody: Pair<String, (JsonNode) -> List<Any?>> = "userId" to { state -> state.get("players").toList().map { it.get("userId") } }
        attack(
            game, { game.now = it }, 4, "state",
            HostileFrame("clue", field("step"), texts("text", "a", "hm hm", "\\uD83D\\uDE00")),
            HostileFrame("vote", field("step"), somebody),
            HostileFrame("guess", field("step"), texts("text", "a")),
        )
    }

    @Test
    fun `schneagg io`() = SchneaggIoLiveDefinition().let { game ->
        attack(game, { game.now = it }, 2, "tick", HostileFrame("steer", numbers("angle", -4..4)), HostileFrame("steer", numbers("angle", -4..4), numbers("x", 0..80), numbers("y", 0..80)))
    }

    @Test
    fun wordle() = WordleLiveDefinition().let { game ->
        attack(game, { game.now = it }, 3, "roundStart", HostileFrame("guess", field("round"), numbers("row", 0..5), texts("word", "KATZE", "aeiou", "ßßßßß", "ﬁﬁﬁﬁﬁ")))
    }

    @Test
    fun blockfall() = BlockfallLiveDefinition().let { game ->
        attack(
            game, { game.now = it }, 3, "board",
            HostileFrame("lock", "number" to { state -> listOf(state.get("player").get("next")) }, numbers("rotation", 0..3), numbers("row", 16..19), numbers("col", 0..9)),
        )
    }

    @Test
    fun `draw and guess`() = DrawGuessLiveDefinition().let { game ->
        val color = numbers("color", 0..11)
        attack(
            game, { game.now = it }, 3, "turnStart",
            HostileFrame("choose", field("turn"), numbers("index", 0..2)),
            HostileFrame(
                "draw", field("turn"), numbers("id", 1..40), texts("kind", "PEN", "PEN", "LINE", "OVAL"), numbers("color", 0..12), "width" to { listOf(6, 12, 24, 48) },
                "isFilled" to { listOf(false, false, true) }, "points" to { listOf("[1,2,3,4]", "[0,0,1000,750]", "[5,5]") },
            ),
            HostileFrame("undo", field("turn")), HostileFrame("clear", field("turn")), HostileFrame("paper", field("turn"), color),
            HostileFrame("guess", field("turn"), texts("text", "a", "ßßß", "\\uD83D\\uDE00")), HostileFrame("like", field("turn")),
        )
    }

    @Test
    fun rodeo() = RodeoLiveDefinition().let { game ->
        attack(
            game, { game.now = it }, 3, "start",
            HostileFrame(
                "ride", numbers("score", 0..200), numbers("distance", 0..2000), numbers("height", 0..40), texts("ride", "HORSE", "FOOT", "MINE_CART"),
                numbers("wounds", 0..4), numbers("gap", 0..45),
            ),
            HostileFrame("charge", numbers("number", 1..3)), HostileFrame("struck", numbers("id", 1..3)),
            HostileFrame("attack", "targetId" to { state -> state.get("riders").toList().map { it.get("userId") } }),
        )
    }

    @Test
    fun runner() = RunnerLiveDefinition().let { game ->
        lateinit var clock: () -> Long
        val at: Pair<String, (JsonNode) -> List<Any?>> = "at" to { listOf(clock()) }
        val epoch = numbers("epoch", 0..3)
        val id = numbers("id", 1..120)
        attack(
            game, { clock = it; game.now = it }, 3, "start",
            HostileFrame("move", numbers("number", 1..200), epoch, at, texts("kind", "LANE", "JUMP", "DUCK"), numbers("lane", 0..4)),
            HostileFrame("hit", epoch, at, id), HostileFrame("slip", epoch, at, id), HostileFrame("take", id),
            HostileFrame("coins", "ids" to { listOf("[1,2,3]", "[40,41,41]", "[]") }), HostileFrame("push", texts("side", "LEFT", "RIGHT"), at), HostileFrame("use", at),
            settings = """{"mode":"POINTS"}""",
        )
    }

    /** Whatever is in a lobby frame: it is carried out or refused, nothing else. */
    @Test
    fun `lobby frames`() {
        val world = LiveWorld(OddOneOutLiveDefinition(), SchneaggIoLiveDefinition())
        val anna = world.player("anna")
        val ben = world.player("ben")
        val random = kotlin.random.Random(1)
        val lobbyId = { anna.received.last { it.get("type").stringValue() == "lobby" }.get("lobbyId").toString() }
        world.lobby("SCHNEAGG_IO", anna, ben)
        val id: Pair<String, () -> List<String>> = "userId" to { listOf("\"${anna.hex}\"", "\"${ben.hex}\"") }
        val lobby: Pair<String, () -> List<String>> = "lobbyId" to { listOf(lobbyId()) }
        val game: Pair<String, () -> List<String>> = "gameId" to { listOf("\"SCHNEAGG_IO\"", "\"ODD_ONE_OUT_LIVE\"") }
        val visibility: Pair<String, () -> List<String>> = "visibility" to { listOf("\"PUBLIC\"", "\"PRIVATE\"") }
        val team: Pair<String, () -> List<String>> = "team" to { listOf("0", "1", "null") }
        val frames: List<Pair<String, List<Pair<String, () -> List<String>>>>> = listOf(
            "createLobby" to listOf(game, visibility), "joinLobby" to listOf(lobby, "asSpectator" to { listOf("true", "false") }), "leaveLobby" to emptyList(),
            "setVisibility" to listOf(visibility), "setGame" to listOf(game),
            "setSettings" to listOf("settings" to { listOf("{\"zone\":\"OFF\"}", "{\"zone\":true}", "{\"rounds\":\"10\"}", "{\"x\":\"y\"}", "{\"teams\":\"\"}") }),
            "setTeam" to listOf(team), "assignTeam" to listOf(id, team), "shuffleTeams" to emptyList(), "setReady" to listOf("ready" to { listOf("true", "false") }),
            "setLook" to listOf("model" to { listOf("0", "7") }, "paint" to { listOf("0", "99") }),
            "setRole" to listOf("role" to { listOf("\"PLAYER\"", "\"SPECTATOR\"") }), "invite" to listOf(id, "message" to { listOf("\"hi\"") }),
            "answerInvite" to listOf(lobby, "accept" to { listOf("true", "false") }), "kick" to listOf(id), "voteKick" to listOf(id, "vote" to { listOf("true", "false") }), "suggestGame" to listOf(game), "chat" to listOf("text" to { listOf("\"hi\"", "\"\"") }),
            "start" to emptyList(), "cancelStart" to emptyList(), "toLobby" to emptyList(), "rematch" to emptyList(), "hello" to listOf("protocol" to { listOf("1") }),
            "game" to listOf("payload" to { listOf("{}", "{\"t\":\"steer\",\"angle\":1}") }),
        )
        repeat(20_000) {
            val (type, fields) = frames.random(random)
            val text = fields.joinToString("") { (name, plausible) -> ",\"$name\":" + if (random.nextInt(5) == 0) hostileValue(random) else plausible().random(random) }
            val frame = "{\"type\":\"$type\"$text}"
            try {
                listOf(anna, ben).random(random).let { it.connection.let { connection -> world.manager.handle(connection, ClientFrameParser.parse(ClientFrameParser.open(frame).node), ref = null) } }
            } catch (_: LiveRefusal) {
                // Fine: anything else would fail the test
            }
            if (random.nextInt(20) == 0) world.pass(500)
        }
    }
}
