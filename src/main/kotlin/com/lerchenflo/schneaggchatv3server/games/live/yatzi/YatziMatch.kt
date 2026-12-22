package com.lerchenflo.schneaggchatv3server.games.live.yatzi

import com.lerchenflo.schneaggchatv3server.games.live.engine.GameResults
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/** The server rolls and scores; the players take turns against the clock. */
class YatziMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val turnMillis: Long,
    random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Player(val index: Int, val userId: ObjectId) {
        val hex: String = userId.toHexString()

        /** In a row. */
        var missedTurns = 0
        var isSkipped = false

        /** Null while connected. */
        var goneSince: Long? = null

        fun isPlaying(now: Long): Boolean = !isSkipped && goneSince.let { it == null || now - it < COME_BACK_MS }
    }

    /** In turn order, with a random first player. */
    private val players = random.nextInt(playerIds.size).let { playerIds.drop(it) + playerIds.take(it) }.mapIndexed(::Player)
    private val engine = YatziEngine(random)
    private var game = YatziGame(cards = players.map { YatziCard() })
    private var turn = 0
    private var turnEndsAt = 0L
    private var lastTurn: YatziFrame.LastTurn? = null

    private val current: Player get() = players[game.currentPlayer]

    override val tickMillis = 100L

    override fun start() = startTurn(players.first())

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val player = playerOf(userId) ?: return context.sendError(userId, NOT_PLAYER, "Only players can do that")
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "roll" -> roll(player, fields.int("turn"), fields.ints("keep", maxSize = YATZI_DICE).toSet())
            "score" -> score(player, fields.int("turn"), fields.enum<YatziCategory>("category"))
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun roll(player: Player, number: Int, keep: Set<Int>) {
        if (!isTurnOf(player, number)) return context.sendError(player.userId, NOT_YOUR_TURN, "Not your turn")
        game = engine.roll(game, keep) ?: return context.sendError(player.userId, BAD_MOVE, "This roll is not allowed")
        player.missedTurns = 0
        turn++
        context.broadcast(state())
    }

    private fun score(player: Player, number: Int, category: YatziCategory) {
        if (!isTurnOf(player, number)) return context.sendError(player.userId, NOT_YOUR_TURN, "Not your turn")
        if (!enter(category, byTimer = false)) return context.sendError(player.userId, BAD_MOVE, "This category is not free, or nothing is rolled")
        player.missedTurns = 0
        nextTurn()
    }

    private fun isTurnOf(player: Player, number: Int): Boolean = player === current && number == turn

    /** False when the rules don't allow it. */
    private fun enter(category: YatziCategory, byTimer: Boolean): Boolean {
        val points = game.potentialScore(category)
        val scored = engine.score(game, category) ?: return false
        lastTurn = YatziFrame.LastTurn(current.hex, game.dice.map { it.value }, category, points, byTimer)
        game = scored
        return true
    }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        val player = playerOf(userId) ?: return
        if (player.goneSince != null) return
        player.goneSince = now()
        context.broadcast(state())
    }

    override fun onArrive(userId: ObjectId) {
        val player = playerOf(userId)
        if (player?.goneSince != null) {
            player.goneSince = null
            context.broadcast(state())
        }
        context.send(userId, state())
    }

    override fun isOut(userId: ObjectId): Boolean = playerOf(userId)?.isSkipped == true

    // ── Turns ──

    override fun tick(nowMillis: Long) {
        if (endWhenAlone(nowMillis)) return
        // A move the app sends in the last moment still has to arrive
        if (nowMillis >= turnEndsAt + LATE_MOVE_MS) missTurn()
    }

    /** The last one who is there wins; with nobody left there is no winner. */
    private fun endWhenAlone(nowMillis: Long): Boolean {
        val playing = players.filter { it.isPlaying(nowMillis) }
        when (playing.size) {
            0 -> context.abort(ErrorCode.MATCH_ABORTED.name, "Nobody is playing any more")
            // Alone, but the connection is lost as well: they still have time to come back
            1 -> if (playing.single().goneSince == null) finish(lastPlayer = playing.single()) else return false
            else -> return false
        }
        return true
    }

    /** Time up: the server scores the best category for the dice on the table, so nobody holds up the others. */
    private fun missTurn() {
        if (game.rollCount == 0) game = checkNotNull(engine.roll(game, keep = emptySet()))
        enter(game.bestCategory(), byTimer = true)
        current.missedTurns++
        if (current.missedTurns >= MAX_MISSED_TURNS) current.isSkipped = true
        nextTurn()
    }

    private fun nextTurn() {
        val next = (1..players.size).map { players[(game.currentPlayer + it) % players.size] }
            .firstOrNull { !it.isSkipped && game.cards[it.index].free.isNotEmpty() }
        if (next == null) finish(lastPlayer = null) else startTurn(next)
    }

    private fun startTurn(player: Player) {
        game = game.turnOf(player.index)
        turn++
        turnEndsAt = now() + turnMillis
        context.broadcast(state())
    }

    private fun finish(lastPlayer: Player?) {
        val standings = standings(lastPlayer)
        val matchEnd = YatziFrame.MatchEnd(
            reason = if (lastPlayer == null) EndReason.FINISHED else EndReason.LAST_PLAYER,
            winnerIds = standings.filter { it.place == 1 }.map { it.userId },
            standings = standings,
            players = playerFrames(),
        )
        context.broadcast(matchEnd)
        context.finish(GameResults(matchEnd, scores = emptyList()))
    }

    /** Best first, equal totals share a place. The [lastPlayer] is first whatever the points say. */
    private fun standings(lastPlayer: Player?): List<YatziFrame.Standing> {
        val ranked = players.filter { it !== lastPlayer }.sortedByDescending { totalOf(it) }
        val first = listOfNotNull(lastPlayer?.let { YatziFrame.Standing(it.hex, place = 1, totalOf(it)) })
        return first + ranked.map { player ->
            YatziFrame.Standing(player.hex, place = first.size + 1 + ranked.count { totalOf(it) > totalOf(player) }, totalOf(player))
        }
    }

    // ── State ──

    private fun playerOf(userId: ObjectId): Player? = players.find { it.userId == userId }

    private fun totalOf(player: Player): Int = game.cards[player.index].totalScore

    private fun playerFrames() = players.map { player ->
        val card = game.cards[player.index]
        YatziFrame.Player(player.hex, card.scores, card.upperScore, card.bonus, card.totalScore, player.goneSince, player.isSkipped)
    }

    private fun state() = YatziFrame.State(
        turn = turn,
        currentPlayerId = current.hex,
        turnEndsAt = turnEndsAt,
        rollsLeft = game.rollsLeft,
        dice = game.dice.map { YatziFrame.Die(it.value, it.isKept) },
        players = playerFrames(),
        lastTurn = lastTurn,
    )

    companion object {
        const val COME_BACK_MS = 30_000L
        const val LATE_MOVE_MS = 1_000L
        const val MAX_MISSED_TURNS = 3

        const val NOT_PLAYER = "NOT_PLAYER"
        const val NOT_YOUR_TURN = "NOT_YOUR_TURN"
        const val BAD_MOVE = "BAD_MOVE"
    }
}
