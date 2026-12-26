package com.lerchenflo.schneaggchatv3server.cardai

import com.lerchenflo.schneaggchatv3server.games.live.tarock.DoubleTarget
import com.lerchenflo.schneaggchatv3server.games.live.tarock.PAGAT
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TAROCK_SEATS
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockBonus
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockCard
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockContract
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockKind
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockPhase
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockRound
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockSeatView
import com.lerchenflo.schneaggchatv3server.games.live.tarock.resultOf
import kotlin.random.Random

/**
 * Decides for a computer player: deals the cards it can't see at random, plays the round to its end for every
 * option and takes what brought the most on average. Was the computer player before the trained one, now an opponent in the training and the arena.
 */
class TarockBrain(private val random: Random) {

    /** Null: pass. */
    fun chooseBid(round: TarockRound): TarockContract? {
        val hand = round.hands[round.currentSeat]
        val seat = round.currentSeat
        val contracts = round.possibleBids.filter { isThinkable(it, hand) }
        val worth = worthOf(contracts, round, BID_DEALS) { deal, contract -> deal.withContract(contract, seat) }
        val (best, value) = contracts.zip(worth).maxByOrNull { (contract, value) -> value - caution(contract) } ?: return null
        return best.takeIf { !round.canPass || value > caution(best) }
    }

    /** Playing against somebody who only follows rules of thumb looks easier than it is. */
    private fun caution(contract: TarockContract): Double = when {
        contract.isForehandOnly && contract != TarockContract.SECHSERDREIER -> 0.0
        contract.kind == TarockKind.NEGATIVE -> contract.value * NEGATIVE_CAUTION
        else -> contract.value * POSITIVE_CAUTION
    }

    private fun isThinkable(contract: TarockContract, hand: List<TarockCard>): Boolean {
        val tarocks = hand.count { it.isTarock }
        val strength = strengthOf(hand)
        return when (contract) {
            TarockContract.RUFER, TarockContract.TRISCHAKEN -> true
            TarockContract.SECHSERDREIER -> strength >= 9
            TarockContract.SOLORUFER -> tarocks >= 5 && hand.any { it.isTrull && it != PAGAT }
            TarockContract.PAGATRUFER -> tarocks >= 6
            TarockContract.UHURUFER -> tarocks >= 7
            TarockContract.KAKADURUFER, TarockContract.QUAPILRUFER -> tarocks >= 8
            TarockContract.DREIER -> strength >= 11
            TarockContract.SOLODREIER -> strength >= 14
            TarockContract.FARBENDREIER -> tarocks <= 4 && hand.count { it.isKing } >= 2
            TarockContract.FARBENSOLO -> tarocks <= 3 && hand.count { it.isKing } >= 3
            else -> tarocks <= 5
        }
    }

    /** The "rule of 12": every Tarock and king one, every high Tarock two. */
    private fun strengthOf(hand: List<TarockCard>): Int = hand.count { it.isTarock } + hand.count { it.isTarock && it.rank >= HIGH_TAROCK } + hand.count { it.isKing }

    fun chooseCalled(round: TarockRound): TarockCard = bestOf(round.callable, round, FEW_DEALS) { deal, card -> deal.call(card) }

    /** Null: give up. */
    fun chooseHalf(round: TarockRound): Int? =
        bestOf(round.talon.indices.toList<Int?>() + if (round.canGiveUp) listOf(null) else emptyList(), round, FEW_DEALS) { deal, half -> if (half == null) deal.giveUp() else deal.chooseHalf(half) }

    fun chooseAway(round: TarockRound): Set<TarockCard> {
        val must = round.mustLayAway.toSet()
        val free = round.canLayAway - must
        val count = round.layAwayCount
        val options = buildList {
            add(TarockTactics.chooseAway(round))
            add((must + free.sortedByDescending { it.points }).take(count).toSet())
            add((must + free.sortedBy { it.points }).take(count).toSet())
            repeat(RANDOM_WAYS) { add((must + free.shuffled(random).sortedBy { it.suit == round.calledCard?.suit }).take(count).toSet()) }
        }.distinct()
        return bestOf(options, round, FEW_DEALS) { deal, cards -> deal.layAway(cards) }
    }

    /** At most one thing at once, and only when it is clearly better than to say nothing. */
    fun chooseAnnouncement(round: TarockRound): Pair<Set<TarockBonus>, Set<DoubleTarget>> {
        val nothing = emptySet<TarockBonus>() to emptySet<DoubleTarget>()
        val bonuses = round.possibleBonuses
        val doubles = round.possibleDoubles.filter { round.factorOf(it) <= HIGHEST_DOUBLED }
        if (bonuses.isEmpty() && doubles.isEmpty()) return nothing
        val options = listOf(nothing) + bonuses.map { setOf(it) to emptySet<DoubleTarget>() } + doubles.map { emptySet<TarockBonus>() to setOf(it) }
        val worth = worthOf(options, round, BID_DEALS, ::imagineStrongDeclarer) { deal, (bonus, double) -> deal.announce(bonus, double) }
        val needed = listOf(0.0) + bonuses.map { stakeOf(round, DoubleTarget(it)) * SURE_ENOUGH_TO_ANNOUNCE } + doubles.map { stakeOf(round, it) * sureEnoughToDouble(round.factorOf(it)) }
        val gains = worth.indices.map { worth[it] - worth[0] - needed[it] }
        return options[gains.indices.maxBy(gains::get)]
    }

