package com.lerchenflo.schneaggchatv3server.games.live.blockfall

import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import org.bson.types.ObjectId
import kotlin.random.Random

/** Field, points and garbage of one player. */
class BlockfallPlayer(val id: ObjectId) {
    val hex: String = id.toHexString()
    val presence = Presence()

    /** How many pieces of the common order the app has. */
    var piecesSent = 0

    /** Number of the piece that falls now, and since when. */
    var next = 0
        private set
    var fallingSince = 0L

    /** Null while playing. */
    var outAt: Long? = null
    val isPlaying: Boolean get() = outAt == null

    var score = 0
        private set
    var lines = 0
        private set
    private val board = BlockfallBoard()
    private val pending = ArrayDeque<BlockfallFrame.Garbage>()

    /** Whether the falling piece can have landed there. The way to that place is not checked. */
    fun canLand(placement: Placement): Boolean = placement.row >= Placement.SPAWN_ROW && board.rests(placement)

    /** Where the falling piece lands when nobody moves it. */
    fun straightDown(piece: Piece): Placement = board.dropped(Placement.spawn(piece))

    fun botPlacement(piece: Piece, random: Random): Placement = BlockfallBot.choose(board, piece, random) ?: straightDown(piece)

    fun hasRoomFor(piece: Piece): Boolean = board.fits(Placement.spawn(piece))

    data class Landing(val attack: Int, val isPushedOut: Boolean)

    /** The falling piece landed. Cleared rows weaken the garbage on its way first, the rest is the attack. */
    fun land(placement: Placement): Landing {
        val cleared = board.lock(placement)
        lines += cleared
        score += LINE_SCORES[cleared]
        val stays = cleared > 0 || riseUpTo(next)
        next++
        return Landing(attack = weakenPending(ATTACK_ROWS[cleared]), isPushedOut = !stays)
    }

    /** New garbage; the piece that falls now is not affected any more. */
    fun receive(rows: Int, hole: Int): BlockfallFrame.Garbage = BlockfallFrame.Garbage(next + 1, rows, hole).also { pending += it }

    /** False when the field was pushed out at the top. */
    private fun riseUpTo(number: Int): Boolean {
        val due = pending.filter { it.number <= number }
        pending.removeAll(due)
        return due.map { board.rise(it.rows, it.hole) }.all { it }
    }

    /** What is left of [rows]. */
    private fun weakenPending(rows: Int): Int {
        var left = rows
        while (left > 0 && pending.isNotEmpty()) {
            val oldest = pending.removeFirst()
            val taken = minOf(left, oldest.rows)
            left -= taken
            if (oldest.rows > taken) pending.addFirst(oldest.copy(rows = oldest.rows - taken))
        }
        return left
    }

    fun toFrame() = BlockfallFrame.PlayerBoard(hex, next, board.encoded(), score, lines, pending.toList(), isOut = !isPlaying)

    private companion object {
        /** By cleared rows; the points are the app's (games/domain/tetris/TetrisEngine.kt). */
        val LINE_SCORES = listOf(0, 100, 300, 500, 800)
        val ATTACK_ROWS = listOf(0, 0, 1, 2, 4)
    }
}
