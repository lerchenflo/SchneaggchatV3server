package com.lerchenflo.schneaggchatv3server.games.live.yatzi

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotMove
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LATE_INPUT_MS
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.engine.TAKEOVER_TURN_MS
import com.lerchenflo.schneaggchatv3server.games.live.engine.humanMillis
import com.lerchenflo.schneaggchatv3server.games.live.engine.ranked
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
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

        val presence = Presence()

        fun isPlaying(now: Long): Boolean = !isSkipped && !presence.isGoneForGood(now)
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
    override val botPlayer = Bots()

    override fun start() = startTurn(players.first())

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val player = playerOf(userId) ?: return context.refuseSpectator(userId)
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
        player.presence.lost(now())
        context.broadcast(state())
    }

    override fun onArrive(userId: ObjectId) {
        val player = playerOf(userId)
        if (player?.presence?.goneSince != null) {
            player.presence.back()
            context.broadcast(state())
        }
        context.send(userId, state())
    }

    override fun isOut(userId: ObjectId): Boolean = playerOf(userId)?.isSkipped == true

    override val botSeats: List<BotSeat> get() = context.botSeats(players.filterNot { it.isSkipped }.sortedByDescending(::totalOf).map { it.userId })

    override fun onSeatTaken(userId: ObjectId) {
        if (current.userId == userId) turnEndsAt = maxOf(turnEndsAt, now() + TAKEOVER_TURN_MS)
    }

    // ── Turns ──

    override fun tick(nowMillis: Long) {
        if (endWhenAlone(nowMillis)) return
        if (nowMillis >= turnEndsAt + LATE_INPUT_MS) missTurn()
    }

    /** The last one who is there wins; with nobody left there is no winner. */
    private fun endWhenAlone(nowMillis: Long): Boolean {
        val playing = players.filter { it.isPlaying(nowMillis) }
        when (playing.size) {
            0 -> context.abort(ErrorCode.MATCH_ABORTED.name, "Nobody is playing any more")
            // Alone, but the connection is lost as well: they still have time to come back
            1 -> if (playing.single().presence.goneSince == null) finish(lastPlayer = playing.single()) else return false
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
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    /** Best first, equal totals share a place. The [lastPlayer] is first whatever the points say. */
    private fun standings(lastPlayer: Player?): List<YatziFrame.Standing> {
        val order = compareByDescending<Player> { it === lastPlayer }.thenByDescending { totalOf(it) }
        return players.ranked(order) { player, place -> YatziFrame.Standing(player.hex, place, totalOf(player)) }
    }

    // ── Bots ──

    inner class Bots : BotPlayer {
        override fun task(botId: ObjectId): Any? = turn.takeIf { current.userId == botId }

        override fun plan(botId: ObjectId, random: Random): BotMove {
            val action = when (val decision = YatziBot.decide(game, random)) {
                is YatziDecision.Roll -> mapOf("t" to "roll", "turn" to turn, "keep" to decision.keep)
                is YatziDecision.Score -> mapOf("t" to "score", "turn" to turn, "category" to decision.category)
            }
            return BotMove(now() + random.humanMillis(BOT_THINKS_MS).coerceAtMost(turnMillis / 5)) { action }
        }
    }

    // ── State ──

    private fun playerOf(userId: ObjectId): Player? = players.find { it.userId == userId }

    private fun totalOf(player: Player): Int = game.cards[player.index].totalScore

    private fun playerFrames() = players.map { player ->
        val card = game.cards[player.index]
        YatziFrame.Player(player.hex, card.scores, card.upperScore, card.bonus, card.totalScore, player.presence.goneSince, player.isSkipped)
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
        const val MAX_MISSED_TURNS = 3

        /** Also the time for the others to see the dice. */
        const val BOT_THINKS_MS = 2_000L

        const val NOT_YOUR_TURN = "NOT_YOUR_TURN"
        const val BAD_MOVE = "BAD_MOVE"
    }
}
