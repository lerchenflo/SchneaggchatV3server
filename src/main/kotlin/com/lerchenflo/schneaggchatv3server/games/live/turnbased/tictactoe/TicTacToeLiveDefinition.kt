package com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe

import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.BoardBot
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.BoardBotRules
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.Cell
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.RoundOutcome
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.TurnGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.TurnRules
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.math.abs
import kotlin.random.Random

@Component
@Order(2)
class TicTacToeLiveDefinition : TurnGameDefinition<TicTacToeRound>("TIC_TAC_TOE_LIVE", listOf(VANISHING, GRAVITY, BOMBS, CHAOS)) {

    override fun rules(twists: Set<String>, random: Random): TurnRules<TicTacToeRound> = TicTacToeRules(
        config = TicTacToeConfig(
            playerCount = 2,
            vanishing = VANISHING in twists,
            gravity = GRAVITY in twists,
            bombs = BOMBS in twists,
            chaos = CHAOS in twists,
        ),
        engine = TicTacToeEngine(random),
    )

    private companion object {
        const val VANISHING = "vanishing"
        const val GRAVITY = "gravity"
        const val BOMBS = "bombs"
        const val CHAOS = "chaos"
    }
}

class TicTacToeRules(private val config: TicTacToeConfig, private val engine: TicTacToeEngine) : TurnRules<TicTacToeRound> {

    private enum class MoveKind { PLACE, BOMB }

    override fun newRound(startingSeat: Int): TicTacToeRound = engine.newRound(config, startingSeat)

    override fun move(position: TicTacToeRound, fields: FrameFields): TicTacToeRound? {
        val kind = fields.enum<MoveKind>("kind")
        val cell = Cell(fields.int("row"), fields.int("column"))
        val move = when (kind) {
            MoveKind.PLACE -> TicTacToeMove.Place(cell)
            MoveKind.BOMB -> TicTacToeMove.Bomb(cell)
        }
        // The engine returns the same round for a move that is not allowed
        return engine.apply(position, move).takeIf { it !== position }
    }

    override fun skip(position: TicTacToeRound): TicTacToeRound = engine.skip(position)

    override fun currentSeat(position: TicTacToeRound): Int = position.currentPlayer

    override fun outcome(position: TicTacToeRound): RoundOutcome? = if (position.isOver) RoundOutcome(position.winner) else null

    override fun board(position: TicTacToeRound): TicTacToeBoard = position.toBoard()

    private val bot = BoardBot(object : BoardBotRules<TicTacToeRound, TicTacToeMove> {
        // An engine of its own: the bot can't know how the board shifts next
        private val guessing = TicTacToeEngine()

        override fun moves(position: TicTacToeRound): List<TicTacToeMove> {
            val cells = (0 until config.boardSize).flatMap { row -> (0 until config.boardSize).map { Cell(row, it) } }
            val places = cells.filter { engine.landingCell(position, it) == it }.map(TicTacToeMove::Place)
            if (!position.canBomb(position.currentPlayer)) return places
            return places + position.marks.filter { it.owner != position.currentPlayer }.map { TicTacToeMove.Bomb(it.cell) }
        }

        override fun play(position: TicTacToeRound, move: TicTacToeMove) = guessing.apply(position, move)
        override fun winner(position: TicTacToeRound): Int? = position.winner
        override fun currentSeat(position: TicTacToeRound): Int = position.currentPlayer
        override fun asIfOnTurn(position: TicTacToeRound, seat: Int) = position.copy(currentPlayer = seat)

        override fun placeValue(position: TicTacToeRound, move: TicTacToeMove): Double = when (move) {
            is TicTacToeMove.Bomb -> BOMB_VALUE
            is TicTacToeMove.Place -> {
                val middle = (config.boardSize - 1) / 2.0
                -(abs(move.cell.row - middle) + abs(move.cell.column - middle)) % config.boardSize / config.boardSize
            }
        }
    })

    override fun botMove(position: TicTacToeRound, random: Random): Map<String, Any?>? = bot.choose(position, random)?.let { move ->
        val (kind, cell) = when (move) {
            is TicTacToeMove.Place -> MoveKind.PLACE to move.cell
            is TicTacToeMove.Bomb -> MoveKind.BOMB to move.cell
        }
        mapOf("kind" to kind, "row" to cell.row, "column" to cell.column)
    }

    private companion object {
        /** Rather kept for a move that needs it. */
        const val BOMB_VALUE = -2.0
    }
}
