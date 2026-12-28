package com.lerchenflo.schneaggchatv3server.games.live.tarock

import kotlin.random.Random

/** The names are part of the protocol; the last three are pauses. */
enum class TarockPhase { BIDDING, CALLING_KING, CHOOSING_TALON, LAYING_AWAY, ANNOUNCING, PLAYING, TRICK_DONE, ROUND_DONE, MATCH_DONE }

/** A finished trick; [cards] in the order they were played, the first one by [leader]. [talonCard] goes with it in Trischaken. */
data class TarockTrick(val leader: Int, val cards: List<TarockCard>, val winner: Int, val talonCard: TarockCard? = null) {
    val allCards: List<TarockCard> get() = if (talonCard == null) cards else cards + talonCard
}

data class TarockAnnouncement(val bonus: TarockBonus, val seat: Int)

/** [contract] null: passed. */
data class TarockBid(val seat: Int, val contract: TarockContract?)

/** What the host allows. The Rufer can't be switched off: the forehand has to play something when all others passed. */
data class TarockRules(val switchedOff: Set<TarockContract> = emptySet(), val hasDoubling: Boolean = true) {
    init {
        require(TarockContract.RUFER !in switchedOff) { "The forehand needs a game" }
    }
}

/** What can be doubled: the game ([bonus] null) or something announced. In negative games everybody plays an own game against the declarer: [seat]. */
data class DoubleTarget(val bonus: TarockBonus?, val seat: Int? = null)

/**
 * One round of Tarock (Königrufen) as in docs/live-tarock-frames.md, from the deal to the last trick. Never
 * changes: every move makes a new one, null when the rules don't allow it. The seats play in the order 0, 1, 2, 3.
 */
