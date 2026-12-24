package com.lerchenflo.schneaggchatv3server.games.live.turnbased.fourinarow

import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.BoardBot
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.BoardBotRules
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.RoundOutcome
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.TurnGameDefinition
import com.lerchenflo.schneaggchatv3server.games.live.turnbased.TurnRules
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import kotlin.math.abs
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

    private val bot = BoardBot(object : BoardBotRules<FourInARowRound, FourInARowMove> {
        // An engine of its own: the bot can't know how the board twists next
        private val guessing = FourInARowEngine()

        override fun moves(position: FourInARowRound): List<FourInARowMove> {
            val player = position.currentPlayer
            val columns = 0 until config.columns
            val free = columns.filterNot(position::isColumnFull)
            val powers = PowerDisc.entries.filter { position.canUsePower(player, it) }
            return free.map { FourInARowMove.Drop(it) } +
                powers.flatMap { power -> (if (power == PowerDisc.ANVIL) columns.toList() else free).map { FourInARowMove.Drop(it, power) } } +
                columns.filter { position.canPopOut(player, it) }.map(FourInARowMove::PopOut)
        }

        override fun play(position: FourInARowRound, move: FourInARowMove) = guessing.apply(position, move)
        override fun winner(position: FourInARowRound): Int? = position.winnerSide
        override fun currentSeat(position: FourInARowRound): Int = position.currentPlayer
        override fun asIfOnTurn(position: FourInARowRound, seat: Int) = position.copy(currentPlayer = seat)

        override fun placeValue(position: FourInARowRound, move: FourInARowMove): Double = when (move) {
            is FourInARowMove.Drop -> (if (move.power == null) 0.0 else SPECIAL_VALUE) - abs(move.column - config.columns / 2) * COLUMN_VALUE
            else -> SPECIAL_VALUE
        }
    })

    override fun botMove(position: FourInARowRound, random: Random): Map<String, Any?>? = when (val move = bot.choose(position, random)) {
        is FourInARowMove.Drop -> mapOf("kind" to MoveKind.DROP, "column" to move.column, "power" to move.power)
        is FourInARowMove.PopOut -> mapOf("kind" to MoveKind.POP_OUT, "column" to move.column)
        FourInARowMove.Skip, null -> null
    }

    private companion object {
        /** Power discs and pop-outs: rather kept for a move that needs them. */
        const val SPECIAL_VALUE = -2.0
        const val COLUMN_VALUE = 0.35
    }
}
