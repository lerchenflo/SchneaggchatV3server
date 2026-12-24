package com.lerchenflo.schneaggchatv3server.games.live.tarock

/**
 * One part of the result: the game ([target] null) or a bonus. Everybody wins or loses [value], the declarer alone against three three times.
 * [seat] is only set when it is about one opponent alone, in a negative game.
 */
data class TarockLine(val target: TarockBonus?, val isAnnounced: Boolean, val factor: Int, val value: Int, val isForDeclarer: Boolean, val seat: Int? = null)

/** [thirds] of points: the declarer's side and the others, in Trischaken by seat, else empty. [changes] by seat, together 0. */
data class TarockResult(
    val contract: TarockContract,
    val declarerSeats: List<Int>,
    val thirds: List<Int>,
    val isWon: Boolean,
    val lines: List<TarockLine>,
    val changes: List<Int>,
)

private const val SILENT_VALAT = 4
private const val ANNOUNCED_VALAT = 8

fun resultOf(round: TarockRound): TarockResult {
    val contract = checkNotNull(round.contract) { "The round had no game" }
    return when {
        round.hasGivenUp -> givenUp(round, contract)
        contract == TarockContract.TRISCHAKEN -> trischaken(round)
        contract.kind == TarockKind.NEGATIVE -> negative(round, contract)
        else -> PositiveScore(round, contract).result()
    }
}

private fun givenUp(round: TarockRound, contract: TarockContract): TarockResult {
    val lines = listOf(TarockLine(null, isAnnounced = false, factor = 1, value = contract.value, isForDeclarer = false))
    return TarockResult(contract, declarersOf(round), emptyList(), isWon = false, lines, changesOf(round, lines))
}

private fun declarersOf(round: TarockRound): List<Int> = round.hands.indices.filter(round::isOnDeclarersSide)

private fun changesOf(round: TarockRound, lines: List<TarockLine>): List<Int> {
    val (declarers, others) = round.hands.indices.partition(round::isOnDeclarersSide)
    val changes = IntArray(TAROCK_SEATS)
    for (line in lines) {
        val paying = others.filter { line.seat == null || line.seat == it }
        val amount = if (line.isForDeclarer) line.value else -line.value
        paying.forEach { changes[it] -= amount }
        // Alone the declarer plays against each of them, with a partner each against one
        declarers.forEach { changes[it] += amount * paying.size / declarers.size }
    }
    return changes.toList()
}

private fun negative(round: TarockRound, contract: TarockContract): TarockResult {
    val declarer = checkNotNull(round.declarer)
    val isWon = round.tricksOf(declarer) == contract.tricksToWin
    val factors = round.hands.indices.filter { it != declarer }.associateWith { round.factorOf(DoubleTarget(null, it)) }
    fun line(factor: Int, seat: Int?) = TarockLine(null, isAnnounced = false, factor, contract.value * factor, isWon, seat)
    val lines = factors.values.distinct().singleOrNull()?.let { listOf(line(it, seat = null)) } ?: factors.map { (seat, factor) -> line(factor, seat) }
    return TarockResult(contract, listOf(declarer), emptyList(), isWon, lines, changesOf(round, lines))
}

/** Whoever has the most points pays; the forehand twice, for a majority twice too. All of it goes to those without a trick, if there are any. */
private fun trischaken(round: TarockRound): TarockResult {
    val thirds = round.hands.indices.map { seat -> round.tricks.filter { it.winner == seat }.sumOf { trick -> trick.allCards.sumOf { it.thirds } } }
    val losers = round.hands.indices.filter { thirds[it] == thirds.max() }
    val virgins = round.hands.indices.filter { round.tricksOf(it) == 0 }
    val changes = IntArray(TAROCK_SEATS)
    for (loser in losers) {
        val factor = (if (thirds[loser] >= THIRDS_TO_WIN) 2 else 1) * (if (loser == round.forehand) 2 else 1) * (if (virgins.isEmpty()) 1 else 2)
        for (winner in virgins.ifEmpty { round.hands.indices - losers.toSet() }) {
            changes[loser] -= TarockContract.TRISCHAKEN.value * factor
            changes[winner] += TarockContract.TRISCHAKEN.value * factor
        }
    }
    return TarockResult(TarockContract.TRISCHAKEN, listOf(round.forehand), thirds, isWon = round.forehand !in losers, lines = emptyList(), changes.toList())
}

private class PositiveScore(private val round: TarockRound, private val contract: TarockContract) {
    private val halfWithCalled = round.talon.indexOfFirst { round.calledCard in it }

    /** In a Solorufer the called card lay in the hidden talon: nothing that was doubled counts. */
    private val isLeftAlone = contract == TarockContract.SOLORUFER && halfWithCalled >= 0

