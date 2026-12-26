package com.lerchenflo.schneaggchatv3server.games.live.tarock

import com.lerchenflo.schneaggchatv3server.games.live.cards.DEAL_TRIES
import com.lerchenflo.schneaggchatv3server.games.live.cards.dealHidden
import kotlin.random.Random

/** What the current seat of [round] knows: its own cards and everything that happened on the table. Never looks at the other hands or a hidden talon. */
class TarockSeatView(private val round: TarockRound) {
    val seat: Int = round.currentSeat
    val hand: List<TarockCard> = round.hands[seat]

    private val isDeclarer = seat == round.declarer
    private val contract = round.contract

    /** Cards of the talon this seat has seen, by their place in it. */
    private val knownTalon: Map<Int, TarockCard> = round.talon.flatten().withIndex().filter { (index, _) ->
        when {
            contract == TarockContract.TRISCHAKEN -> index <= round.tricks.size
            contract?.talon == TalonUse.WHOLE -> isDeclarer
            else -> round.isTalonOpen
        }
    }.associate { it.index to it.value }

    /** The declarer has them, or laid them away. */
    private val takenCards: Set<TarockCard> = if (round.isTalonOpen && round.chosenHalf != null) round.talon[round.chosenHalf].toSet() else emptySet()

    val knownLaidAway: List<TarockCard> = if (isDeclarer) round.laidAway else round.laidAwayOpen

    /** In an Ouvert game everybody lays the cards open after the first trick. */
    private val areHandsOpen: Boolean = contract?.isOuvert == true && round.tricks.isNotEmpty()

    private val unseen: List<TarockCard> = TAROCK_DECK - (
        (if (areHandsOpen) round.hands.flatten() else hand) + round.tricks.flatMap { it.allCards } + round.table + (knownTalon.values - takenCards) + knownLaidAway
        ).toSet()

    /** Suits a seat has shown not to hold. */
    private val missingSuits: List<Set<TarockSuit>> = List(TAROCK_SEATS) { mutableSetOf<TarockSuit>() }.also { missing ->
        fun look(leader: Int, cards: List<TarockCard>) {
            val led = cards.firstOrNull()?.suit ?: return
            cards.forEachIndexed { index, card ->
                if (card.suit == led) return@forEachIndexed
                missing[(leader + index) % TAROCK_SEATS] += led
                if (!card.isTarock) missing[(leader + index) % TAROCK_SEATS] += TarockSuit.TAROCK
            }
        }
        round.tricks.forEach { look(it.leader, it.cards) }
        look(round.leader, round.table)
    }

    /** Somebody announced to win a trick with it, so it is in that hand. */
    private val holdersOfBirds: Map<TarockCard, Int> = round.announcements.mapNotNull { said -> said.bonus.birdCard?.let { it to said.seat } }.toMap()

    /** Where the called card can still be: with the partner, or with nobody who has shown to play against the declarer. */
    private fun canBePartner(place: Int): Boolean =
        if (round.isPartnerKnown) place == round.partner else place != round.declarer && place !in round.outspoken

    /** Nobody has to say which king the fourth one is, the declarer and its partner see it in their own cards. */
    val knowsCalledCard: Boolean = !round.isFourthKing || isDeclarer || seat == round.partner || round.isPartnerKnown || round.isKnownToBeAlone

    /** Cards some other player holds, or that lie face down. */
    val hidden: List<TarockCard> = if (areHandsOpen) unseen + (round.hands - setOf(hand)).flatten() else unseen

    /** Whether the seat [other] can hold one of the [hidden] cards. */
    fun canHold(other: Int, card: TarockCard): Boolean = when {
        areHandsOpen -> card in round.hands[other]
        card == round.calledCard && !knowsCalledCard -> card.suit !in missingSuits[other]
        else -> isPossible(other, card)
    }

    /** Whether one of the [hidden] cards can lie face down in the talon or among those laid away. */
    fun canBeGone(card: TarockCard): Boolean =
        card in unseen && ((round.talon.flatten().size > knownTalon.size && contract?.talon != TalonUse.WHOLE && isPossible(TALON, card)) || (round.laidAway.size > knownLaidAway.size && isPossible(LAID_AWAY, card)))

    fun isMissing(other: Int, suit: TarockSuit): Boolean = suit in missingSuits[other]

    /** Whether [other] can be the secret partner. */
    fun mayBePartner(other: Int): Boolean =
        round.calledCard != null && !round.isPartnerKnown && !round.isKnownToBeAlone && other != seat && seat != round.partner && other != round.declarer && canHold(other, checkNotNull(round.calledCard))

    /** Whether everybody, or this seat alone, knows that [other] plays on the same side. In Trischaken nobody does. */
    fun isKnownFriend(other: Int): Boolean = !round.isTrischaken && (sideOf(other) ?: return false) == sideOf(seat)

    fun isKnownEnemy(other: Int): Boolean = round.isTrischaken || (sideOf(other) ?: return false) != sideOf(seat)

    /** True: with the declarer. Null: not known here. */
    private fun sideOf(other: Int): Boolean? = when {
        other == round.declarer -> true
        other == seat || seat == round.partner || round.isPartnerKnown -> round.isOnDeclarersSide(other)
        round.isKnownToBeAlone || other in round.outspoken -> false
        else -> null
    }

    /** The round as it could be: every hidden card somewhere it may be. */
    fun imagine(random: Random): TarockRound {
        val hiddenTalon = round.talon.flatten().indices - knownTalon.keys
        val talonRoom = if (contract?.talon == TalonUse.WHOLE) 0 else hiddenTalon.size
        val room = round.hands.mapIndexed { place, cards -> if (place == seat || areHandsOpen) 0 else cards.size } + talonRoom + (round.laidAway.size - knownLaidAway.size)
        val dealt = (1..DEAL_TRIES).firstNotNullOfOrNull { dealHidden(unseen, room, random, ::isPossible) } ?: checkNotNull(dealHidden(unseen, room, random) { place, card -> card != round.calledCard || isPossible(place, card) }) { "The called card has a place" }
        val hands = round.hands.indices.map { if (it == seat || areHandsOpen) round.hands[it] else dealt[it].inHandOrder() }
        val talon = if (talonRoom == 0) round.talon.flatten() else {
            val filled = hiddenTalon.zip(dealt[TALON]).toMap()
            round.talon.flatten().indices.map { knownTalon[it] ?: filled.getValue(it) }
        }
        val holder = hands.indices.find { round.calledCard in hands[it] && it != round.declarer }
        return round.copy(
            hands = hands,
            talon = talon.chunked(TarockRound.TALON_CARDS / 2),
            laidAway = knownLaidAway + dealt[LAID_AWAY],
            partner = if (round.isPartnerKnown || round.isKnownToBeAlone || round.calledCard !in unseen + hand) round.partner else holder,
        )
    }

    private fun isPossible(place: Int, card: TarockCard): Boolean = when (place) {
        TALON -> card !in holdersOfBirds
        LAID_AWAY -> card !in holdersOfBirds && !card.isKing && !card.isTrull && card.isTarock == (contract?.kind == TarockKind.COLOR)
        else -> card.suit !in missingSuits[place] &&
            (card !in takenCards || place == round.declarer) &&
            (card != round.calledCard || card in takenCards || canBePartner(place)) &&
            holdersOfBirds[card].let { it == null || it == place }
    }

    private companion object {
        /** Places behind the four seats. */
        const val TALON = TAROCK_SEATS
        const val LAID_AWAY = TAROCK_SEATS + 1
    }
}