data class TarockRound(
    val hands: List<List<TarockCard>>,
    /** Two halves of three cards. */
    val talon: List<List<TarockCard>>,
    val forehand: Int,
    val rules: TarockRules = TarockRules(),
    val phase: TarockPhase = TarockPhase.BIDDING,
    val currentSeat: Int = (forehand + 1) % TAROCK_SEATS,
    val passed: Set<Int> = emptySet(),
    /** Everything said so far, in this order. */
    val bids: List<TarockBid> = emptyList(),
    val highestBid: TarockContract? = null,
    val highestSeat: Int? = null,
    val contract: TarockContract? = null,
    /** Whoever holds it plays with the declarer. */
    val calledCard: TarockCard? = null,
    /** Nobody has said its name: the only king the declarer doesn't have. */
    val isFourthKing: Boolean = false,
    /** Holds the [calledCard]. Null when the declarer is alone, also because it lay in the talon. Secret until [isPartnerKnown]. */
    val partner: Int? = null,
    val chosenHalf: Int? = null,
    val laidAway: List<TarockCard> = emptyList(),
    val announcements: List<TarockAnnouncement> = emptyList(),
    val doubles: Map<DoubleTarget, Int> = emptyMap(),
    /** Who had their first turn of announcing. */
    val spoken: Set<Int> = emptySet(),
    /** Doubled or announced since that seat was asked the last time. */
    val unanswered: Map<Int, Set<DoubleTarget>> = emptyMap(),
    /** Seats that announced or doubled something. By that everybody knows whose side they are on. */
    val outspoken: Set<Int> = emptySet(),
    val leader: Int = forehand,
    val table: List<TarockCard> = emptyList(),
    val tricks: List<TarockTrick> = emptyList(),
    val hasGivenUp: Boolean = false,
) {
    /** The one who plays the game; null while bidding. In Trischaken it is the forehand, but everybody plays alone. */
    val declarer: Int? get() = highestSeat.takeIf { contract != null }

    val isOver: Boolean get() = phase == TarockPhase.ROUND_DONE

    val isTrischaken: Boolean get() = contract == TarockContract.TRISCHAKEN

    private val hasCalledCardBeenPlayed: Boolean get() = calledCard != null && (calledCard in table || tricks.any { calledCard in it.cards })

    val isPartnerKnown: Boolean get() = partner != null && (partner in outspoken || hasCalledCardBeenPlayed)

    val isTalonOpen: Boolean get() = contract?.talon == TalonUse.HALF && phase != TarockPhase.CALLING_KING

    /** Everybody knows that nobody helps the declarer. */
    val isKnownToBeAlone: Boolean
        get() = contract != null && !isTrischaken && (!contract.hasPartner || (isTalonOpen && partner == null && calledCard != null) || (isOver && partner == null))

    fun isOnDeclarersSide(seat: Int): Boolean = seat == declarer || seat == partner

    private fun nextOf(seat: Int) = (seat + 1) % TAROCK_SEATS

    // ── Bidding ──

    /** Only the forehand is left, so it chooses freely. */
    private val isFreeChoice: Boolean get() = phase == TarockPhase.BIDDING && highestBid == null && passed.size == TAROCK_SEATS - 1

    val canPass: Boolean get() = phase == TarockPhase.BIDDING && !isFreeChoice

    val possibleBids: List<TarockContract>
        get() = if (phase != TarockPhase.BIDDING) emptyList() else TarockContract.entries.filter { bid ->
            val hand = hands[currentSeat]
            bid !in rules.switchedOff &&
                (if (bid.isForehandOnly) isFreeChoice else bid.rank > (highestBid?.rank ?: 0)) &&
                bid.bird?.birdCard.let { it == null || it in hand } &&
                (bid.kind != TarockKind.COLOR || hand.count { !it.isTarock } >= SUIT_CARDS_FOR_COLOR)
        }

    fun bid(contract: TarockContract): TarockRound? {
        if (contract !in possibleBids) return null
        val next = copy(highestBid = contract, highestSeat = currentSeat, bids = bids + TarockBid(currentSeat, contract))
        return if (passed.size == TAROCK_SEATS - 1) next.begin() else next.toNextBidder()
    }

    fun pass(): TarockRound? {
        if (!canPass) return null
        val next = copy(passed = passed + currentSeat, bids = bids + TarockBid(currentSeat, null))
        return if (next.passed.size == TAROCK_SEATS - 1 && next.highestBid != null) next.begin() else next.toNextBidder()
    }

    private fun toNextBidder(): TarockRound = copy(currentSeat = (1..TAROCK_SEATS).map { (currentSeat + it) % TAROCK_SEATS }.first { it !in passed })

    private fun begin(): TarockRound {
        val contract = checkNotNull(highestBid)
        val declarer = checkNotNull(highestSeat)
        val begun = copy(
            contract = contract,
            currentSeat = declarer,
            leader = if (contract.kind == TarockKind.NEGATIVE) declarer else forehand,
            announcements = listOfNotNull(contract.bird?.let { TarockAnnouncement(it, declarer) }),
        )
        return when {
            contract == TarockContract.TRISCHAKEN -> begun.play()
            contract.hasPartner -> begun.copy(phase = TarockPhase.CALLING_KING)
            else -> begun.takeTalon()
        }
    }

    /** As if [seat] had won the bidding with [contract]. */
    internal fun withContract(contract: TarockContract, seat: Int): TarockRound =
        copy(highestBid = contract, highestSeat = seat, passed = hands.indices.toSet() - seat).begin()

    // ── Calling, talon ──

    val callable: List<TarockCard>
        get() = if (phase != TarockPhase.CALLING_KING) emptyList() else {
            val hand = hands[currentSeat].toSet()
            (KING downTo 1).firstNotNullOf { rank -> PLAIN_SUITS.map { TarockCard(it, rank) }.filter { it !in hand }.ifEmpty { null } }
        }

    fun call(card: TarockCard): TarockRound? = if (card !in callable) null else copy(
        calledCard = card,
        isFourthKing = card.isKing && callable.size == 1,
        partner = hands.indices.find { card in hands[it] },
    ).takeTalon()

    private fun takeTalon(): TarockRound = when (checkNotNull(contract).talon) {
        TalonUse.NONE -> startAnnouncing()
        TalonUse.HALF -> copy(phase = TarockPhase.CHOOSING_TALON)
        TalonUse.WHOLE -> copy(phase = TarockPhase.LAYING_AWAY, hands = handsWith(talon.flatten()))
    }

    private fun handsWith(more: List<TarockCard>) = hands.mapIndexed { seat, hand -> if (seat == declarer) (hand + more).inHandOrder() else hand }

    fun chooseHalf(index: Int): TarockRound? =
        if (phase != TarockPhase.CHOOSING_TALON || index !in talon.indices) null
        else copy(phase = TarockPhase.LAYING_AWAY, chosenHalf = index, hands = handsWith(talon[index]))

    /** The called card lies in the talon, so nobody would help. */
    val canGiveUp: Boolean get() = phase == TarockPhase.CHOOSING_TALON && calledCard != null && partner == null

    fun giveUp(): TarockRound? = if (canGiveUp) copy(hasGivenUp = true, phase = TarockPhase.ROUND_DONE) else null

    val layAwayCount: Int get() = if (phase == TarockPhase.LAYING_AWAY) hands[currentSeat].size - HAND_CARDS else 0

    /** First what has to go while there is enough of it, then the rest: Tarock only when nothing else is left, in a Farbendreier the other way round. */
    private val layAwayGroups: Pair<List<TarockCard>, List<TarockCard>>
        get() {
            val allowed = hands[currentSeat].filter { !it.isKing && !it.isTrull && it != contract?.bird?.birdCard }
            val (tarocks, plain) = allowed.partition { it.isTarock }
            return if (contract?.kind == TarockKind.COLOR) tarocks to plain else plain to tarocks
        }

    val mustLayAway: List<TarockCard> get() = if (phase == TarockPhase.LAYING_AWAY) layAwayGroups.first.takeIf { it.size < layAwayCount }.orEmpty() else emptyList()

    val canLayAway: List<TarockCard>
        get() = if (phase != TarockPhase.LAYING_AWAY) emptyList() else layAwayGroups.let { (first, second) -> if (first.size >= layAwayCount) first else first + second }

    fun layAway(cards: Set<TarockCard>): TarockRound? {
        if (cards.size != layAwayCount || cards.isEmpty() || !canLayAway.containsAll(cards) || !cards.containsAll(mustLayAway)) return null
        return copy(laidAway = cards.toList().inHandOrder(), hands = hands.map { it - cards }).startAnnouncing()
    }

    /** What everybody saw being laid away. */
    val laidAwayOpen: List<TarockCard> get() = laidAway.filter { it.isTarock != (contract?.kind == TarockKind.COLOR) }

    // ── Announcing ──

    private fun startAnnouncing(): TarockRound {
        val isNegative = checkNotNull(contract).kind == TarockKind.NEGATIVE
        val declarer = checkNotNull(declarer)
        return when {
            // There are no bonuses either, so nobody has anything to say
            isNegative && !rules.hasDoubling -> play()
            isNegative -> copy(phase = TarockPhase.ANNOUNCING, currentSeat = nextOf(declarer), spoken = setOf(declarer))
            else -> copy(phase = TarockPhase.ANNOUNCING, currentSeat = declarer)
        }
    }

    val possibleBonuses: List<TarockBonus>
        get() {
            val seat = currentSeat
            if (phase != TarockPhase.ANNOUNCING || seat in spoken || contract?.kind == TarockKind.NEGATIVE) return emptyList()
            val said = announcements.map { it.bonus }.toSet()
            val ofOwnSide = announcements.filter { isOnDeclarersSide(it.seat) == isOnDeclarersSide(seat) }.map { it.bonus }.toSet()
            val kinds = if (contract?.kind == TarockKind.COLOR) TarockBonus.COLOR else TarockBonus.entries
            return (kinds - said).filter { bonus ->
                when {
                    bonus.birdCard != null -> bonus.birdCard in hands[seat]
                    bonus == TarockBonus.KOENIG_ULTIMO -> calledCard != null && (seat == partner || (seat == declarer && (calledCard in hands[seat] || !isKnownToBeAlone)))
                    bonus in TarockBonus.PART_OF_VALAT -> TarockBonus.VALAT !in ofOwnSide
                    else -> ofOwnSide.none { it in TarockBonus.PART_OF_VALAT }
                }
            }
        }

    val possibleDoubles: List<DoubleTarget>
        get() {
            if (phase != TarockPhase.ANNOUNCING || !rules.hasDoubling) return emptyList()
            val seat = currentSeat
            if (contract?.kind == TarockKind.NEGATIVE) {
                val games = hands.indices.filter { it != declarer && (seat == declarer || it == seat) }.map { DoubleTarget(null, it) }
                return games.filter { factorOf(it).let { factor -> if (seat == declarer) factor == 2 else factor == 1 || factor == 4 } }
            }
            val targets = listOf(DoubleTarget(null) to true) + announcements.map { DoubleTarget(it.bonus) to isOnDeclarersSide(it.seat) }
            return targets.filter { (target, isOfDeclarer) -> (if (isOnDeclarersSide(seat) == isOfDeclarer) factorOf(target) == 2 else factorOf(target).let { it == 1 || it == 4 }) }.map { it.first }
        }

    fun factorOf(target: DoubleTarget): Int = doubles[target] ?: 1

    /** The current seat says all it wants to say at once; nothing means "good". */
    fun announce(bonuses: Set<TarockBonus>, targets: Set<DoubleTarget>): TarockRound? {
        if (phase != TarockPhase.ANNOUNCING || !possibleBonuses.containsAll(bonuses) || !possibleDoubles.containsAll(targets)) return null
        if (TarockBonus.VALAT in bonuses && bonuses.any { it in TarockBonus.PART_OF_VALAT }) return null
        val seat = currentSeat
        val news = targets + bonuses.map { DoubleTarget(it) }
        val next = copy(
            announcements = announcements + bonuses.map { TarockAnnouncement(it, seat) },
            doubles = doubles + targets.associateWith { factorOf(it) * 2 },
            spoken = spoken + seat,
            unanswered = hands.indices.associateWith { if (it == seat) emptySet() else unanswered[it].orEmpty() + news },
            outspoken = if (news.isEmpty()) outspoken else outspoken + seat,
        )
        val waiting = (1..TAROCK_SEATS).map { (seat + it) % TAROCK_SEATS }.firstOrNull { next.hasToSpeak(it) }
        return if (waiting == null) next.play() else next.copy(currentSeat = waiting)
    }

    private fun hasToSpeak(seat: Int): Boolean =
        seat !in spoken || unanswered[seat].orEmpty().let { news -> news.isNotEmpty() && copy(currentSeat = seat).possibleDoubles.any { it in news } }

    // ── Playing ──

    private fun play(): TarockRound = copy(phase = TarockPhase.PLAYING, currentSeat = leader)

    val playable: List<TarockCard> get() = if (phase == TarockPhase.PLAYING) playableCards(hands[currentSeat], table, checkNotNull(contract).kind) else emptyList()

    /** In Trischaken the cards of the talon go with the first six tricks. */
    val talonCard: TarockCard? get() = if (isTrischaken) talon.flatten().getOrNull(tricks.size) else null

    fun play(card: TarockCard): TarockRound? {
        if (card !in playable) return null
        val next = copy(hands = hands.mapIndexed { seat, hand -> if (seat == currentSeat) hand - card else hand }, table = table + card)
        if (next.table.size < TAROCK_SEATS) return next.copy(currentSeat = nextOf(currentSeat))
        val winner = (leader + winningIndex(next.table, checkNotNull(contract).kind)) % TAROCK_SEATS
        val done = next.copy(tricks = tricks + TarockTrick(leader, next.table, winner, talonCard), table = emptyList(), leader = winner, currentSeat = winner)
        return if (done.hands.all { it.isEmpty() } || done.isLostAlready()) done.copy(phase = TarockPhase.ROUND_DONE) else done
    }

    /** More tricks than a negative game allows: nobody has to play it out. */
    private fun isLostAlready(): Boolean = contract?.tricksToWin.let { it != null && tricksOf(checkNotNull(declarer)) > it }

    fun tricksOf(seat: Int): Int = tricks.count { it.winner == seat }

    companion object {
        /** A Farbenspiel needs that many cards that are no Tarock. */
        const val SUIT_CARDS_FOR_COLOR = 6
        const val TALON_CARDS = 6

        fun deal(random: Random, forehand: Int, rules: TarockRules = TarockRules()): TarockRound {
            val cards = TAROCK_DECK.shuffled(random)
            return TarockRound(
                hands = cards.drop(TALON_CARDS).chunked(HAND_CARDS) { it.inHandOrder() },
                talon = cards.take(TALON_CARDS).chunked(TALON_CARDS / 2) { it.toList() },
                forehand = forehand,
                rules = rules,
            )
        }
    }
}