    private val ownPile = pile(isDeclarers = true)
    private val otherPile = pile(isDeclarers = false)
    private val valatSide: Boolean? = round.tricks.map { round.isOnDeclarersSide(it.winner) }.distinct().singleOrNull()

    private fun pile(isDeclarers: Boolean): List<TarockCard> {
        val tricks = round.tricks.filter { round.isOnDeclarersSide(it.winner) == isDeclarers }.flatMap { it.cards }
        val halves = when (contract.talon) {
            TalonUse.WHOLE -> emptyList()
            TalonUse.HALF -> if (isDeclarers) emptyList() else round.talon[1 - checkNotNull(round.chosenHalf)]
            TalonUse.NONE -> round.talon.filterIndexed { index, _ -> (isLeftAlone && index == halfWithCalled) == isDeclarers }.flatten()
        }
        return tricks + halves + if (isDeclarers) round.laidAway else emptyList()
    }

    private fun factorOf(bonus: TarockBonus?) = if (isLeftAlone) 1 else round.factorOf(DoubleTarget(bonus))

    fun result(): TarockResult {
        val thirds = listOf(ownPile, otherPile).map { pile -> pile.sumOf { it.thirds } }
        val game = gameLine(isWon = thirds[0] >= THIRDS_TO_WIN)
        val bonuses = if (contract.kind == TarockKind.COLOR) TarockBonus.COLOR else TarockBonus.entries
        val lines = listOf(game) + bonuses.filter { it != TarockBonus.VALAT }.mapNotNull(::bonusLine)
        return TarockResult(contract, declarersOf(round), thirds, game.isForDeclarer, lines, changesOf(round, lines))
    }

    private fun gameLine(isWon: Boolean): TarockLine {
        val announced = announcementOf(TarockBonus.VALAT)
        if (announced != null) {
            val isOfDeclarer = round.isOnDeclarersSide(announced.seat)
            val factor = maxOf(factorOf(null), factorOf(TarockBonus.VALAT))
            val isForDeclarer = if (valatSide == isOfDeclarer) isOfDeclarer else !isOfDeclarer
            return TarockLine(TarockBonus.VALAT, isAnnounced = true, factor, contract.value * ANNOUNCED_VALAT * factor, isForDeclarer)
        }
        val factor = factorOf(null)
        if (valatSide != null) return TarockLine(TarockBonus.VALAT, isAnnounced = false, factor, contract.value * SILENT_VALAT * factor, valatSide)
        return TarockLine(null, isAnnounced = false, factor, (if (isWon) contract.value else contract.lostValue) * factor, isWon)
    }

    private fun announcementOf(bonus: TarockBonus): TarockAnnouncement? = round.announcements.find { it.bonus == bonus }

    private fun bonusLine(bonus: TarockBonus): TarockLine? {
        val announced = announcementOf(bonus)?.let { round.isOnDeclarersSide(it.seat) }
        val winner = when {
            bonus.bird != null -> birdWinner(bonus)
            bonus == TarockBonus.KOENIG_ULTIMO -> ultimoWinner()
            // Whoever wins every trick has all of them anyway
            announced == null && valatSide != null -> null
            bonus == TarockBonus.TRULL -> ownerOfAll(TRULL)
            else -> ownerOfAll(KINGS)
        }
        if (announced == null && winner == null) return null
        val isForDeclarer = if (announced == null || winner == announced) checkNotNull(winner) else !announced
        val factor = factorOf(bonus)
        val value = bonus.value * (if (announced == null) 1 else 2) * contract.bonusFactor * factor
        return TarockLine(bonus, announced != null, factor, value, isForDeclarer)
    }

    /** True: the declarer's side. The bird wins its trick, or the other side catches it there. */
    private fun birdWinner(bonus: TarockBonus): Boolean? {
        val bird = checkNotNull(bonus.birdCard)
        val trick = round.tricks[HAND_CARDS - checkNotNull(bonus.bird)].takeIf { bird in it.cards } ?: return null
        val index = trick.cards.indexOf(bird)
        val holder = (trick.leader + index) % TAROCK_SEATS
        val (isHoldersSide, isWinnersSide) = round.isOnDeclarersSide(holder) to round.isOnDeclarersSide(trick.winner)
        return isWinnersSide.takeIf { trick.winner == holder || isHoldersSide != isWinnersSide }
    }

    private fun ultimoWinner(): Boolean? = round.tricks.last().takeIf { round.calledCard in it.cards }?.let { round.isOnDeclarersSide(it.winner) }

    private fun ownerOfAll(cards: Collection<TarockCard>): Boolean? = when {
        ownPile.containsAll(cards) -> true
        otherPile.containsAll(cards) -> false
        else -> null
    }
}