    /** What the current seat wins or loses with [target] as it is now. */
    private fun stakeOf(round: TarockRound, target: DoubleTarget): Double {
        val contract = checkNotNull(round.contract)
        val value = target.bonus?.let { if (it == TarockBonus.VALAT) contract.value else it.value * contract.bonusFactor } ?: contract.value
        val opponents = if (round.currentSeat == round.declarer && !contract.hasPartner && target.seat == null) TAROCK_SEATS - 1 else 1
        return value.toDouble() * round.factorOf(target) * opponents
    }

    /** The share of sure wins over losses. Whoever plays the game or answers knows the own strength better than an imagined deal shows. */
    private fun sureEnoughToDouble(factor: Int): Double = if (factor == 1) 0.75 else 0.9

    fun chooseCard(round: TarockRound): TarockCard = bestOf(round.playable, round, CARD_DEALS) { deal, card -> deal.play(card) }

    private fun <T> bestOf(options: List<T>, round: TarockRound, deals: Int, choose: (TarockRound, T) -> TarockRound?): T {
        if (options.size == 1) return options.single()
        val worth = worthOf(options, round, deals, choose = choose)
        return options[worth.indices.maxBy(worth::get)]
    }

    /** All options are tried with the same deals, so luck doesn't decide between them. */
    private fun <T> worthOf(
        options: List<T>,
        round: TarockRound,
        deals: Int,
        imagine: (TarockSeatView) -> TarockRound = { it.imagine(random) },
        choose: (TarockRound, T) -> TarockRound?,
    ): List<Double> {
        val view = TarockSeatView(round)
        val sums = DoubleArray(options.size)
        repeat(deals) {
            val deal = imagine(view)
            options.forEachIndexed { index, option -> sums[index] += worthOf(playOut(checkNotNull(choose(deal, option)) { "Only allowed options" }), view.seat) }
        }
        return sums.map { it / deals }
    }

    /** Nobody bids with a weak hand, so of a few deals it takes the one where the declarer has the best. */
    private fun imagineStrongDeclarer(view: TarockSeatView): TarockRound = List(DEALS_FOR_STRONG_DECLARER) { view.imagine(random) }.maxBy { deal ->
        val strength = deal.hands[checkNotNull(deal.declarer)].let { hand -> if (deal.contract?.kind == TarockKind.COLOR) hand.sumOf { it.points } else strengthOf(hand) }
        if (deal.contract?.kind == TarockKind.NEGATIVE) -strength else strength
    }

    /** What it brings, and a little for the points, so a lost or won game is still played well. */
    private fun worthOf(round: TarockRound, seat: Int): Double {
        val result = resultOf(round)
        val ahead = when (result.thirds.size) {
            0 -> 0
            2 -> (result.thirds[0] - result.thirds[1]) * if (round.isOnDeclarersSide(seat)) 1 else -1
            else -> -result.thirds[seat]
        }
        return result.changes[seat] + ahead * POINTS_WEIGHT
    }

    private fun playOut(start: TarockRound): TarockRound {
        var round = start
        while (!round.isOver) round = checkNotNull(nextByRuleOfThumb(round)) { "Tactics only do what is allowed" }
        return round
    }

    private fun nextByRuleOfThumb(round: TarockRound): TarockRound? = when (round.phase) {
        TarockPhase.CALLING_KING -> round.call(TarockTactics.chooseCalled(round))
        TarockPhase.CHOOSING_TALON -> round.chooseHalf(TarockTactics.chooseHalf(round))
        TarockPhase.LAYING_AWAY -> round.layAway(TarockTactics.chooseAway(round))
        TarockPhase.ANNOUNCING -> round.announce(emptySet(), emptySet())
        else -> round.play(TarockTactics.chooseCard(round))
    }

    private companion object {
        const val BID_DEALS = 24
        const val FEW_DEALS = 12
        const val CARD_DEALS = 12
        const val RANDOM_WAYS = 5
        const val DEALS_FOR_STRONG_DECLARER = 4
        const val HIGH_TAROCK = 16
        const val POSITIVE_CAUTION = 0.3
        const val NEGATIVE_CAUTION = 1.0
        /** It answers a Kontra, but never doubles a third time. */
        const val HIGHEST_DOUBLED = 2
        const val SURE_ENOUGH_TO_ANNOUNCE = 0.5
        const val POINTS_WEIGHT = 0.03
    }
}
