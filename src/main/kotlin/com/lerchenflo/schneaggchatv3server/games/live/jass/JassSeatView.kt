package com.lerchenflo.schneaggchatv3server.games.live.jass

import com.lerchenflo.schneaggchatv3server.games.live.cards.DEAL_TRIES
import com.lerchenflo.schneaggchatv3server.games.live.cards.dealHidden
import kotlin.random.Random

/** What the current seat of [round] knows: its own hand and everything that happened on the table. Never looks at the other hands. */
class JassSeatView(private val round: JassRound) {
    val seat: Int = round.currentSeat
    val hand: List<JassCard> = round.hands[seat]

    private val ownLaidAway = if (seat == round.starter) round.laidAway else emptyList()

    /** The others hold them, or they are laid away. */
    val unseen: Set<JassCard> = jassDeckFor(round.hands.size).toMutableSet().also { cards ->
        cards.removeAll(hand.toSet())
        round.tricks.forEach { cards.removeAll(it.cards.toSet()) }
        cards.removeAll(round.table.toSet())
        cards.removeAll(ownLaidAway.toSet())
    }

    val opponents: List<Int> = round.hands.indices.filter { round.teams[it] != round.teams[seat] }

    /** Suits a seat has shown not to hold. Of trump it may still have the Buur. */
    private val missingSuits: List<Set<Suit>> = List(round.hands.size) { mutableSetOf<Suit>() }.also { missing ->
        fun look(leader: Int, cards: List<JassCard>) {
            val led = cards.firstOrNull()?.suit ?: return
            // Trumping is allowed with the led suit in hand, so it tells nothing
            cards.forEachIndexed { index, card -> if (card.suit != led && round.call?.isTrump(card) == false) missing[(leader + index) % missing.size] += led }
        }
        round.tricks.forEach { look(it.leader, it.cards) }
        look(round.leader, round.table)
    }

    /** From the Weis that were laid open. */
    private val shownHolders: Map<JassCard, Int> = round.announced
        .filter { round.weisTeam != null && round.teams[it.seat] == round.weisTeam && it.seat != seat }
        .flatMap { said -> said.weis.flatMap { it.cards }.filter { it in unseen }.map { it to said.seat } }.toMap()

    fun canHold(other: Int, card: JassCard): Boolean {
        if (card !in unseen || round.hands[other].isEmpty()) return false
        shownHolders[card]?.let { return it == other }
        return card.suit !in missingSuits[other] || round.call?.isBuur(card) == true
    }

    fun isMissing(other: Int, suit: Suit): Boolean = suit in missingSuits[other]

    /**
     * True when no other seat can hold a trump any more: all are played or laid away by this seat, or the others have shown to have none.
     * What somebody else laid away is not known, so until then it counts as held. False in a round without a trump.
     * Keywords: trump, last, left, gone, nobody, others, hold
     */
    val hasNobodyElseTrumps: Boolean
        get() = round.call?.trump != null && unseen.none { card -> round.call.isTrump(card) && round.hands.indices.any { it != seat && canHold(it, card) } }

    /** The round as it could be: every hidden card somewhere it may be. */
    fun imagine(random: Random): JassRound {
        val dealt = (1..DEAL_TRIES).firstNotNullOfOrNull { deal(random, ::canHold) } ?: checkNotNull(deal(random) { _, _ -> true })
        val hands = round.hands.indices.map { if (it == seat) hand else dealt[it].inHandOrder() }
        return round.copy(hands = hands, laidAway = if (seat == round.starter) round.laidAway else dealt[round.hands.size], stoeckSeat = stoeckSeatIn(hands))
    }

    /** For every seat its cards, and last what is laid away. Null when it doesn't work out. */
    private fun deal(random: Random, isPossible: (Int, JassCard) -> Boolean): List<List<JassCard>>? {
        val aside = round.hands.size
        val room = round.hands.mapIndexed { place, hand -> if (place == seat) 0 else hand.size } + (round.laidAway.size - ownLaidAway.size)
        return dealHidden(unseen, room, random) { place, card -> if (place == aside) card !in shownHolders else isPossible(place, card) }
    }

    private fun stoeckSeatIn(hands: List<List<JassCard>>): Int? {
        if (round.stoeckSeat == seat) return seat
        val trump = round.call?.trump ?: return null
        val pair = listOf(JassCard(trump, Rank.KOENIG), JassCard(trump, Rank.OBER))
        return hands.indices.find { it != seat && hands[it].containsAll(pair) }
    }
}
