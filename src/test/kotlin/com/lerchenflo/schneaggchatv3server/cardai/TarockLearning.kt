package com.lerchenflo.schneaggchatv3server.cardai

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNet
import com.lerchenflo.schneaggchatv3server.games.live.tarock.DoubleTarget
import com.lerchenflo.schneaggchatv3server.games.live.tarock.PAGAT
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TAROCK_SEATS
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockBonus
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockBrain
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockCard
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockContract
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockDecision
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockKind
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockMove
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockNetInputs
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockNetKind
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockPhase
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockRound
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockTactics
import com.lerchenflo.schneaggchatv3server.games.live.tarock.THIRDS_TO_WIN
import com.lerchenflo.schneaggchatv3server.games.live.tarock.resultOf
import kotlin.random.Random

/** Tarock for the training. */
object TarockLearning : LearnableGame<TarockDecision, TarockMove> {
    override val shapes = TarockNetInputs.shapes
    override val bigKinds = setOf(TarockNetKind.PLAY, TarockNetKind.PLAY_COLOR, TarockNetKind.PLAY_NEGATIVE).map { it.ordinal }.toSet()

    override fun curiosity(kind: Int) = when (TarockNetKind.entries[kind]) {
        TarockNetKind.BID -> 0.5
        TarockNetKind.PREPARE, TarockNetKind.ANNOUNCE -> 0.25
        else -> 1.0
    }

    /** In most rounds they bid. In the others somebody has to play a game, so it also gets good at the rare ones. */
    override fun deal(random: Random): TarockDecision {
        val round = TarockRound.deal(random, forehand = random.nextInt(TAROCK_SEATS))
        return TarockDecision(if (random.nextInt(10) < BID_IN_TEN) round else withGame(TarockContract.entries.random(random), random))
    }

    /** Mostly somebody whose cards fit has to play it, at times anybody. */
    fun withGame(contract: TarockContract, random: Random): TarockRound {
        while (true) {
            val deals = List(if (random.nextInt(4) == 0) 1 else random.nextInt(1, MOST_DEALS + 1)) { TarockRound.deal(random, forehand = random.nextInt(TAROCK_SEATS)) }
            val choices = deals.flatMap { deal -> deal.hands.indices.filter { seat -> mayPlay(contract, deal, seat) }.map { deal to it } }
            if (choices.isEmpty()) continue
            val (deal, seat) = if (deals.size == 1) choices.random(random) else choices.maxBy { (deal, seat) -> fit(contract, deal.hands[seat]) }
            return deal.withContract(contract, seat)
        }
    }

    private fun mayPlay(contract: TarockContract, deal: TarockRound, seat: Int): Boolean =
        (!contract.isForehandOnly || seat == deal.forehand) && contract.bird?.birdCard.let { it == null || it in deal.hands[seat] } &&
            (contract.kind != TarockKind.COLOR || deal.hands[seat].count { !it.isTarock } >= TarockRound.SUIT_CARDS_FOR_COLOR)

    private fun fit(contract: TarockContract, hand: List<TarockCard>): Int = when (contract.kind) {
        TarockKind.POSITIVE -> strengthOf(hand)
        TarockKind.COLOR -> hand.sumOf { it.points } - hand.count { it.isTarock } * 2
        TarockKind.NEGATIVE -> -hand.sumOf { if (it.isTarock) it.rank + 8 else it.rank }
    }

    /** The "rule of 12": every Tarock and king one, every high Tarock two. */
    private fun strengthOf(hand: List<TarockCard>): Int = hand.count { it.isTarock } + hand.count { it.isTarock && it.rank >= 16 } + hand.count { it.isKing }

    override fun isOver(state: TarockDecision) = state.round.isOver
    override fun kindOf(state: TarockDecision) = TarockNetKind.of(state.round).ordinal
    override fun seat(state: TarockDecision) = state.round.currentSeat
    override fun moves(state: TarockDecision) = state.moves
    override fun play(state: TarockDecision, move: TarockMove) = state.after(move)
    override fun look(state: TarockDecision, moves: List<TarockMove>) = TarockNetInputs.of(state, moves)

    /**
     * All of it comes at the end. Only bids are compared across games, so only they count in points. For everything else it is
     * how often the seat wins or loses what is at stake: 1 is one game, however much it is worth.
     */
    override fun gains(state: TarockDecision, kind: Int): FloatArray {
        val gains = if (state.round.isOver) resultOf(state.round).changes.let { changes -> FloatArray(TAROCK_SEATS) { seat -> changes[seat] / worth(state, kind, seat) } } else FloatArray(TAROCK_SEATS)
        if (kind == TarockNetKind.PLAY.ordinal || kind == TarockNetKind.PLAY_COLOR.ordinal) addPoints(state.round, gains)
        return gains
    }

    /** The points of the last trick. They show early whether a card was good, while the result only comes at the end. */
    private fun addPoints(round: TarockRound, gains: FloatArray) {
        val trick = round.tricks.lastOrNull()?.takeIf { round.table.isEmpty() && round.contract?.kind != TarockKind.NEGATIVE } ?: return
        val points = trick.allCards.sumOf { it.thirds } * pointsWeight / THIRDS_TO_WIN
        gains.indices.forEach { seat -> gains[seat] += if (round.isOnDeclarersSide(seat) == round.isOnDeclarersSide(trick.winner)) points else -points }
    }

    @Volatile
    private var pointsWeight = POINTS_AT_LAST

