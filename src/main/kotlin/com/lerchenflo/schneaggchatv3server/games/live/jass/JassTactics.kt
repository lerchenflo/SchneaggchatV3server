package com.lerchenflo.schneaggchatv3server.games.live.jass

/** What partners do for each other (docs/jass-bot-rules-plan.md). The arena in the test folder measures what each one brings. */
enum class JassHabit {
    /** The partner led low and the best card of the suit fell: lead it back, the partner probably holds the best one now. */
    LEADS_BACK,

    /** The same sign of an opponent: rather lead another suit. */
    AVOIDS_OPPONENTS_SUIT,

    /** Draws no trump when only the partner can still have some. */
    LEAVES_PARTNERS_TRUMPS,

    /** Gives the partner points, but no card that wins a trick itself, like the Sau. */
    KEEPS_HIGH_CARDS,

    /** In Slalom a card is worth keeping when it wins in the next trick, not in this one. */
    LOOKS_AT_NEXT_DIRECTION,
}

/**
 * Plays like somebody who knows Jass well: remembers what is gone and who has run out of a suit, takes the
 * trumps out of the game, and gives points to the partner as soon as the trick is safe.
 */
class JassTactics(private val habits: Set<JassHabit> = JassHabit.entries.toSet()) {

    fun chooseCard(round: JassRound): JassCard {
        val playable = round.playableCards
        if (playable.size == 1) return playable.single()
        val thought = Thought(round, checkNotNull(round.call) { "No trump yet" }, playable)
        return if (round.table.isEmpty()) thought.lead() else thought.follow()
    }

