package com.lerchenflo.schneaggchatv3server.games.live.turnbased.tictactoe

import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.Cell
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.RoundOutcome
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.TurnGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.TurnRules
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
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
}
