package com.lerchenflo.schneaggchatv3server.games.live.turnbased.fourinarow

import com.lerchenflo.schneaggchatv3server.games.live.turnbased.Cell

data class FourInARowBoard(
    val rows: Int,
    val columns: Int,
    val discs: List<BoardDisc>,
    val usedPowers: List<SeatPower>,
    val turnsUntilTwist: Int?,
    val winLine: List<Cell>,
    val lastDroppedId: Long?,
    val lastBlast: Cell?,
    val lastAnvilColumn: Int?,
    val lastTwist: Twist?,
    val lastSkippedSeat: Int?,
) {
    data class BoardDisc(val id: Long, val seat: Int, val row: Int, val column: Int, val joker: Boolean)

    data class SeatPower(val seat: Int, val power: PowerDisc)

    /** [row] and [forward] only for ROW_SLIDE. */
    data class Twist(val kind: TwistKind, val row: Int?, val forward: Boolean?)
}

fun FourInARowRound.toBoard() = FourInARowBoard(
    rows = config.rows,
    columns = config.columns,
    discs = discs.map { FourInARowBoard.BoardDisc(it.id, it.owner, it.cell.row, it.cell.column, it.joker) },
    usedPowers = usedPowers.map { FourInARowBoard.SeatPower(it.player, it.power) },
    turnsUntilTwist = turnsUntilTwist,
    winLine = winLine,
    lastDroppedId = lastDroppedId,
    lastBlast = lastBlast,
    lastAnvilColumn = lastAnvilColumn,
    lastTwist = lastTwist?.toFrame(),
    lastSkippedSeat = lastSkippedPlayer,
)

private fun BoardTwist.toFrame(): FourInARowBoard.Twist {
    val isSlide = kind == TwistKind.ROW_SLIDE
    return FourInARowBoard.Twist(kind, row.takeIf { isSlide }, forward.takeIf { isSlide })
}
