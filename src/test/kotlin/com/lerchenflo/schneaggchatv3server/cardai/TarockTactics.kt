package com.lerchenflo.schneaggchatv3server.cardai

import com.lerchenflo.schneaggchatv3server.games.live.tarock.HAND_CARDS
import com.lerchenflo.schneaggchatv3server.games.live.tarock.KING
import com.lerchenflo.schneaggchatv3server.games.live.tarock.MOND
import com.lerchenflo.schneaggchatv3server.games.live.tarock.SKUES
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TAROCK_SEATS
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockCard
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockKind
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockRound
import com.lerchenflo.schneaggchatv3server.games.live.tarock.winningIndex

/** Quick rules of thumb. [TarockBrain] plays imagined rounds to their end with them, so they may look at the whole round. */
object TarockTactics {

    fun chooseCard(round: TarockRound): TarockCard {
        val playable = round.playable
        return when {
            playable.size == 1 -> playable.single()
            round.contract?.kind != TarockKind.NEGATIVE -> if (round.table.isEmpty()) lead(round, playable) else follow(round, playable)
            round.isTrischaken || round.currentSeat == round.declarer -> avoid(round, playable)
            else -> push(round, playable)
        }
    }

    private fun lead(round: TarockRound, playable: List<TarockCard>): TarockCard {
        val (tarocks, plain) = playable.partition { it.isTarock }
        val isDeclaring = round.isOnDeclarersSide(round.currentSeat)
        val middle = tarocks.filter { it.rank in MIDDLE_TAROCKS }
        if (isDeclaring && tarocks.size >= MANY_TAROCKS && middle.isNotEmpty()) return middle.minBy { it.rank }
        if (plain.isEmpty()) return tarocks.filter { !it.isBird }.minByOrNull { it.rank } ?: tarocks.maxBy { it.rank }
        val bySuit = plain.groupBy { it.suit }.values
        val suit = if (isDeclaring || tarocks.size >= MANY_TAROCKS) bySuit.maxBy { it.size } else bySuit.minBy { it.size }
        return suit.firstOrNull { it.isKing } ?: suit.minBy { it.rank }
    }

    private fun follow(round: TarockRound, playable: List<TarockCard>): TarockCard {
        val kind = checkNotNull(round.contract).kind
        val seat = round.currentSeat
        val bestIndex = winningIndex(round.table, kind)
        val best = round.table[bestIndex]
        val isLast = round.table.size == TAROCK_SEATS - 1
        val isOwnTrick = round.isOnDeclarersSide((round.leader + bestIndex) % TAROCK_SEATS) == round.isOnDeclarersSide(seat)
        val isHighBest = if (best.isTarock) best.rank >= HIGH_TAROCK else best.isKing
        if (isOwnTrick && (isLast || isHighBest)) return playable.filter { it != SKUES && it != MOND && !isWaitingBird(round, it) }.maxByOrNull { it.points } ?: cheapest(round, playable)

        val winning = playable.filter { winningIndex(round.table + it, kind) == round.table.size }
        if (winning.isEmpty() || isOwnTrick) return cheapest(round, playable)
        val (tarocks, plain) = winning.partition { it.isTarock }
        if (plain.isNotEmpty()) return plain.maxBy { it.rank }
        val patient = tarocks.filterNot { isWaitingBird(round, it) }.ifEmpty { tarocks }
        return if (isLast) patient.minBy { it.rank } else patient.firstOrNull { it.rank in MIDDLE_TAROCKS } ?: patient.minBy { it.rank }
    }

    /** One of the lowest Tarock with a trick of its own at the end. The Pagat is worth points, so it may come home earlier unless it was announced. */
    private fun isWaitingBird(round: TarockRound, card: TarockCard): Boolean {
        if (!card.isBird) return false
        val isAnnounced = round.announcements.any { it.bonus.birdCard == card && round.isOnDeclarersSide(it.seat) == round.isOnDeclarersSide(round.currentSeat) }
        return isAnnounced && round.tricks.size != HAND_CARDS - card.rank
    }

    private val TarockCard.isBird: Boolean get() = isTarock && rank <= BIRDS

    private fun cheapest(round: TarockRound, playable: List<TarockCard>): TarockCard = playable.minWith(compareBy({ isWaitingBird(round, it) }, { it.points }, { it.isTarock }, { it.rank }))

    /** Wants no tricks, or few points: gets rid of what is dangerous whenever it is free. */
    private fun avoid(round: TarockRound, playable: List<TarockCard>): TarockCard {
        val wanted = (round.contract?.tricksToWin ?: 0) - round.tricksOf(round.currentSeat)
        if (round.table.isEmpty()) return if (wanted > 0) playable.maxBy { danger(it) } else playable.minBy { danger(it) }
        val losing = playable.filter { winningIndex(round.table + it, TarockKind.NEGATIVE) != round.table.size }
        return losing.maxByOrNull { danger(it) } ?: if (round.table.size == TAROCK_SEATS - 1 && !round.isTrischaken) playable.maxBy { danger(it) } else playable.minBy { danger(it) }
    }

    /** Wants the declarer to win tricks: stays low before them. */
    private fun push(round: TarockRound, playable: List<TarockCard>): TarockCard {
        val declarer = checkNotNull(round.declarer)
        val hasDeclarerPlayed = (declarer - round.leader).mod(TAROCK_SEATS) < round.table.size
        return if (hasDeclarerPlayed) playable.maxBy { danger(it) } else playable.minBy { danger(it) }
    }

    private fun danger(card: TarockCard): Int = if (card.isTarock) card.rank + KING else card.rank

    /** The usual half: more points and more Tarock. */
    fun chooseHalf(round: TarockRound): Int = round.talon.indices.maxBy { half -> round.talon[half].sumOf { it.points + if (it.isTarock) TAROCK_VALUE + it.rank / 5 else 0 } }

    /** Empties whole suits first, most points first; keeps the suit of the called king. */
    fun chooseAway(round: TarockRound): Set<TarockCard> {
        val must = round.mustLayAway
        val hand = round.hands[round.currentSeat]
        val sizes = hand.groupBy { it.suit }.mapValues { (suit, cards) -> cards.size + if (cards.any { it.isKing } || suit == round.calledCard?.suit) KEPT_SUIT else 0 }
        val others = (round.canLayAway - must.toSet()).sortedWith(compareBy<TarockCard>({ sizes.getValue(it.suit) }, { it.suit }).thenByDescending { it.points }.thenBy { it.rank })
        return (must + others).take(round.layAwayCount).toSet()
    }

    /** A king to a short suit of the own hand, but not to one that is missing. */
    fun chooseCalled(round: TarockRound): TarockCard {
        val hand = round.hands[round.currentSeat]
        return round.callable.minBy { king -> hand.count { it.suit == king.suit }.let { if (it == 0) KING else it } }
    }

    private val MIDDLE_TAROCKS = 8..16
    private const val HIGH_TAROCK = 18
    private const val MANY_TAROCKS = 5
    private const val BIRDS = 4
    private const val TAROCK_VALUE = 3
    private const val KEPT_SUIT = 10
}