    private inner class Thought(private val round: JassRound, private val call: JassCall, private val playable: List<JassCard>) {
        private val view = JassSeatView(round)
        private val trick = round.tricks.size
        private val ownTeam = round.teams[view.seat]

        /**
         * The card to start a trick with: draws the opponents' trumps, then what nobody beats, else the cheapest. Never the last trump of all while there is another card.
         * Keywords: lead, start, trick, card, trump, medium
         */
        fun lead(): JassCard {
            val trumps = playable.filter(call::isTrump)
            if (trumps.isNotEmpty() && mayOpponentsHaveTrumps()) {
                val certain = trumps.filterNot(::canBeBeaten)
                val isWorthDrawing = trumps.size >= MANY_TRUMPS || ownTeam == callerTeam()
                if (isWorthDrawing && certain.isNotEmpty()) return certain.maxBy { call.pointsOf(it) }
                if (view.seat == callerSeat() && trumps.size > MANY_TRUMPS) return trumps.minBy { call.pointsOf(it) }
            }
            val plain = playable.filterNot(call::isTrump)
            plain.filterNot(::canBeBeaten).maxByOrNull { call.pointsOf(it) }?.let { return it }
            if (JassHabit.LEADS_BACK in habits) {
                val wanted = openedSuits { it != view.seat && round.teams[it] == ownTeam }
                plain.filter { it.suit in wanted }.minByOrNull(::cost)?.let { return it }
            }
            plain.filter { isHighestLeft(it) && !isLikelyTrumped(it.suit) }.maxByOrNull { call.pointsOf(it) }?.let { return it }
            val unwanted = if (JassHabit.AVOIDS_OPPONENTS_SUIT in habits) openedSuits { it in view.opponents } else emptySet()
            val mayLead = if (trumps.size == 1 && view.hasNobodyElseTrumps) plain.ifEmpty { playable } else playable
            return cheapest(mayLead.filter { it.suit !in unwanted }.ifEmpty { mayLead })
        }

        /**
         * Suits somebody of [isBy] led low while the best card fell, and who may hold the best one that is left.
         * Only tricks where the same cards won as in this one.
         */
        private fun openedSuits(isBy: (Int) -> Boolean): Set<Suit> {
            val isLow = call.isLowTrick(trick)
            val strongestFirst = if (isLow) Rank.entries else Rank.entries.reversed()
            return round.tricks.filterIndexed { index, it -> isBy(it.leader) && call.isLowTrick(index) == isLow }.mapNotNull { past ->
                val led = past.cards.first()
                val best = JassCard(led.suit, strongestFirst.first())
                val bestLeft = strongestFirst.map { JassCard(led.suit, it) }.firstOrNull { it in view.unseen }
                led.suit.takeIf {
                    !call.isTrump(led) && strongestFirst.indexOf(led.rank) >= FIRST_LOW_CARD && best in past.cards &&
                        bestLeft != null && view.canHold(past.leader, bestLeft)
                }
            }.toSet()
        }

        /** Nobody has to show the Buur, so it alone could be anywhere. */
        private fun mayOpponentsHaveTrumps(): Boolean =
            haveOpponents { call.isTrump(it) && (JassHabit.LEAVES_PARTNERS_TRUMPS !in habits || !call.isBuur(it)) }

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
        private fun canBeBeaten(card: JassCard): Boolean = haveOpponents { beats(it, card, led = card.suit) && (call.isTrump(card) || !call.isTrump(it) || mayOpponentsHaveTrumps()) }

        /** No opponent who still plays in this trick can beat it. */
        private fun isSafe(card: JassCard, later: List<Int>): Boolean {
            val led = round.table.first().suit
            return view.unseen.none { other -> beats(other, card, led) && later.any { view.canHold(it, other) } }
        }

        private fun beats(other: JassCard, card: JassCard, led: Suit, trick: Int = this.trick): Boolean = when {
            call.isTrump(card) && !call.isTrump(other) -> false
            !call.isTrump(card) && call.isTrump(other) -> true
            card.suit != led && !call.isTrump(card) -> other.suit == led
            else -> call.winningIndex(listOf(card, other), trick) == 1
        }

        /** Only a trump beats it. */
        private fun isHighestLeft(card: JassCard, trick: Int = this.trick): Boolean = view.unseen.none { it.suit == card.suit && beats(it, card, card.suit, trick) }

        /** Wins a trick later on, unless somebody trumps it. */
        private fun isWorthKeeping(card: JassCard): Boolean = isHighestLeft(card, if (JassHabit.LOOKS_AT_NEXT_DIRECTION in habits) trick + 1 else trick)

        /** Somebody has none of [suit], or there are too few left for everybody to have one. More [spare] cards: more careful. */
        private fun isLikelyTrumped(suit: Suit, spare: Int = 0): Boolean =
            view.opponents.any { view.isMissing(it, suit) } || view.unseen.count { it.suit == suit } < round.hands.size + spare

        private fun mostPoints(): JassCard {
            val giving = playable.filterNot(call::isTrump).filter { call.pointsOf(it) > 0 }
            val low = if (JassHabit.KEEPS_HIGH_CARDS in habits) giving.filterNot(::isHighCard) else giving
            return low.maxByOrNull { call.pointsOf(it) - if (isWorthKeeping(it)) KEEPS_WINNING else 0 } ?: cheapest(playable)
        }

        /** Sau and König, as long as a trick is to come where they can win. */
        private fun isHighCard(card: JassCard): Boolean =
            card.rank >= Rank.KOENIG && (trick + 1 until trick + round.hands[view.seat].size).any { !call.isLowTrick(it) } &&
                !(mayOpponentsHaveTrumps() && isLikelyTrumped(card.suit, spare = 1))

        private fun cheapest(cards: List<JassCard>): JassCard = cards.minBy(::cost)

        private fun cost(card: JassCard): Int = when {
            call.isTrump(card) -> call.pointsOf(card) + TRUMP_COST
            isWorthKeeping(card) -> call.pointsOf(card) + KEEPS_WINNING
            else -> call.pointsOf(card)
        }
    }

    private companion object {
        const val MANY_TRUMPS = 3
        const val WORTH_A_TRUMP = 8
        const val WORTH_A_RISK = 10
        const val KEEPS_WINNING = 6
        const val TRUMP_COST = 10

        /** Sau, König and Ober are no low cards, mirrored 6, 7 and 8. */
        const val FIRST_LOW_CARD = 3
    }
}
