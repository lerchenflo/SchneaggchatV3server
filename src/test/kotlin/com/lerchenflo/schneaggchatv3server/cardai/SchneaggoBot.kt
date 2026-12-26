package com.lerchenflo.schneaggchatv3server.cardai

import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoCard
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoColor
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoDecision
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoKind
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoRound
import kotlin.random.Random

/** Plays by simple rules: an opponent for the training, and what the trained one is measured with. Chooses the move of the current seat. Only looks at its own hand and at what everybody sees. */
object SchneaggoBot {

    fun decide(round: SchneaggoRound, random: Random): SchneaggoDecision {
        val seat = round.currentSeat
        val card = round.playable(seat).shuffled(random).maxByOrNull { worth(it, round) }
            ?: return if (round.canPass) SchneaggoDecision.Pass else SchneaggoDecision.Draw
        return SchneaggoDecision.Play(card, card.color ?: favoriteColor(round.hands[seat], random), if (card.kind == SchneaggoKind.JUMP) fullestOther(round) else null)
    }

    /** Black cards are kept for later, unless somebody is about to win. */
    private fun worth(card: SchneaggoCard, round: SchneaggoRound): Int {
        val isUrgent = round.hands.withIndex().any { (seat, hand) -> seat != round.currentSeat && hand.size <= FEW_CARDS }
        return when (card.kind) {
            SchneaggoKind.NUMBER -> 40 + checkNotNull(card.number)
            SchneaggoKind.SKIP, SchneaggoKind.REVERSE, SchneaggoKind.DRAW_TWO -> if (isUrgent) 80 else 45
            SchneaggoKind.WISH -> 20
            SchneaggoKind.DRAW_FOUR, SchneaggoKind.ALL_DRAW, SchneaggoKind.JUMP, SchneaggoKind.HUNT -> if (isUrgent) 90 else 10
            SchneaggoKind.PASS_ON -> if (receivedHandSize(round) < round.hands[round.currentSeat].size - 1) 100 else 0
        }
    }

    /** Hands go to the left, so the new one comes from the right. */
    private fun receivedHandSize(round: SchneaggoRound): Int = round.hands[(round.currentSeat + round.hands.size - 1) % round.hands.size].size

    private fun fullestOther(round: SchneaggoRound): Int = (round.hands.indices - round.currentSeat).maxBy { round.hands[it].size }

    private fun favoriteColor(hand: List<SchneaggoCard>, random: Random): SchneaggoColor =
        SchneaggoColor.entries.shuffled(random).maxBy { color -> hand.count { it.color == color } }

    private const val FEW_CARDS = 2
}
