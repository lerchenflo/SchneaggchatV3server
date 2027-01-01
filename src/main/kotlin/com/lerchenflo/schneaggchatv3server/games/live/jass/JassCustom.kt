package com.lerchenflo.schneaggchatv3server.games.live.jass

/** In points: the cards are about as good. */
private const val ABOUT_AS_GOOD = 3f
private const val ALWAYS = Float.MAX_VALUE

/**
 * What people who know Jass expect of a partner (docs/jass-bot-rules-plan.md). The trained player finds out by itself what brings the
 * most, but among cards that are about as good it plays one that nobody understands. For games with a trump, some for Slalom.
 *
 * [mayCost]: as many points as the trained player thinks it brings less than its own choice, the custom still counts.
 * [allowed]: the cards that are left, null or none when it says nothing about this moment. The first ones count more.
 */
enum class JassCustom(private val allowed: JassLook.() -> List<JassCard>?, private val mayCost: Float = ABOUT_AS_GOOD, private val isForSlalom: Boolean = false) {
    NO_SAU_INTO_A_LOST_TRICK({ if (isLost) playable.filterNot(::isPlainSau) else null }, mayCost = ALWAYS),
    NO_SAU_WHEN_IT_GETS_TRUMPED({ if (laterOpponents.any(::mayTrumpLedSuit)) playable.filterNot(::isPlainSau) else null }, mayCost = ALWAYS),
    NO_SAU_THROWN_TO_THE_PARTNER({ if (isThrowingToPartner) plain.filterNot(::isPlainSau) else null }, mayCost = ALWAYS),

    /** Also when somebody after it could still trump: that is rare, and then the own trump would often be beaten too. */
    NO_TRUMP_ON_THE_PARTNERS_TRICK({ if (isPartnerWinning && !isTrumpLed && !canPlainCardTakeIt) plain else null }, mayCost = ALWAYS),

    /** Everybody knows that it wins, so the others throw in few points. Later it takes any trick, also one with many points. Led it can bring a Matsch. */
    LEADS_NEVER_THE_LAST_TRUMP_OF_ALL({ if (isLead && trumps.size == 1 && view.hasNobodyElseTrumps && !isMatschPossible) plain else null }, mayCost = ALWAYS),

    /** Both win the same tricks, but only the Nell has to be played when somebody else leads a trump. */
    NELL_BEFORE_BUUR({ if (canPlayBuur && playable.any(::isNell)) playable.filterNot(call::isBuur) else null }, mayCost = ALWAYS),
    NO_BUUR_WHEN_A_LOWER_TRUMP_WINS({ if (!isLead && canPlayBuur && lowerTrumpsThatTake.any(::winsForSure)) playable.filterNot(call::isBuur) else null }, mayCost = ALWAYS),
    NO_BUUR_WHEN_A_LOWER_TRUMP_IS_ENOUGH_FOR_NOW({ if (!isLead && canPlayBuur && lowerTrumpsThatTake.isNotEmpty()) playable.filterNot(call::isBuur) else null }, mayCost = 8f),
    NO_BUUR_ON_THE_PARTNERS_TRUMP({ if (isTrumpLed && isPartnerWinning && canPlayBuur) playable.filterNot(call::isBuur) else null }, mayCost = 8f),

    /** In Slalom the cards in the middle go first: the Sau and the 6 each win every other trick. */
    SLALOM_NO_SAU_FOR_THE_OPPONENTS({ if (!isLead && !isPartnerWinning) playable.filterNot { it.rank == Rank.SAU && isGivenAway(it) } else null }, mayCost = 10f, isForSlalom = true),
    SLALOM_NO_SAU_THROWN_TO_THE_PARTNER({ if (isPartnerWinning && playable.none { it.suit == ledSuit }) playable.filterNot { it.rank == Rank.SAU } else null }, mayCost = 8f, isForSlalom = true),
    SLALOM_FROM_THE_MIDDLE({ playable.filterNot { isGivenAway(it) && isBestOneWay(it) } }, isForSlalom = true),

    /** A professional: drawing trumps only pays with strong cards to play afterwards. */
    DRAWS_TRUMPS_ONLY_FOR_STRONG_CARDS({ if (isLead && opponentsTrumps.isNotEmpty() && view.hand.none { isPlainSau(it) || isBock(it) }) plain else null }),

