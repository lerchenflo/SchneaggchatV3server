package com.lerchenflo.schneaggchatv3server.games.live.schneaggo

sealed interface SchneaggoDecision {
    data class Play(val card: SchneaggoCard, val color: SchneaggoColor, val targetSeat: Int?) : SchneaggoDecision
    data object Draw : SchneaggoDecision
    data object Pass : SchneaggoDecision
}

/** All of the current seat. Cards that look alike only once. Drawing is allowed with a fitting card too. */
fun SchneaggoRound.moves(): List<SchneaggoDecision> =
    playable(currentSeat).distinctBy { it.copy(id = 0) }.flatMap(::waysToPlay) + if (canPass) SchneaggoDecision.Pass else SchneaggoDecision.Draw

private fun SchneaggoRound.waysToPlay(card: SchneaggoCard): List<SchneaggoDecision> {
    val targets = if (card.kind == SchneaggoKind.JUMP) hands.indices - currentSeat else listOf(null)
    return (card.color?.let(::listOf) ?: SchneaggoColor.entries).flatMap { color -> targets.map { SchneaggoDecision.Play(card, color, it) } }
}

/** For the current seat. */
fun SchneaggoRound.make(decision: SchneaggoDecision): Boolean = when (decision) {
    is SchneaggoDecision.Play -> play(currentSeat, decision.card.id, decision.color, decision.targetSeat)
    SchneaggoDecision.Draw -> draw(currentSeat)
    SchneaggoDecision.Pass -> pass(currentSeat)
}
