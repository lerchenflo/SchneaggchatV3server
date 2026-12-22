package com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe

import com.lerchenflo.schneaggchatv3server.games.live.turnbased.Cell

data class TicTacToeBoard(
    val size: Int,
    val winLength: Int,
    val marks: List<Mark>,
    val nextToVanishId: Long?,
    val bombsUsed: List<Int>,
    val turnsUntilShift: Int?,
    val winLine: List<Cell>,
    val lastPlacedId: Long?,
    val lastBomb: Cell?,
    val lastShift: Shift?,
) {
    data class Mark(val id: Long, val seat: Int, val row: Int, val column: Int)

    data class Shift(val isRow: Boolean, val index: Int, val forward: Boolean)
}

fun TicTacToeRound.toBoard() = TicTacToeBoard(
    size = config.boardSize,
    winLength = config.winLength,
    marks = marks.map { TicTacToeBoard.Mark(it.id, it.owner, it.cell.row, it.cell.column) },
    nextToVanishId = if (isOver) null else nextToVanish(currentPlayer)?.id,
    bombsUsed = bombsUsed.sorted(),
    turnsUntilShift = turnsUntilShift,
    winLine = winLine,
    lastPlacedId = lastPlacedId,
    lastBomb = lastBombCell,
    lastShift = lastShift?.let { TicTacToeBoard.Shift(it.isRow, it.index, it.forward) },
)