    override fun prepare(done: Double) {
        pointsWeight = maxOf(POINTS_AT_LAST, POINTS_AT_FIRST * (1 - done / POINTS_UNTIL).toFloat())
    }

    override fun worth(end: TarockDecision, kind: Int, seat: Int): Float {
        val round = end.round
        val contract = checkNotNull(round.contract)
        val usual = when (TarockNetKind.entries[kind]) {
            TarockNetKind.BID -> return BID_UNIT
            TarockNetKind.PREPARE, TarockNetKind.ANNOUNCE -> contract.value + BONUS_USUALLY * contract.bonusFactor
            else -> contract.value * (round.doubles.filterKeys { it.bonus == null || it.bonus == TarockBonus.VALAT }.values.maxOrNull() ?: 1) * (if (round.announcements.any { it.bonus == TarockBonus.VALAT }) ANNOUNCED_VALAT else 1) +
                maxOf(BONUS_USUALLY * contract.bonusFactor, round.announcements.sumOf { said -> said.bonus.value * 2 * contract.bonusFactor * round.factorOf(DoubleTarget(said.bonus)) })
        }
        return usual.toFloat() * if (seat == round.declarer && round.partner == null) TAROCK_SEATS - 1 else 1
    }

    /**
     * From weak to strong: by chance, by rules with mistakes, by rules, and at times the one that deals out the hidden cards in
     * its head. That one is a hundred times slower, so it is rare. The strongest ones are its own earlier versions, they come from the trainer.
     */
    override val strangers: List<(TarockDecision, Random) -> TarockMove> =
        List(9) { ::atRandom } + List(15) { { state, random -> if (random.nextInt(4) == 0) atRandom(state, random) else byRules(state, random) } } + List(21) { ::byRules } + ::byThinking

    private fun byThinking(state: TarockDecision, random: Random): TarockMove {
        val round = state.round
        val brain = TarockBrain(random)
        return when (round.phase) {
            TarockPhase.BIDDING -> TarockMove.Bid(brain.chooseBid(round))
            TarockPhase.CALLING_KING -> TarockMove.Call(brain.chooseCalled(round))
            TarockPhase.CHOOSING_TALON -> TarockMove.TakeHalf(brain.chooseHalf(round))
            // Every one of these is several small choices, but it only wants to be asked once
            TarockPhase.LAYING_AWAY -> byRules(state, random)
            TarockPhase.ANNOUNCING -> if (state.bonuses.isNotEmpty() || state.doubles.isNotEmpty()) TarockMove.Good else
                brain.chooseAnnouncement(round).let { (bonuses, doubles) -> bonuses.firstOrNull()?.let(TarockMove::Announce) ?: doubles.firstOrNull()?.let(TarockMove::Double) ?: TarockMove.Good }
            else -> TarockMove.Play(brain.chooseCard(round))
        }
    }

    private fun atRandom(state: TarockDecision, random: Random): TarockMove =
        if (state.round.canPass && random.nextInt(10) != 0) TarockMove.Bid(null) else if (state.round.phase == TarockPhase.ANNOUNCING && random.nextInt(10) != 0) TarockMove.Good else state.moves.random(random)

    /** Somebody who knows rules of thumb: bids with a strong hand, never announces. */
    override fun byRules(state: TarockDecision, random: Random): TarockMove {
        val round = state.round
        return when (round.phase) {
            TarockPhase.BIDDING -> TarockMove.Bid(bidByRules(round))
            TarockPhase.CALLING_KING -> TarockMove.Call(TarockTactics.chooseCalled(round))
            TarockPhase.CHOOSING_TALON -> TarockMove.TakeHalf(TarockTactics.chooseHalf(round))
            TarockPhase.LAYING_AWAY -> (TarockTactics.chooseAway(round) - state.away).map(TarockMove::LayAway).first { it in state.moves }
            TarockPhase.ANNOUNCING -> TarockMove.Good
            else -> TarockMove.Play(TarockTactics.chooseCard(round))
        }
    }

    private fun bidByRules(round: TarockRound): TarockContract? {
        val hand = round.hands[round.currentSeat]
        val strength = strengthOf(hand)
        val wanted = listOfNotNull(
            TarockContract.SOLODREIER.takeIf { strength >= 17 },
            TarockContract.DREIER.takeIf { strength >= 13 },
            TarockContract.UHURUFER.takeIf { strength >= 12 },
            TarockContract.PAGATRUFER.takeIf { strength >= 11 && PAGAT in hand },
            TarockContract.SOLORUFER.takeIf { strength >= 10 },
            TarockContract.BETTLER.takeIf { hand.none { if (it.isTarock) it.rank > 9 else it.rank > 5 } },
        )
        return wanted.firstOrNull { it in round.possibleBids } ?: if (round.canPass) null else if (strength >= 7) TarockContract.RUFER else TarockContract.TRISCHAKEN
    }

    private const val BID_IN_TEN = 6
    private const val MOST_DEALS = 3
    private const val BID_UNIT = 100f

    /** What half of all points is worth, against 1 for the game. */
    private const val POINTS_AT_FIRST = 0.5f
    private const val POINTS_AT_LAST = 0.03f
    private const val POINTS_UNTIL = 0.6
    private const val BONUS_USUALLY = 10
    private const val ANNOUNCED_VALAT = 8
}

/** Decides with trained nets. One for each thread. */
fun trainedTarockPlayer(nets: List<CardNet>): (TarockDecision) -> TarockMove = CardAgent(TarockLearning, nets)::choose
