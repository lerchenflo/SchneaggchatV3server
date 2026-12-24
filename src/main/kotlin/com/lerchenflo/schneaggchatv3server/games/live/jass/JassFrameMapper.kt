package com.lerchenflo.schneaggchatv3server.games.live.jass

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardDrops

fun JassRound.lastTrickFrame(drops: CardDrops<JassCard>): JassFrame.Trick? =
    tricks.lastOrNull()?.let { JassFrame.Trick(playedCards(it.cards, it.leader, drops), it.winner) }

fun JassRound.tableFrame(drops: CardDrops<JassCard>): List<JassFrame.PlayedCard> = playedCards(table, leader, drops)

private fun JassRound.playedCards(cards: List<JassCard>, leader: Int, drops: CardDrops<JassCard>) =
    cards.mapIndexed { index, card -> JassFrame.PlayedCard((leader + index) % hands.size, card, drops[card]?.x, drops[card]?.y) }

fun JassRound.weisFrames(): List<JassFrame.Weis> = announced.map { said ->
    JassFrame.Weis(
        seat = said.seat,
        points = said.weis.sumOf { it.points },
        cards = said.weis.map { it.cards }.takeIf { teams[said.seat] == weisTeam },
    )
}

/** [isRoundDealt]: nothing of the bidding lies on the table any more. */
fun SteigerCourse.toFrame(isRoundDealt: Boolean) = JassFrame.Steigern(
    dealerSeat = dealer,
    nextBid = auction.nextBid.takeIf { auction.phase == JassPhase.BIDDING },
    highestBid = auction.highestBid,
    highestSeat = auction.highestSeat,
    passedSeats = auction.passed.sorted(),
    middle = if (isRoundDealt) emptyList() else auction.openCards,
    hiddenCards = if (isRoundDealt) 0 else auction.middle.size - auction.openCards.size,
    houseSuit = houseSuit,
    wishedCard = auction.swap?.wished.takeUnless { isRoundDealt },
    giverSeat = auction.swap?.giver.takeUnless { isRoundDealt },
    calledCard = partnerCall?.card,
    movedSeats = partnerCall?.seatOrder.orEmpty().withIndex().filter { (seat, before) -> seat != before }.map { it.index },
)
