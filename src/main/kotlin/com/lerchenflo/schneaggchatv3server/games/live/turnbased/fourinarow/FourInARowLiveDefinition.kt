package com.lerchenflo.schneaggchatv3server.games.live.turnbased.fourinarow

import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.RoundOutcome
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.TurnGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.TurnRules
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.random.Random

@Component
@Order(3)
class FourInARowLiveDefinition : TurnGameDefinition<FourInARowRound>("FOUR_IN_A_ROW_LIVE", listOf(POWER_DISCS, BOARD_TWIST, POP_OUT)) {

    override fun rules(twists: Set<String>, random: Random): TurnRules<FourInARowRound> = FourInARowTurnRules(
        config = FourInARowConfig(
            playerCount = 2,
            powerDiscs = POWER_DISCS in twists,
            boardTwist = BOARD_TWIST in twists,
            popOut = POP_OUT in twists,
        ),
        engine = FourInARowEngine(random),
    )

    private companion object {
        const val POWER_DISCS = "powerDiscs"
        const val BOARD_TWIST = "boardTwist"
        const val POP_OUT = "popOut"
    }
}

class FourInARowTurnRules(private val config: FourInARowConfig, private val engine: FourInARowEngine) : TurnRules<FourInARowRound> {

    private enum class MoveKind { DROP, POP_OUT }

    override fun newRound(startingSeat: Int): FourInARowRound = engine.newRound(config, startingSeat)

    override fun move(position: FourInARowRound, fields: FrameFields): FourInARowRound? {
        val column = fields.int("column")
        val move = when (fields.enum<MoveKind>("kind")) {
            MoveKind.DROP -> FourInARowMove.Drop(column, power = if (fields.has("power")) fields.enum<PowerDisc>("power") else null)
            MoveKind.POP_OUT -> FourInARowMove.PopOut(column)
        }
        // The engine returns the same round for a move that is not allowed
        return engine.apply(position, move).takeIf { it !== position }
    }

    override fun skip(position: FourInARowRound): FourInARowRound = engine.apply(position, FourInARowMove.Skip)

    override fun currentSeat(position: FourInARowRound): Int = position.currentPlayer

    /** With two players every side is one seat. */
    override fun outcome(position: FourInARowRound): RoundOutcome? = if (position.isOver) RoundOutcome(position.winnerSide) else null

    override fun board(position: FourInARowRound): FourInARowBoard = position.toBoard()
}
