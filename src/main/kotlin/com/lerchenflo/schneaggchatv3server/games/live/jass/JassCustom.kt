package com.lerchenflo.schneaggchatv3server.games.live.jass

/**
 * What people who know Jass expect of a partner (docs/jass-bot-rules-plan.md). The trained player finds out by itself what brings the
 * most, but among cards that are about as good it plays one that nobody understands. Only for games with a trump.
 *
 * [isAlways]: whatever the trained player thinks of it. All others only count while they cost next to nothing.
 * [allowed]: the cards that are left, null or none when it says nothing about this moment. The first ones count more.
 */
enum class JassCustom(private val allowed: JassLook.() -> List<JassCard>?, val isAlways: Boolean = false) {
    NO_SAU_INTO_A_LOST_TRICK({ if (isLost) playable.filterNot(::isPlainSau) else null }, isAlways = true),
    NO_SAU_WHEN_IT_GETS_TRUMPED({ if (laterOpponents.any(::mayTrumpLedSuit)) playable.filterNot(::isPlainSau) else null }, isAlways = true),
    NO_TRUMP_ON_THE_PARTNERS_TRICK({ if (isPartnersForSure && !isTrumpLed) plain else null }, isAlways = true),
    NO_SAU_THROWN_TO_THE_PARTNER({ if (isThrowingToPartner) plain.filterNot(::isPlainSau) else null }, isAlways = true),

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

        /** In points: about as good. */
        private const val ABOUT_AS_GOOD = 3f

        /** One of [cards], which the current seat may play. [worth]: how many points each one brings. */
        fun choose(round: JassRound, cards: List<JassCard>, worth: FloatArray): JassCard {
            val best = cards.indices.maxBy(worth::get)
            if (round.call?.trump == null) return cards[best]
            val look = JassLook(round, playable = cards)
            var left = cards.indices.toList()
            for (custom in entries) {
                val allowed = custom.allowed(look) ?: continue
                val next = left.filter { cards[it] in allowed }
                if (next.isNotEmpty() && (custom.isAlways || worth[best] - next.maxOf(worth::get) <= ABOUT_AS_GOOD)) left = next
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
    val isTrumpLed = !isLead && call.isTrump(round.table.first())
    val pointsOnTable = round.table.sumOf(call::pointsOf)

    val trumps = view.hand.filter(call::isTrump)
    val plain = playable.filterNot(call::isTrump)
    val opponentsTrumps = view.unseen.filter { card -> call.isTrump(card) && view.opponents.any { view.canHold(it, card) } }

    /** Nobody else has a higher one. */
    val bestTrumps = trumps.filter { own -> view.unseen.none { call.isTrump(it) && strengthOf(it) > strengthOf(own) } }

    val isPartnerWinning = !isLead && round.teams[(round.leader + call.winningIndex(round.table, round.tricks.size)) % seats] == ownTeam
    val isPartnersForSure = isPartnerWinning && !canBeTakenBy(laterOpponents)
    val isThrowingToPartner = isPartnersForSure && plain.none { it.suit == round.table.first().suit }
    val isLost = !isLead && !isPartnerWinning && playable.none(::takes) && !canBeTakenBy(later - laterOpponents.toSet())

    /** The first suit each partner threw away. */
    val thrownByPartners: Set<Suit> = round.hands.indices.filter { it != view.seat && round.teams[it] == ownTeam }.mapNotNull { partner ->
        round.tricks.firstNotNullOfOrNull { past -> past.cards[(partner - past.leader).mod(seats)].suit.takeIf { it != past.cards.first().suit && it != call.trump } }
    }.toSet()

    val isMatschPossible = round.tricks.isNotEmpty() && round.tricks.all { round.teams[it.winner] == ownTeam }

    fun isPlainSau(card: JassCard) = card.rank == Rank.SAU && !call.isTrump(card)

    /** Only a trump beats it. */
    fun isBock(card: JassCard) = !call.isTrump(card) && view.unseen.none { it.suit == card.suit && it.rank > card.rank && view.opponents.any { seat -> view.canHold(seat, it) } }

    /** Among trumps. */
    fun strengthOf(card: JassCard): Int = TRUMPS_FROM_WEAK.indexOf(card.rank)

    fun takes(card: JassCard): Boolean = call.winningIndex(round.table + card, round.tricks.size) == round.table.size

    fun mayTrump(seat: Int, suit: Suit): Boolean = suit != call.trump && view.isMissing(seat, suit) && opponentsTrumps.any { view.canHold(seat, it) }

    fun mayTrumpLedSuit(seat: Int): Boolean = !isLead && mayTrump(seat, round.table.first().suit)

    private fun canBeTakenBy(who: List<Int>): Boolean = view.unseen.any { card -> takes(card) && who.any { view.canHold(it, card) } }

    private companion object {
        val TRUMPS_FROM_WEAK = Rank.entries - Rank.NINE - Rank.UNTER + Rank.NINE + Rank.UNTER
    }
}