    /** A professional: what the partner threw away first is nothing it wants to see again. */
    AVOIDS_WHAT_THE_PARTNER_THREW_AWAY({ if (isLead) playable.filterNot { it.suit in thrownByPartners && !isBock(it) } else null }),

    /** They would only draw the ones of the partner. */
    LEADS_NO_TRUMP_AFTER_THE_LAST_ONE({ if (isLead && opponentsTrumps.isEmpty()) plain else null }),
    LEADS_NO_SAU_THAT_GETS_TRUMPED({ if (isLead) playable.filterNot { isPlainSau(it) && view.opponents.any { seat -> mayTrump(seat, it.suit) } } else null }),
    LOWEST_TRUMP_INTO_A_LOST_TRICK({ if (isLost && plain.isEmpty()) listOf(playable.minBy(::strengthOf)) else null }),

    /** "Huambringa": nobody can take the Sau any more. A 10 that wins goes first, it hardly ever wins again. */
    BRINGS_THE_SAU_HOME({
        val winning = if (isLast && !isPartnerWinning && !isTrumpLed) plain.filter(::takes) else emptyList()
        winning.filter { it.rank == Rank.TEN }.ifEmpty { winning.filter(::isPlainSau) }
    }),
    WINS_WITH_THE_LOWEST_TRUMP({
        val winning = if (isLast && !isPartnerWinning && !isTrumpLed) trumps.filter { it in playable && takes(it) } else emptyList()
        if (winning.size < 2) null else plain + winning.minBy(::strengthOf)
    }),
    NO_POINTS_INTO_A_LOST_TRICK({ if (isLost) playable.filter { call.pointsOf(it) < 10 } else null }),
    LEAVES_THE_TRICK_TO_THE_PARTNER({ if (isPartnersForSure) playable.filterNot(::takes) else null }),

    /** "Schmürba": the 10, but nothing that wins a trick itself. */
    GIVES_THE_PARTNER_THE_TEN({ if (isThrowingToPartner) plain.filter { it.rank == Rank.TEN } else null }),
    GIVES_THE_PARTNER_NO_PICTURES({ if (isThrowingToPartner) plain.filterNot { call.pointsOf(it) in 1..9 } else null }),
    LEADS_BOCK_WHEN_TRUMPS_ARE_GONE({ if (isLead && opponentsTrumps.isEmpty()) plain.filter(::isBock) else null }),
    LEADS_NO_SINGLE_TRUMP({ if (isLead && trumps.size == 1) plain else null }),
    KEEPS_THE_LAST_TRUMP({ if (!isLead && !isTrumpLed && trumps.size == 1 && pointsOnTable < WORTH_THE_LAST_TRUMP) plain else null }),
    KEEPS_THE_BEST_TRUMP_FOR_THE_END({ if (view.hand.size <= LAST_CARDS && isPartnerWinning && !isMatschPossible) playable - bestTrumps.toSet() else null });

    companion object {
        private const val WORTH_THE_LAST_TRUMP = 6
        private const val LAST_CARDS = 3

        /** One of [cards], which the current seat may play. [worth]: how many points each one brings. */
        fun choose(round: JassRound, cards: List<JassCard>, worth: FloatArray): JassCard {
            val best = cards.indices.maxBy(worth::get)
            val isSlalom = round.call == JassCall.SLALOM_BOCK || round.call == JassCall.SLALOM_GEISS
            if (round.call?.trump == null && !isSlalom) return cards[best]
            val look = JassLook(round, playable = cards)
            var left = cards.indices.toList()
            for (custom in entries.filter { it.isForSlalom == isSlalom }) {
                val allowed = custom.allowed(look) ?: continue
                val next = left.filter { cards[it] in allowed }
                if (next.isNotEmpty() && worth[best] - next.maxOf(worth::get) <= custom.mayCost) left = next
            }
            return cards[left.maxBy(worth::get)]
        }
    }
}

/** The moment as its current seat sees it. */
class JassLook(private val round: JassRound, val playable: List<JassCard>) {
    val call = checkNotNull(round.call) { "No trump yet" }
    val view = JassSeatView(round)
    private val seats = round.hands.size
    private val ownTeam = round.teams[view.seat]
    private val later = (1 until seats - round.table.size).map { (view.seat + it) % seats }
    val laterOpponents = later.filter { it in view.opponents }

