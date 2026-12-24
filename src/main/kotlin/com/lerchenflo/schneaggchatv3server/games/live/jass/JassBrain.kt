package com.lerchenflo.schneaggchatv3server.games.live.jass

import kotlin.random.Random

/** The names are values of a lobby setting. */
enum class JassBotLevel { EASY, MEDIUM, HARD }

/**
 * Decides for a computer player: [JassBotLevel.EASY] by simple rules, [JassBotLevel.HARD] with the trained [JassAgent].
 * For some decisions it deals the cards it can't see at random, plays the round to its end and takes what was best on
 * average. That is slow, so it must not run under a lock.
 */
class JassBrain(private val level: JassBotLevel, private val random: Random, private val tactics: JassTactics = JassTactics()) {
    private val agent by lazy(LazyThreadSafetyMode.NONE) { JassAgent() }

    /** Null: push to the partner. */
    fun chooseCall(round: JassRound): JassCall? {
        if (level == JassBotLevel.EASY) return JassBot.chooseCall(round)
        if (level == JassBotLevel.HARD) return agent.chooseCall(round)
        val calls: List<JassCall?> = round.possibleCalls + if (round.canPush) listOf(null) else emptyList()
        return bestOf(calls, round, MEDIUM_CALL_DEALS) { deal, call ->
            if (call == null) deal.push()?.let { it.name(likelyCall(it)) } else deal.name(call)
        }
    }

    fun chooseCard(round: JassRound): JassCard = when (level) {
        JassBotLevel.EASY -> JassBot.chooseCard(round)
        JassBotLevel.MEDIUM -> tactics.chooseCard(round)
        JassBotLevel.HARD -> agent.chooseCard(round)
    }

    /** Alone in Steigern: what to lay away, with a trump in mind. */
    fun chooseAway(auction: SteigerAuction): Set<JassCard> {
        if (level == JassBotLevel.EASY) return SteigerBot.chooseAway(auction)
        val options = JassCall.WITH_TRUMP.sortedByDescending { JassBot.trumpValue(auction.soloCards, it) }.take(TRUMPS_IN_MIND)
            .flatMap { call -> listOf(SteigerBot.chooseAway(auction, call), SteigerBot.chooseAwayWholeSuits(auction, call)).distinct().map { call to it } }
        val before = checkNotNull(auction.layAway(options.first().second)) { "Six of the own cards" }
        val solo = before.starter
        return bestOf(options, before, if (level == JassBotLevel.HARD) HARD_CALL_DEALS else MEDIUM_CALL_DEALS) { deal, (call, away) ->
            deal.copy(hands = deal.hands.mapIndexed { seat, hand -> if (seat == solo) auction.soloCards - away else hand }, laidAway = away.toList()).name(call)
        }.second
    }

    /** All options are tried with the same deals, so luck doesn't decide between them. */
    private fun <T> bestOf(options: List<T>, round: JassRound, deals: Int, choose: (JassRound, T) -> JassRound?): T {
        if (options.size == 1) return options.single()
        val view = JassSeatView(round)
        val team = round.teams[view.seat]
        val sums = IntArray(options.size)
        repeat(deals) {
            val deal = view.imagine(random)
            options.forEachIndexed { index, option -> sums[index] += playOut(checkNotNull(choose(deal, option)) { "Only allowed options" }, team) }
        }
        return options[sums.indices.maxBy(sums::get)]
    }

    /** Points of [team] ahead of the others, from the move that led to [start]. */
    private fun playOut(start: JassRound, team: Int): Int {
        var round = start
        var ahead = 0
        while (true) {
            ahead += round.scores.sumOf { if (it.team == team) it.points else -it.points }
            if (round.isOver) return ahead
            round = checkNotNull(round.play(tactics.chooseCard(round))) { "Tactics only play what is allowed" }
        }
    }

    /** Quick guess of what the partner would name. */
    private fun likelyCall(round: JassRound): JassCall {
        val hand = round.hands[round.currentSeat]
        return round.possibleCalls.maxBy { call ->
            when (call) {
                JassCall.BOCK -> winnersFrom(hand, Rank.entries.reversed()) * WINNER_VALUE
                JassCall.GEISS -> winnersFrom(hand, Rank.entries) * WINNER_VALUE
                JassCall.SLALOM_BOCK, JassCall.SLALOM_GEISS -> (winnersFrom(hand, Rank.entries.reversed()) + winnersFrom(hand, Rank.entries)) * WINNER_VALUE / 2
                else -> JassBot.trumpValue(hand, call)
            }
        }
    }

    /** Cards that win without a gap from the best one on. */
    private fun winnersFrom(hand: List<JassCard>, order: List<Rank>): Int = Suit.entries.sumOf { suit -> order.takeWhile { JassCard(suit, it) in hand }.size }

    private companion object {
        const val MEDIUM_CALL_DEALS = 12
        const val HARD_CALL_DEALS = 40
        const val TRUMPS_IN_MIND = 3
        const val WINNER_VALUE = 20
    }
}
