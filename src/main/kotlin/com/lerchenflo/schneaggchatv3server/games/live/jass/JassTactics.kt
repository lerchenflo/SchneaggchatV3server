package com.lerchenflo.schneaggchatv3server.games.live.jass

/**
 * Plays like somebody who knows Jass well: remembers what is gone and who has run out of a suit, takes the
 * trumps out of the game, and gives points to the partner as soon as the trick is safe.
 */
object JassTactics {

    fun chooseCard(round: JassRound): JassCard {
        val playable = round.playableCards
        if (playable.size == 1) return playable.single()
        val thought = Thought(round, checkNotNull(round.call) { "No trump yet" }, playable)
        return if (round.table.isEmpty()) thought.lead() else thought.follow()
    }

    private class Thought(private val round: JassRound, private val call: JassCall, private val playable: List<JassCard>) {
        private val view = JassSeatView(round)
        private val trick = round.tricks.size
        private val ownTeam = round.teams[view.seat]

        fun lead(): JassCard {
            val trumps = playable.filter(call::isTrump)
            if (trumps.isNotEmpty() && haveOpponents { call.isTrump(it) }) {
                val certain = trumps.filterNot(::canBeBeaten)
                val isWorthDrawing = trumps.size >= MANY_TRUMPS || ownTeam == callerTeam()
                if (isWorthDrawing && certain.isNotEmpty()) return certain.maxBy { call.pointsOf(it) }
                if (view.seat == callerSeat() && trumps.size > MANY_TRUMPS) return trumps.minBy { call.pointsOf(it) }
            }
            val plain = playable.filterNot(call::isTrump)
            plain.filterNot(::canBeBeaten).maxByOrNull { call.pointsOf(it) }?.let { return it }
            plain.filter { isHighestLeft(it) && !isLikelyTrumped(it.suit) }.maxByOrNull { call.pointsOf(it) }?.let { return it }
            return cheapest(playable)
        }

        fun follow(): JassCard {
            val best = round.table[call.winningIndex(round.table, trick)]
            val bestSeat = (round.leader + round.table.indexOf(best)) % round.hands.size
            val later = (1 until round.hands.size - round.table.size).map { (view.seat + it) % round.hands.size }.filter { it in view.opponents }
            if (round.teams[bestSeat] == ownTeam) {
                return if (isSafe(best, later)) mostPoints() else cheapest(playable)
            }
            val winning = playable.filter { call.winningIndex(round.table + it, trick) == round.table.size }
            val (safe, open) = winning.partition { isSafe(it, later) }
            val onTable = round.table.sumOf(call::pointsOf)
            safe.filterNot(call::isTrump).maxByOrNull { call.pointsOf(it) }?.let { return it }
            safe.minByOrNull(::cost)?.takeIf { onTable + call.pointsOf(it) >= WORTH_A_TRUMP }?.let { return it }
            open.filter { !call.isTrump(it) && isHighestLeft(it) && later.none { seat -> view.isMissing(seat, it.suit) } }.maxByOrNull { call.pointsOf(it) }?.let { return it }
            open.filter(call::isTrump).minByOrNull(::cost)?.takeIf { onTable >= WORTH_A_RISK && call.pointsOf(it) == 0 }?.let { return it }
            return cheapest(playable)
        }

        /** Who named the trump; null when it was turned over. */
        private fun callerSeat(): Int? = when {
            round.isPushed -> partnerOf(round.starter)
            round.mayPush || round.laidAway.isNotEmpty() || round.teams === KREUZJASS_TEAMS -> round.starter
            else -> null
        }

        private fun callerTeam(): Int? = callerSeat()?.let(round.teams::get)

        private fun haveOpponents(test: (JassCard) -> Boolean): Boolean = view.unseen.any { card -> test(card) && view.opponents.any { view.canHold(it, card) } }

        /** By an opponent, when [card] is led. */
        private fun canBeBeaten(card: JassCard): Boolean = haveOpponents { beats(it, card, led = card.suit) }

        /** No opponent who still plays in this trick can beat it. */
        private fun isSafe(card: JassCard, later: List<Int>): Boolean {
            val led = round.table.first().suit
            return view.unseen.none { other -> beats(other, card, led) && later.any { view.canHold(it, other) } }
        }

        private fun beats(other: JassCard, card: JassCard, led: Suit): Boolean = when {
            call.isTrump(card) && !call.isTrump(other) -> false
            !call.isTrump(card) && call.isTrump(other) -> true
            card.suit != led && !call.isTrump(card) -> other.suit == led
            else -> call.winningIndex(listOf(card, other), trick) == 1
        }

        /** Only a trump beats it. */
        private fun isHighestLeft(card: JassCard): Boolean = view.unseen.none { it.suit == card.suit && beats(it, card, card.suit) }

        private fun isLikelyTrumped(suit: Suit): Boolean =
            view.opponents.any { view.isMissing(it, suit) } || view.unseen.count { it.suit == suit } < FEW_LEFT

        private fun mostPoints(): JassCard =
            playable.filterNot(call::isTrump).filter { call.pointsOf(it) > 0 }.maxByOrNull { call.pointsOf(it) - if (isHighestLeft(it)) KEEPS_WINNING else 0 } ?: cheapest(playable)

        private fun cheapest(cards: List<JassCard>): JassCard = cards.minBy(::cost)

        private fun cost(card: JassCard): Int = when {
            call.isTrump(card) -> call.pointsOf(card) + TRUMP_COST
            isHighestLeft(card) -> call.pointsOf(card) + KEEPS_WINNING
            else -> call.pointsOf(card)
        }
    }

    private const val MANY_TRUMPS = 3
    private const val WORTH_A_TRUMP = 8
    private const val WORTH_A_RISK = 10
    private const val FEW_LEFT = 4
    private const val KEEPS_WINNING = 6
    private const val TRUMP_COST = 10
}