    val isLead = round.table.isEmpty()
    val isLast = !isLead && later.isEmpty()
    val ledSuit: Suit? = round.table.firstOrNull()?.suit
    val isTrumpLed = ledSuit != null && ledSuit == call.trump
    val pointsOnTable = round.table.sumOf(call::pointsOf)

    val trumps = view.hand.filter(call::isTrump)
    val plain = playable.filterNot(call::isTrump)
    val opponentsTrumps = view.unseen.filter { card -> call.isTrump(card) && view.opponents.any { view.canHold(it, card) } }

    /** Nobody else has a higher one. */
    val bestTrumps = trumps.filter { own -> view.unseen.none { call.isTrump(it) && strengthOf(it) > strengthOf(own) } }

    val isPartnerWinning = !isLead && round.teams[(round.leader + call.winningIndex(round.table, round.tricks.size)) % seats] == ownTeam
    val isPartnersForSure = isPartnerWinning && !canBeTakenBy(laterOpponents)
    val isThrowingToPartner = isPartnersForSure && plain.none { it.suit == ledSuit }
    val isLost = !isLead && !isPartnerWinning && playable.none(::takes) && !canBeTakenBy(later - laterOpponents.toSet())

    /** The first suit each partner threw away. */
    val thrownByPartners: Set<Suit> = round.hands.indices.filter { it != view.seat && round.teams[it] == ownTeam }.mapNotNull { partner ->
        round.tricks.firstNotNullOfOrNull { past -> past.cards[(partner - past.leader).mod(seats)].suit.takeIf { it != past.cards.first().suit && it != call.trump } }
    }.toSet()

    val isMatschPossible = round.tricks.isNotEmpty() && round.tricks.all { round.teams[it.winner] == ownTeam }

    private val isLowTrick = call.isLowTrick(round.tricks.size)
    val canPlayBuur = playable.any(call::isBuur)
    val lowerTrumpsThatTake = playable.filter { call.isTrump(it) && !call.isBuur(it) && takes(it) }

    /** By an opponent who still plays in this trick. */
    val canPlainCardTakeIt = view.unseen.any { card -> !call.isTrump(card) && takes(card) && laterOpponents.any { view.canHold(it, card) } }

    fun isNell(card: JassCard) = call.isTrump(card) && card.rank == Rank.NINE

    fun winsForSure(card: JassCard) = takes(card) && !canBeTakenBy(laterOpponents, round.table + card)

    /** Doesn't win this trick, or leads what loses in it. The last card has no choice. */
    fun isGivenAway(card: JassCard) = view.hand.size > 1 && if (!isLead) !takes(card) else if (isLowTrick) card.rank >= Rank.KOENIG else card.rank <= Rank.SEVEN

    /** Nobody else has a higher one of the suit, or nobody a lower one. */
    fun isBestOneWay(card: JassCard) = view.unseen.filter { it.suit == card.suit }.let { others -> others.none { it.rank > card.rank } || others.none { it.rank < card.rank } }

    fun isPlainSau(card: JassCard) = card.rank == Rank.SAU && !call.isTrump(card)

    /** Only a trump beats it. */
    fun isBock(card: JassCard) = !call.isTrump(card) && view.unseen.none { it.suit == card.suit && it.rank > card.rank && view.opponents.any { seat -> view.canHold(seat, it) } }

    /** Among trumps. */
    fun strengthOf(card: JassCard): Int = TRUMPS_FROM_WEAK.indexOf(card.rank)

    fun takes(card: JassCard): Boolean = takes(card, round.table)

    private fun takes(card: JassCard, table: List<JassCard>) = call.winningIndex(table + card, round.tricks.size) == table.size

    fun mayTrump(seat: Int, suit: Suit): Boolean = suit != call.trump && view.isMissing(seat, suit) && opponentsTrumps.any { view.canHold(seat, it) }

    fun mayTrumpLedSuit(seat: Int): Boolean = !isLead && mayTrump(seat, checkNotNull(ledSuit))

    private fun canBeTakenBy(who: List<Int>, table: List<JassCard> = round.table): Boolean = view.unseen.any { card -> takes(card, table) && who.any { view.canHold(it, card) } }

    private companion object {
        val TRUMPS_FROM_WEAK = Rank.entries - Rank.NINE - Rank.UNTER + Rank.NINE + Rank.UNTER
    }
}
