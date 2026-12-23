package com.lerchenflo.schneaggchatv3server.games.live.jass

/** Below this a hand is too weak to name a trump, see [JassBot.trumpValue]. */
private const val WORTH_NAMING = 60

/**
 * Plays an empty seat, or for somebody who is gone. It only looks at its own hand and at what
 * everybody has seen.
 */
object JassBot {

    /** Null: push to the partner. */
    fun chooseCall(round: JassRound): JassCall? {
        val hand = round.hands[round.currentSeat]
        val best = JassCall.WITH_TRUMP.maxBy { trumpValue(hand, it) }
        return best.takeUnless { round.canPush && trumpValue(hand, best) < WORTH_NAMING }
    }

    /** Long and high trumps, plus the Säu of the other suits. */
    fun trumpValue(hand: List<JassCard>, call: JassCall): Int {
        val (trumps, others) = hand.partition { call.isTrump(it) }
        return trumps.sumOf { call.pointsOf(it) } + trumps.size * 8 + others.count { it.rank == Rank.SAU } * 8
    }

    fun chooseCard(round: JassRound): JassCard {
        val call = checkNotNull(round.call) { "No trump yet" }
        val playable = round.playableCards
        return when {
            playable.size == 1 -> playable.single()
            round.table.isEmpty() -> lead(round, call, playable)
            else -> follow(round, call, playable)
        }
    }

    /** A card nobody can beat, else the cheapest one. */
    private fun lead(round: JassRound, call: JassCall, playable: List<JassCard>): JassCard {
        val unseen = jassDeckFor(round.hands.size) - round.tricks.flatMap { it.cards }.toSet() - round.hands[round.currentSeat].toSet()
        val certain = playable.filter { card -> unseen.none { beats(call, it, card, round.tricks.size) } }
        return certain.maxByOrNull { call.pointsOf(it) } ?: cheapest(call, playable)
    }

    private fun follow(round: JassRound, call: JassCall, playable: List<JassCard>): JassCard {
        val trickIndex = round.tricks.size
        val best = round.table[call.winningIndex(round.table, trickIndex)]
        val bestSeat = (round.leader + round.table.indexOf(best)) % round.hands.size
        val isLast = round.table.size == round.hands.size - 1
        if (round.teams[bestSeat] == round.teams[round.currentSeat]) {
            // The partner has the trick: give it points when nobody can take it any more
            return if (isLast) playable.filter { !call.isTrump(it) }.maxByOrNull { call.pointsOf(it) } ?: cheapest(call, playable) else cheapest(call, playable)
        }
        val winning = playable.filter { call.winningIndex(round.table + it, trickIndex) == round.table.size }
        val isWorthIt = isLast || round.table.sumOf { call.pointsOf(it) } >= WORTH_TAKING
        return if (winning.isNotEmpty() && isWorthIt) winning.minBy { cost(call, it) } else cheapest(call, playable)
    }

    private fun beats(call: JassCall, card: JassCard, led: JassCard, trickIndex: Int) = call.winningIndex(listOf(led, card), trickIndex) == 1

    private fun cheapest(call: JassCall, cards: List<JassCard>): JassCard = cards.minBy { cost(call, it) }

    /** Trumps are worth keeping. */
    private fun cost(call: JassCall, card: JassCard): Int = call.pointsOf(card) + if (call.isTrump(card)) TRUMP_COST else 0

    private const val WORTH_TAKING = 8
    private const val TRUMP_COST = 10
}
