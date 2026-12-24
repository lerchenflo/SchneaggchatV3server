package com.lerchenflo.schneaggchatv3server.games.live.tarock

/** The smallest things a player can decide. */
sealed interface TarockMove {
    /** Null: pass. */
    data class Bid(val contract: TarockContract?) : TarockMove
    data class Call(val card: TarockCard) : TarockMove

    /** Null: give up. */
    data class TakeHalf(val index: Int?) : TarockMove
    data class LayAway(val card: TarockCard) : TarockMove
    data class Announce(val bonus: TarockBonus) : TarockMove
    data class Double(val target: DoubleTarget) : TarockMove

    /** Has nothing more to announce or to double. */
    data object Good : TarockMove
    data class Play(val card: TarockCard) : TarockMove
}

/**
 * A round with what its current seat has in mind but not done yet: to lay away or to announce is one move of the round, but one
 * small choice after the other for a computer player. So it can find every combination without trying them all.
 */
data class TarockDecision(
    val round: TarockRound,
    val away: Set<TarockCard> = emptySet(),
    val bonuses: Set<TarockBonus> = emptySet(),
    val doubles: Set<DoubleTarget> = emptySet(),
) {
    val moves: List<TarockMove>
        get() = when (round.phase) {
            TarockPhase.BIDDING -> round.possibleBids.map(TarockMove::Bid) + if (round.canPass) listOf(TarockMove.Bid(null)) else emptyList()
            TarockPhase.CALLING_KING -> round.callable.map(TarockMove::Call)
            TarockPhase.CHOOSING_TALON -> round.talon.indices.map(TarockMove::TakeHalf) + if (round.canGiveUp) listOf(TarockMove.TakeHalf(null)) else emptyList()
            TarockPhase.LAYING_AWAY -> ((round.mustLayAway - away).ifEmpty { round.canLayAway - away }).map(TarockMove::LayAway)
            TarockPhase.ANNOUNCING -> possibleBonuses.map(TarockMove::Announce) + (round.possibleDoubles - doubles).map(TarockMove::Double) + TarockMove.Good
            else -> round.playable.map(TarockMove::Play)
        }

    private val possibleBonuses: List<TarockBonus>
        get() = (round.possibleBonuses - bonuses).filter { bonus ->
            when {
                TarockBonus.VALAT in bonuses -> bonus !in TarockBonus.PART_OF_VALAT
                bonus == TarockBonus.VALAT -> bonuses.none { it in TarockBonus.PART_OF_VALAT }
                else -> true
            }
        }

    /** [move] is one of [moves]. */
    fun after(move: TarockMove): TarockDecision = when (move) {
        is TarockMove.LayAway -> (away + move.card).let { cards -> if (cards.size < round.layAwayCount) copy(away = cards) else done(round.layAway(cards)) }
        is TarockMove.Announce -> copy(bonuses = bonuses + move.bonus)
        is TarockMove.Double -> copy(doubles = doubles + move.target)
        is TarockMove.Bid -> done(if (move.contract == null) round.pass() else round.bid(move.contract))
        is TarockMove.Call -> done(round.call(move.card))
        is TarockMove.TakeHalf -> done(if (move.index == null) round.giveUp() else round.chooseHalf(move.index))
        TarockMove.Good -> done(round.announce(bonuses, doubles))
        is TarockMove.Play -> done(round.play(move.card))
    }

    private fun done(next: TarockRound?) = TarockDecision(checkNotNull(next) { "Only what is allowed" })
}
