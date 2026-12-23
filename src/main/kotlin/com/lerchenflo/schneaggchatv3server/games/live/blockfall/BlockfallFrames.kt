package com.lerchenflo.schneaggchatv3server.games.live.blockfall

import com.fasterxml.jackson.annotation.JsonInclude

/** Payloads of the `game` frames (docs/live-blockfall-frames.md). */
sealed class BlockfallFrame(val t: String) {

    /** The first [pieces], one letter each; the same for everybody. */
    data class Start(val startsAt: Long, val endsAt: Long, val pieces: String, val players: List<PlayerBoard>) : BlockfallFrame("start")

    /** More pieces, beginning with number [from]; only to the player who needs them. */
    data class Pieces(val from: Int, val pieces: String) : BlockfallFrame("pieces")

    /** After every piece that landed. */
    data class Board(val player: PlayerBoard) : BlockfallFrame("board")

    /** [from] sent rows to [userId]. */
    data class Attack(val userId: String, val from: String, val garbage: Garbage) : BlockfallFrame("garbage")

    data class Out(val userId: String) : BlockfallFrame("out")

    data class Snapshot(val startsAt: Long, val endsAt: Long, val players: List<PlayerBoard>) : BlockfallFrame("snapshot")

    data class MatchEnd(val winnerIds: List<String>, val standings: List<Standing>) : BlockfallFrame("matchEnd")

    /**
     * [next] is the number of the piece that falls now, [pending] the garbage on its way. An empty
     * [pending] and a false [isOut] are left out: this is sent after every piece of every player.
     */
    data class PlayerBoard(
        val userId: String,
        val next: Int,
        val cells: String,
        val score: Int,
        val lines: Int,
        @get:JsonInclude(JsonInclude.Include.NON_DEFAULT) val pending: List<Garbage>,
        @get:JsonInclude(JsonInclude.Include.NON_DEFAULT) val isOut: Boolean,
    )

    /**
     * [rows] rows with the same [hole]. They rise with the first piece from [number] on that clears nothing:
     * the one before may already have landed on the phone when this arrives.
     */
    data class Garbage(val number: Int, val rows: Int, val hole: Int)

    data class Standing(val userId: String, val place: Int, val score: Int, val lines: Int, val survivedMillis: Long)
}
