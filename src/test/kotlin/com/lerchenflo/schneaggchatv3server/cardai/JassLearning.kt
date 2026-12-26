package com.lerchenflo.schneaggchatv3server.cardai

import com.lerchenflo.schneaggchatv3server.ArenaBot
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardPosition
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassBot
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassCall
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassCard
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassRound
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassNetInputs
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassHabit
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassTactics
import com.lerchenflo.schneaggchatv3server.games.live.jass.STEIGERN_SEATS
import com.lerchenflo.schneaggchatv3server.games.live.jass.SteigerAuction
import com.lerchenflo.schneaggchatv3server.games.live.jass.SteigerBot
import com.lerchenflo.schneaggchatv3server.games.live.jass.ScoreReason
import com.lerchenflo.schneaggchatv3server.games.live.jass.dealSteigernRound
import com.lerchenflo.schneaggchatv3server.games.live.jass.steigernTeams
import java.io.File
import kotlin.random.Random

sealed interface JassMove {
    /** Null: push to the partner. */
    data class Name(val call: JassCall?) : JassMove
    data class Play(val card: JassCard) : JassMove
}

/** Jass for the training. */
object JassLearning : LearnableGame<JassRound, JassMove> {
    private const val NAMING = 0
    private const val PLAYING = 1

    override val shapes = JassNetInputs.shapes
    override val bigKinds = setOf(PLAYING)

    override fun deal(random: Random): JassRound = when (random.nextInt(12)) {
        10 -> steigernFirstRound(random, 3)
        11 -> steigernFirstRound(random, 5)
        0 -> dealSteigernRound(random, random.nextInt(3), steigernTeams(3, setOf(random.nextInt(3))), houseSuit = null)
        1 -> dealSteigernRound(random, random.nextInt(5), steigernTeams(5, random.nextInt(5).let { setOf(it, (it + 2) % 5) }), houseSuit = null)
        // So it also gets good at what it would rarely name
        2, 3, 4 -> kreuzjass(random).let { round -> checkNotNull(round.name(round.possibleCalls.random(random))) }
        else -> kreuzjass(random)
    }.copy(multiplier = 1)

    private fun kreuzjass(random: Random) = JassRound.deal(random, previousStarter = random.nextInt(4), isNoTrumpAllowed = random.nextInt(4) != 0)

    override fun isOver(state: JassRound) = state.isOver
    override fun kindOf(state: JassRound) = if (state.call == null) NAMING else PLAYING
    override fun seat(state: JassRound) = state.currentSeat

    private val rules = JassTactics()
    override val strangers: List<(JassRound, Random) -> JassMove> = listOf<(JassRound, Random) -> JassMove>(
        { round, random -> moves(round).random(random) },
        { round, random -> if (round.call == null) nameQuickly(round, random) else JassMove.Play(rules.chooseCard(round)) },
        { round, random -> if (round.call == null) nameQuickly(round, random) else JassMove.Play(JassBot.chooseCard(round)) },
        { round, random -> if (round.call == null) nameQuickly(round, random) else JassMove.Play(if (random.nextInt(4) == 0) round.playableCards.random(random) else rules.chooseCard(round)) },
    ) + (listOf(emptySet<JassHabit>()) + JassHabit.entries.map(::setOf)).map(::JassTactics).map { ownRules ->
        { round: JassRound, random: Random -> if (round.call == null) nameQuickly(round, random) else JassMove.Play(ownRules.chooseCard(round)) }
    }

    override fun byRules(state: JassRound, random: Random) =
        if (state.call == null) JassMove.Name(JassBot.chooseCall(state)) else JassMove.Play(rules.chooseCard(state))

    private fun nameQuickly(round: JassRound, random: Random) =
        JassMove.Name(if (round.possibleCalls.none { it.trump != null } || random.nextInt(5) == 0) round.possibleCalls.random(random) else JassBot.chooseCall(round))

    override fun moves(state: JassRound): List<JassMove> =
        if (state.call == null) (state.possibleCalls + if (state.canPush) listOf(null) else emptyList()).map(JassMove::Name) else state.playableCards.map(JassMove::Play)

    override fun play(state: JassRound, move: JassMove): JassRound = checkNotNull(
        when (move) {
            is JassMove.Name -> if (move.call == null) state.push() else state.name(move.call)
            is JassMove.Play -> state.play(move.card)
        },
    )

    /** Weis and Stöck come from the cards and the call, so a card that is played learns nothing from them. */
    override fun gains(state: JassRound, kind: Int) = FloatArray(state.hands.size).also { gains ->
        state.scores.forEach { score ->
            if (kind == NAMING || score.reason !in LUCK) gains.indices.forEach { seat -> gains[seat] += if (state.teams[seat] == score.team) score.points / 100f else -score.points / 100f }
        }
    }

    private val LUCK = setOf(ScoreReason.WEIS, ScoreReason.WEIS_LOST, ScoreReason.STOECK)

    override fun look(state: JassRound, moves: List<JassMove>): List<CardPosition> =
        if (state.call == null) moves.map { JassNetInputs.ofCall(state, (it as JassMove.Name).call) } else JassNetInputs.ofCards(state, moves.map { (it as JassMove.Play).card })
}

/** The highest bidder of Steigern, mostly somebody with good cards, laid away cards or called a partner and names next. */
fun steigernFirstRound(random: Random, seatCount: Int): JassRound {
    val dealt = SteigerAuction.deal(random, dealer = random.nextInt(seatCount), minBid = 500, seatCount = seatCount)
    val best = dealt.hands.indices.maxBy { seat -> JassCall.WITH_TRUMP.maxOf { JassBot.trumpValue(dealt.hands[seat] + dealt.openCards, it) } }
    val solo = if (random.nextInt(4) == 0) random.nextInt(seatCount) else best
    var auction = checkNotNull(dealt.copy(currentSeat = solo).bid(500))
    while (!auction.isDecided) auction = checkNotNull(auction.pass())
    val round = if (seatCount == STEIGERN_SEATS) {
        val call = JassCall.WITH_TRUMP.maxBy { JassBot.trumpValue(auction.soloCards, it) }
        auction.layAway(if (random.nextBoolean()) SteigerBot.chooseAway(auction) else SteigerBot.chooseAwayWholeSuits(auction, call))
    } else {
        val (wished, given) = SteigerBot.chooseSwap(auction)
        val swapped = checkNotNull(auction.swap(wished, given))
        swapped.callPartner(SteigerBot.choosePartnerCard(swapped))?.round
    }
    return checkNotNull(round).copy(multiplier = 1)
}

/** Plays in the arena with the nets of [file]. */
fun trainedJassBot(file: File): (Random) -> ArenaBot {
    val nets by lazy { loadNets(JassLearning, file) }
    return {
        val agent = CardAgent(JassLearning, nets)
        object : ArenaBot {
            override fun chooseCall(round: JassRound) = (agent.choose(round) as JassMove.Name).call
            override fun chooseCard(round: JassRound) = (agent.choose(round) as JassMove.Play).card
        }
    }
}
