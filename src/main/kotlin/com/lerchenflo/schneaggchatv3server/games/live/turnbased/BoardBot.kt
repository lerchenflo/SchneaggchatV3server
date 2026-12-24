package com.lerchenflo.schneaggchatv3server.games.live.turnbased

import com.lerchenflo.schneaggchatv3server.games.live.engine.chance
import kotlin.random.Random

/** The rules of a board game for two, as the bot needs them. */
interface BoardBotRules<Position, Move> {
    fun moves(position: Position): List<Move>
    fun play(position: Position, move: Move): Position

    /** Null while nobody has won. */
    fun winner(position: Position): Int?
    fun currentSeat(position: Position): Int

    /** The same board with the turn given to [seat]. */
    fun asIfOnTurn(position: Position, seat: Int): Position

    /** How good a place [move] is, no matter what else is on the board. */
    fun placeValue(position: Position, move: Move): Double
}

/**
 * Looks two moves ahead: takes a win, stops the other one's win, else plays where it threatens the most.
 * Now and then it overlooks what the other one is up to.
 */
class BoardBot<Position, Move>(private val rules: BoardBotRules<Position, Move>) {

    /** Null when there is no move. */
    fun choose(position: Position, random: Random): Move? {
        val seat = rules.currentSeat(position)
        val options = rules.moves(position).shuffled(random).map { it to rules.play(position, it) }
        options.find { (_, next) -> rules.winner(next) == seat }?.let { return it.first }
        val notLost = options.filter { (_, next) -> rules.winner(next) == null }.ifEmpty { options }
        val candidates = if (random.chance(OVERLOOKS)) notLost else notLost.filterNot { (_, next) -> canOtherWin(next, seat) }.ifEmpty { notLost }
        return candidates.maxByOrNull { (move, next) -> rules.placeValue(position, move) + THREAT_VALUE * threats(next, seat) + random.nextDouble() * WHIM }?.first
    }

    private fun canOtherWin(position: Position, seat: Int): Boolean {
        val other = rules.currentSeat(position).takeIf { it != seat } ?: return false
        return rules.moves(position).any { rules.winner(rules.play(position, it)) == other }
    }

    /** Moves that would win if the other one did nothing. */
    private fun threats(position: Position, seat: Int): Int {
        val again = rules.asIfOnTurn(position, seat)
        return rules.moves(again).count { rules.winner(rules.play(again, it)) == seat }
    }

    private companion object {
        const val OVERLOOKS = 0.15
        const val THREAT_VALUE = 1.5
        const val WHIM = 1.0
    }
}
