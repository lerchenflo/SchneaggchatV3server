package com.lerchenflo.schneaggchatv3server.games.live.blockfall

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotMove
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.humanMillis
import com.lerchenflo.schneaggchatv3server.games.live.engine.ranked
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/** Fall time of one row at the start, as in the app. */
enum class BlockfallDifficulty(val fallMillis: Long) { LOW(650), MEDIUM(500), HIGH(350) }

/**
 * Everybody gets the same pieces, the last one with room wins. The piece falls on the phone, which only
 * tells where it landed: moved by the server it would lag. The server owns the pieces, the fields and the garbage.
 */
class BlockfallMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val difficulty: BlockfallDifficulty,
    private val hasGarbage: Boolean,
    private val matchMillis: Long,
    private val random: Random,
    /** Endless. */
    private val pieces: Iterator<Piece>,
    private val now: () -> Long,
) : LiveGame {

    private val players = playerIds.map(::BlockfallPlayer)

    /** Who gets the next garbage: whoever got none for the longest time is first. */
    private val targets = ArrayDeque(players.shuffled(random))
    private val pieceOrder = mutableListOf<Piece>()
    private var startsAt = 0L
    private var endsAt = 0L

    override val tickMillis = 100L
    override val botPlayer = Bots()

    override fun start() {
        startsAt = now() + LEAD_MS
        endsAt = startsAt + matchMillis
        players.forEach {
            it.fallingSince = startsAt
            it.piecesSent = PIECES_AHEAD
        }
        context.broadcast(BlockfallFrame.Start(startsAt, endsAt, letters(0, PIECES_AHEAD), boards()))
    }

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val player = playerOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "lock" -> lock(player, fields.int("number"), fields.int("rotation"), fields.int("row"), fields.int("col"))
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun lock(player: BlockfallPlayer, number: Int, rotation: Int, row: Int, col: Int) {
        val time = now()
        when {
            time < startsAt -> return context.sendError(player.id, NOT_RUNNING, "The match has not started")
            !player.isPlaying -> return context.sendError(player.id, OUT, "You are out")
        }
        val isPossible = number == player.next && time - startsAt >= number * MIN_PIECE_MS && rotation in 0 until Placement.ROTATIONS
        val placement = Placement(pieceAt(player.next), rotation, row, col)
        if (!isPossible || !player.canLand(placement)) {
            context.sendError(player.id, BAD_LOCK, "The piece can not have landed there")
            // The app goes on from here
            return context.send(player.id, BlockfallFrame.Board(player.toFrame()))
        }
        land(player, placement)
        finishWhenDecided()
    }

    private fun land(player: BlockfallPlayer, placement: Placement) {
        val landing = player.land(placement)
        player.fallingSince = now()
        sendPieces(player)
        if (landing.isPushedOut || !player.hasRoomFor(pieceAt(player.next))) player.outAt = now()
        context.broadcast(BlockfallFrame.Board(player.toFrame()))
        if (!player.isPlaying) context.broadcast(BlockfallFrame.Out(player.hex))
        if (hasGarbage && landing.attack > 0) attack(player, landing.attack)
    }

    private fun attack(from: BlockfallPlayer, rows: Int) {
        val target = targets.firstOrNull { it.isPlaying && it !== from } ?: return
        targets.remove(target)
        targets += target
        val garbage = target.receive(rows, hole = random.nextInt(BlockfallBoard.COLUMNS))
        context.broadcast(BlockfallFrame.Attack(target.hex, from.hex, garbage))
    }

    // ── Pieces ──

    private fun pieceAt(number: Int): Piece {
        while (pieceOrder.size <= number) pieceOrder += pieces.next()
        return pieceOrder[number]
    }

    private fun letters(from: Int, until: Int): String = (from until until).joinToString("") { pieceAt(it).name }

    /** Nobody knows more than [PIECES_AHEAD] pieces: who is slower could prepare for them. */
    private fun sendPieces(player: BlockfallPlayer) {
        if (player.piecesSent - player.next > PIECES_AHEAD / 2) return
        val until = player.next + PIECES_AHEAD
        context.send(player.id, BlockfallFrame.Pieces(player.piecesSent, letters(player.piecesSent, until)))
        player.piecesSent = until
    }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        playerOf(userId)?.presence?.lost(now())
    }

    override fun onArrive(userId: ObjectId) {
        context.send(userId, BlockfallFrame.Snapshot(startsAt, endsAt, boards()))
        val player = playerOf(userId) ?: return
        player.presence.back()
        if (player.isPlaying) context.send(userId, BlockfallFrame.Pieces(player.next, letters(player.next, player.piecesSent)))
    }

    override fun isOut(userId: ObjectId): Boolean = playerOf(userId)?.isPlaying == false

    override val botSeats: List<BotSeat> get() = context.botSeats(players.filter { it.isPlaying }.sortedByDescending { it.score }.map { it.id })

    /** The piece falls again from the top. */
    override fun onSeatTaken(userId: ObjectId) {
        playerOf(userId)?.fallingSince = maxOf(startsAt, now())
    }

    // ── Time ──

    override fun tick(nowMillis: Long) {
        if (nowMillis < startsAt) return
        players.filter { it.isPlaying }.forEach { player ->
            when {
                player.presence.isGoneForGood(nowMillis) -> knockOut(player)
                nowMillis - player.fallingSince >= longestFall(player) -> land(player, player.straightDown(pieceAt(player.next)))
            }
        }
        if (nowMillis >= endsAt) finish() else finishWhenDecided()
    }

    /** From the top to the bottom without any help, and some time for the way to the server. */
    private fun longestFall(player: BlockfallPlayer): Long {
        val speed = (1 + (player.fallingSince - startsAt) / FASTER_EVERY_MS).coerceAtMost(MAX_SPEED)
        return difficulty.fallMillis / speed * BlockfallBoard.ROWS + LATE_LOCK_MS
    }

    private fun knockOut(player: BlockfallPlayer) {
        player.outAt = now()
        context.broadcast(BlockfallFrame.Out(player.hex))
    }

    // ── Bots ──

    inner class Bots : BotPlayer {
        override fun task(botId: ObjectId): Any? = playerOf(botId)?.takeIf { it.isPlaying }?.next

        override fun plan(botId: ObjectId, random: Random): BotMove? {
            val player = playerOf(botId) ?: return null
            return BotMove(player.fallingSince + random.humanMillis(BOT_PIECE_MS).coerceAtMost(longestFall(player) - LATE_LOCK_MS)) {
                val place = player.botPlacement(pieceAt(player.next), random)
                mapOf("t" to "lock", "number" to player.next, "rotation" to place.rotation, "row" to place.row, "col" to place.col)
            }
        }
    }

    // ── End ──

    private fun finishWhenDecided() {
        // Nobody has to watch bots play it out
        if (players.count { it.isPlaying } <= 1 || players.none { it.isPlaying && !context.isBot(it.id) }) finish()
    }

    private fun finish() {
        val standings = standings()
        val matchEnd = BlockfallFrame.MatchEnd(standings.filter { it.place == 1 }.map { it.userId }, standings)
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    /** Who played longest, then the score; players who are equal in both share a place. */
    private fun standings(): List<BlockfallFrame.Standing> {
        val order = compareByDescending<BlockfallPlayer> { it.outAt ?: Long.MAX_VALUE }.thenByDescending { it.score }
        return players.ranked(order) { player, place ->
            BlockfallFrame.Standing(player.hex, place, player.score, player.lines, survivedMillis = (player.outAt ?: now()) - startsAt)
        }
    }

    private fun playerOf(userId: ObjectId): BlockfallPlayer? = players.find { it.id == userId }

    private fun boards() = players.map { it.toFrame() }

    companion object {
        const val LEAD_MS = 3_000L
        const val PIECES_AHEAD = 10

        /** Nobody lands more than ten pieces per second on average. */
        const val MIN_PIECE_MS = 100L
        const val LATE_LOCK_MS = 3_000L
        const val BOT_PIECE_MS = 1_700L

        /** The app's speed (games/domain/tetris/TetrisEngine.kt). */
        const val FASTER_EVERY_MS = 30_000L
        const val MAX_SPEED = 3L

        const val NOT_RUNNING = "NOT_RUNNING"
        const val OUT = "OUT"
        const val BAD_LOCK = "BAD_LOCK"
    }
}
