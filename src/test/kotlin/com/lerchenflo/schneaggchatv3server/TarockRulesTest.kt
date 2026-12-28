package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.tarock.DoubleTarget
import com.lerchenflo.schneaggchatv3server.games.live.tarock.KING
import com.lerchenflo.schneaggchatv3server.games.live.tarock.KINGS
import com.lerchenflo.schneaggchatv3server.games.live.tarock.MOND
import com.lerchenflo.schneaggchatv3server.games.live.tarock.PAGAT
import com.lerchenflo.schneaggchatv3server.games.live.tarock.SKUES
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TAROCK_DECK
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TRULL
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TalonUse
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockAnnouncement
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockAgent
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockBonus
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockBotLevel
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockCard
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockContract
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockKind
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockPhase
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockRound
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockRules
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockSeatView
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockSuit
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockTrick
import com.lerchenflo.schneaggchatv3server.games.live.tarock.playableCards
import com.lerchenflo.schneaggchatv3server.games.live.tarock.resultOf
import com.lerchenflo.schneaggchatv3server.games.live.tarock.winningIndex
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rules of Tarock without lobby and clock (docs/live-tarock-frames.md). */
class TarockRulesTest {

    private fun t(rank: Int) = TarockCard(TarockSuit.TAROCK, rank)
    private fun herz(rank: Int) = TarockCard(TarockSuit.HERZ, rank)
    private fun pik(rank: Int) = TarockCard(TarockSuit.PIK, rank)

    // ── Cards and tricks ──

    @Test
    fun `54 cards with 70 points`() {
        assertEquals(54, TAROCK_DECK.toSet().size)
        assertEquals(70 * 3, TAROCK_DECK.sumOf { it.thirds })
        assertEquals(listOf(5, 4, 3, 2, 1, 1), listOf(8, 7, 6, 5, 4, 1).map { herz(it).points })
        assertEquals(listOf(5, 1, 1, 5, 5), listOf(1, 2, 20, 21, 22).map { t(it).points })
    }

    @Test
    fun `who wins a trick`() {
        fun winner(vararg cards: TarockCard, kind: TarockKind = TarockKind.POSITIVE) = cards[winningIndex(cards.toList(), kind)]
        assertEquals(herz(7), winner(herz(5), pik(8), herz(7), pik(1)))
        assertEquals(t(3), winner(herz(8), t(2), t(3), pik(1)))
        assertEquals(herz(5), winner(herz(5), t(20), pik(8), herz(2), kind = TarockKind.COLOR), "Tarock beats nothing there")
        assertEquals(t(9), winner(t(4), t(9), herz(8), t(5), kind = TarockKind.COLOR))
        assertEquals(PAGAT, winner(SKUES, MOND, PAGAT, t(9)), "all of the Trull")
        assertEquals(PAGAT, winner(MOND, herz(8), SKUES, PAGAT, kind = TarockKind.COLOR))
        assertEquals(SKUES, winner(SKUES, MOND, t(2), PAGAT.copy(rank = 3)))
    }

    @Test
    fun `follow suit, else Tarock - and beat the table only in negative games`() {
        val hand = listOf(herz(3), herz(8), pik(4), PAGAT, t(7), t(15))
        fun playable(vararg table: TarockCard, kind: TarockKind = TarockKind.POSITIVE, of: List<TarockCard> = hand) = playableCards(of, table.toList(), kind).toSet()
        val karo = TarockCard(TarockSuit.KARO, 5)
        assertEquals(hand.toSet(), playable())
        assertEquals(setOf(herz(3), herz(8)), playable(herz(5)))
        assertEquals(setOf(PAGAT, t(7), t(15)), playable(karo))
        assertEquals(setOf(herz(3), pik(4)), playable(karo, of = listOf(herz(3), pik(4))))

        val negative = TarockKind.NEGATIVE
        assertEquals(hand.toSet() - PAGAT, playable(kind = negative), "the Pagat is the last Tarock")
        assertEquals(setOf(herz(8)), playable(herz(5), kind = negative))
        assertEquals(setOf(herz(3), herz(8)), playable(herz(5), t(2), kind = negative), "nothing to beat with a suit card any more")
        assertEquals(setOf(t(15)), playable(karo, t(9), kind = negative))
        assertEquals(setOf(t(7), t(15)), playable(karo, t(20), kind = negative))
        assertEquals(setOf(PAGAT), playable(karo, kind = negative, of = listOf(herz(3), PAGAT)))
        assertEquals(setOf(PAGAT), playable(SKUES, MOND, kind = negative), "it wins this one")

        assertEquals(setOf(herz(3), herz(8), pik(4)), playable(kind = TarockKind.COLOR), "suits first")
        assertEquals(setOf(PAGAT, t(7), t(15)), playable(karo, kind = TarockKind.COLOR))
    }

    // ── Bidding ──

    private fun dealt(seed: Int = 1) = TarockRound.deal(Random(seed), forehand = 0)
    private fun TarockRound.passes(count: Int) = (1..count).fold(this) { round, _ -> assertNotNull(round.pass()) }

    @Test
    fun `the others bid first, then the forehand, and whoever passed is out`() {
        var round = dealt()
        assertEquals(1, round.currentSeat)
        assertTrue(round.possibleBids.none { it.isForehandOnly })
        round = assertNotNull(round.bid(TarockContract.PICCOLO))
        assertNull(round.bid(TarockContract.ZWICCOLO), "worth the same")
        round = round.passes(2)
        assertEquals(0, round.currentSeat)
        round = assertNotNull(round.bid(TarockContract.SOLORUFER))
        assertEquals(1, round.currentSeat)
        assertTrue(TarockContract.SOLORUFER !in round.possibleBids && TarockContract.BETTLER in round.possibleBids)
        round = round.passes(1)
        assertEquals(TarockContract.SOLORUFER to 0, round.contract to round.declarer)
        assertEquals(TarockPhase.CALLING_KING, round.phase)
    }

    @Test
    fun `everybody passed - the forehand has to choose, and only then its own games`() {
        val round = dealt().passes(3)
        assertFalse(round.canPass)
        assertNull(round.pass())
        assertTrue(round.possibleBids.containsAll(listOf(TarockContract.RUFER, TarockContract.TRISCHAKEN, TarockContract.SECHSERDREIER, TarockContract.DREIER)))
        val trischaken = assertNotNull(round.bid(TarockContract.TRISCHAKEN))
        assertEquals(TarockPhase.PLAYING to 0, trischaken.phase to trischaken.currentSeat)
        assertEquals(trischaken.talon.flatten().first(), trischaken.talonCard)
    }

    @Test
    fun `a bird has to be in the hand, a Farbenspiel needs six suit cards`() {
        repeat(300) { seed ->
            val round = dealt(seed)
            val hand = round.hands[1]
            assertEquals(PAGAT in hand, TarockContract.PAGATRUFER in round.possibleBids)
            assertEquals(t(4) in hand, TarockContract.QUAPILRUFER in round.possibleBids)
            assertEquals(hand.count { !it.isTarock } >= 6, TarockContract.FARBENSOLO in round.possibleBids)
        }
    }

    @Test
    fun `games the host switched off can't be bid, the Rufer always can`() {
        val all = TarockContract.entries - TarockContract.RUFER
        repeat(100) { seed ->
            val some = TarockRound.deal(Random(seed), forehand = 0, TarockRules(switchedOff = setOf(TarockContract.ZWICCOLO, TarockContract.TRISCHAKEN)))
            assertEquals(dealt(seed).possibleBids - TarockContract.ZWICCOLO, some.possibleBids)
            assertNull(some.bid(TarockContract.ZWICCOLO))
            assertTrue(TarockContract.TRISCHAKEN !in some.passes(3).possibleBids)

            val none = TarockRound.deal(Random(seed), forehand = 0, TarockRules(switchedOff = all.toSet()))
            assertEquals(emptyList(), none.possibleBids)
            assertEquals(listOf(TarockContract.RUFER), none.passes(3).possibleBids)
        }
    }

    @Test
    fun `without doubling nobody doubles, and negative games begin at once`() {
        val rules = TarockRules(hasDoubling = false)
        val bettler = TarockRound.deal(Random(1), forehand = 0, rules).withContract(TarockContract.BETTLER, 2)
        assertEquals(TarockPhase.PLAYING to 2, bettler.phase to bettler.currentSeat)
        var solo = TarockRound.deal(Random(1), forehand = 0, rules).withContract(TarockContract.SOLODREIER, 2)
        repeat(solo.hands.size) {
            assertEquals(TarockPhase.ANNOUNCING, solo.phase)
            assertEquals(emptyList(), solo.possibleDoubles)
            assertNull(solo.announce(emptySet(), setOf(DoubleTarget(null))))
            solo = assertNotNull(solo.announce(emptySet(), emptySet()))
        }
        assertEquals(TarockPhase.PLAYING, solo.phase)
    }

    @Test
    fun `everything said in the bidding is remembered in its order`() {
        val round = assertNotNull(dealt().bid(TarockContract.PICCOLO)).passes(2).let { assertNotNull(it.bid(TarockContract.SOLORUFER)) }.passes(1)
        assertEquals(listOf(1 to TarockContract.PICCOLO, 2 to null, 3 to null, 0 to TarockContract.SOLORUFER, 1 to null), round.bids.map { it.seat to it.contract })
    }

    // ── Whole rounds at random ──

    private fun randomMove(round: TarockRound, random: Random): TarockRound? = when (round.phase) {
        TarockPhase.BIDDING -> if (round.canPass && random.nextInt(3) > 0) round.pass() else round.possibleBids.randomOrNull(random)?.let(round::bid) ?: round.pass()
        TarockPhase.CALLING_KING -> round.call(round.callable.random(random))
        TarockPhase.CHOOSING_TALON -> if (round.canGiveUp && random.nextBoolean()) round.giveUp() else round.chooseHalf(random.nextInt(2))
        TarockPhase.LAYING_AWAY -> round.layAway((round.mustLayAway + (round.canLayAway - round.mustLayAway.toSet()).shuffled(random)).take(round.layAwayCount).toSet())
        TarockPhase.ANNOUNCING -> round.announce(
            round.possibleBonuses.filter { random.nextInt(5) == 0 }.toSet().let { if (TarockBonus.VALAT in it) setOf(TarockBonus.VALAT) else it },
            round.possibleDoubles.filter { random.nextInt(3) == 0 }.toSet(),
        )
        else -> round.play(round.playable.random(random))
    }

    @Test
    fun `random rounds always end, all cards are there, and the points add up`() {
        val random = Random(3)
        val seen = mutableSetOf<TarockContract>()
        repeat(6_000) { number ->
            var round = TarockRound.deal(random, forehand = number % 4)
            var moves = 0
            while (!round.isOver) {
                round = assertNotNull(randomMove(round, random), "stuck in ${round.phase} of ${round.contract}")
                assertTrue(moves++ < 200)
                if (round.phase == TarockPhase.ANNOUNCING) assertTrue(round.hands.all { it.size == 12 })
                round.partner?.let { partner -> assertTrue(partner != round.declarer) }
            }
            val contract = round.contract!!
            seen += contract
            val result = resultOf(round)
            assertEquals(0, result.changes.sum(), "$result")
            if (result.thirds.isNotEmpty()) assertEquals(210, result.thirds.sum(), "$contract")
            assertTrue(round.laidAway.none { it.isKing || it.isTrull })
            if (contract.talon == TalonUse.HALF && !round.hasGivenUp) assertEquals(3, round.laidAway.size)
            if (contract != TarockContract.TRISCHAKEN && !round.hasGivenUp && contract.kind != TarockKind.NEGATIVE) assertEquals(12, round.tricks.size)
        }
        assertEquals(TarockContract.entries.toSet(), seen)
    }

    @Test
    fun `called - a king the own hand doesn't have, the fourth one without its name`() {
        repeat(3_000) { seed ->
            val round = dealt(seed).withContract(TarockContract.RUFER, 0)
            val own = round.hands[0].filter { it.isKing }
            assertEquals(if (own.size == 4) 0 else 4 - own.size, round.callable.count { it.isKing })
            val called = assertNotNull(round.call(round.callable.first()))
            assertEquals(own.size == 3, called.isFourthKing)
            assertEquals(called.calledCard in called.talon.flatten(), called.canGiveUp)
            assertEquals(called.canGiveUp, called.isKnownToBeAlone)
            assertFalse(called.isPartnerKnown)
        }
    }

    // ── Scoring ──

    /**
     * Twelve tricks where seat 0 plays with seat 2 (or alone) against the others. [winners] of the tricks; every trick has
     * four cards, dealt from the deck without the talon. [special] cards lie in the trick with that index, each at its seat.
     */
    private fun played(contract: TarockContract, winners: List<Int>, partner: Int? = null, special: Map<Int, Map<Int, TarockCard>> = emptyMap(), change: (TarockRound) -> TarockRound = { it }): TarockRound {
        val fixed = special.values.flatMap { it.values }.toSet()
        val free = ArrayDeque((TAROCK_DECK - fixed).sortedBy { it.points })
        val talon = List(6) { free.removeFirst() }.chunked(3)
        val tricks = winners.mapIndexed { index, winner -> TarockTrick(leader = 0, cards = List(4) { seat -> special[index]?.get(seat) ?: free.removeFirst() }, winner = winner) }
        return change(
            TarockRound(
                hands = List(4) { emptyList() }, talon = talon, forehand = 0, phase = TarockPhase.ROUND_DONE, highestBid = contract, highestSeat = 0,
                contract = contract, partner = partner, chosenHalf = if (contract.talon == TalonUse.HALF) 0 else null, tricks = tricks,
                calledCard = if (contract.hasPartner) KINGS[0] else null,
            ),
        )
    }

    /** The declarer wins the last tricks, with all the points, or the first ones. */
    private val won = List(6) { 1 } + List(6) { 0 }
    private val lost = List(6) { 0 } + List(6) { 1 }

    private fun TarockRound.line(bonus: TarockBonus) = resultOf(this).lines.find { it.target == bonus }

    @Test
    fun `the values of the table`() {
        val rufer = resultOf(played(TarockContract.RUFER, won, partner = 2))
        val perPlayer = rufer.lines.sumOf { if (it.isForDeclarer) it.value else -it.value }
        assertEquals(10, rufer.lines.first().value)
        assertEquals(listOf(perPlayer, -perPlayer, perPlayer, -perPlayer), rufer.changes)
        for ((contract, value) in listOf(TarockContract.DREIER to 50, TarockContract.SOLODREIER to 100, TarockContract.FARBENSOLO to 100, TarockContract.SECHSERDREIER to 50)) {
            val game = resultOf(played(contract, won)).lines.first()
            assertEquals(value to true, game.value to game.isForDeclarer, "$contract")
        }
        assertEquals(100, resultOf(played(TarockContract.SECHSERDREIER, lost)).lines.first().value, "lost it costs twice as much")
        assertEquals(50, resultOf(played(TarockContract.DREIER, lost)).lines.first().value)
    }

    @Test
    fun `negative games - exactly the promised tricks, everybody doubles alone`() {
        fun result(contract: TarockContract, tricks: Int, change: (TarockRound) -> TarockRound = { it }) =
            resultOf(played(contract, List(tricks) { 0 } + List(12 - tricks) { 1 }, change = change)).changes
        assertEquals(listOf(120, -40, -40, -40), result(TarockContract.BETTLER, 0))
        assertEquals(listOf(-120, 40, 40, 40), result(TarockContract.BETTLER, 1))
        assertEquals(listOf(60, -20, -20, -20), result(TarockContract.PICCOLO, 1))
        assertEquals(listOf(-60, 20, 20, 20), result(TarockContract.PICCOLO, 0))
        assertEquals(listOf(180, -60, -60, -60), result(TarockContract.ZWICCOLO_OUVERT, 2))
        assertEquals(listOf(-160, 40, 80, 40), result(TarockContract.BETTLER, 1) { it.copy(doubles = mapOf(DoubleTarget(null, 2) to 2)) })
    }

    @Test
    fun `birds win their own trick, caught they count for the others`() {
        val inLast = mapOf(11 to mapOf(0 to PAGAT))
        fun line(winner: Int, announced: Boolean, solo: Boolean = false) = played(if (solo) TarockContract.SOLODREIER else TarockContract.DREIER, won.dropLast(1) + winner, special = inLast) {
            if (announced) it.copy(announcements = listOf(TarockAnnouncement(TarockBonus.PAGAT, 0))) else it
        }.line(TarockBonus.PAGAT)!!.let { it.value to it.isForDeclarer }
        assertEquals(10 to true, line(winner = 0, announced = false))
        assertEquals(20 to true, line(winner = 0, announced = true))
        assertEquals(10 to false, line(winner = 1, announced = false))
        assertEquals(20 to false, line(winner = 3, announced = true))
        assertEquals(40 to true, line(winner = 0, announced = true, solo = true), "without the talon twice as much")

        val uhu = played(TarockContract.DREIER, won, special = mapOf(10 to mapOf(0 to t(2))))
        assertEquals(20, uhu.line(TarockBonus.UHU)?.value)
        assertNull(played(TarockContract.DREIER, won, special = mapOf(9 to mapOf(0 to t(2)))).line(TarockBonus.UHU), "not its trick")
    }

    @Test
    fun `king ultimo, Trull, four kings, doubled`() {
        val ultimo = played(TarockContract.RUFER, won.dropLast(1) + 0, partner = 2, special = mapOf(11 to mapOf(2 to KINGS[0])))
        assertEquals(10 to true, ultimo.line(TarockBonus.KOENIG_ULTIMO)!!.let { it.value to it.isForDeclarer })
        assertEquals(false, ultimo.copy(tricks = ultimo.tricks.dropLast(1) + ultimo.tricks.last().copy(winner = 1)).line(TarockBonus.KOENIG_ULTIMO)!!.isForDeclarer)

        val all = played(TarockContract.DREIER, won, special = mapOf(11 to mapOf(0 to SKUES, 1 to MOND, 2 to PAGAT), 10 to KINGS.withIndex().associate { it.index to it.value }))
        assertEquals(10, all.line(TarockBonus.TRULL)?.value)
        assertEquals(10, all.line(TarockBonus.VIER_KOENIGE)?.value)
        val doubled = all.copy(announcements = listOf(TarockAnnouncement(TarockBonus.TRULL, 1)), doubles = mapOf(DoubleTarget(TarockBonus.TRULL) to 4, DoubleTarget(null) to 2))
        assertEquals(80 to true, doubled.line(TarockBonus.TRULL)!!.let { it.value to it.isForDeclarer }, "announced by the others, and lost")
        assertEquals(100, resultOf(doubled).lines.first().value)
    }

    @Test
    fun `every trick - four times the game, announced eight times`() {
        val all = played(TarockContract.DREIER, List(12) { 0 }, special = mapOf(11 to mapOf(0 to PAGAT)))
        assertEquals(listOf(TarockBonus.VALAT to 200, TarockBonus.PAGAT to 10), resultOf(all).lines.map { it.target to it.value })
        val announced = all.copy(announcements = listOf(TarockAnnouncement(TarockBonus.VALAT, 0)))
        assertEquals(400 to true, announced.line(TarockBonus.VALAT)!!.let { it.value to it.isForDeclarer })
        val failed = announced.copy(tricks = announced.tricks.dropLast(1) + announced.tricks.last().copy(winner = 2))
        assertEquals(400 to false, failed.line(TarockBonus.VALAT)!!.let { it.value to it.isForDeclarer })
        assertEquals(200, played(TarockContract.DREIER, List(12) { 1 + it % 3 }).line(TarockBonus.VALAT)?.value, "against the declarer too")
    }

    @Test
    fun `Solorufer with the called king in the talon - its half counts for the declarer, no double does`() {
        val round = played(TarockContract.SOLORUFER, won) { it.copy(calledCard = it.talon[1][0], doubles = mapOf(DoubleTarget(null) to 4)) }
        val normal = played(TarockContract.SOLORUFER, won)
        assertEquals(20, resultOf(round).lines.first().value)
        assertEquals(round.talon[1].sumOf { it.thirds }, resultOf(round).thirds[0] - resultOf(normal).thirds[0])
    }

    @Test
    fun `giving up costs the value of the game for each of them`() {
        val round = (1..500).firstNotNullOf { seed -> dealt(seed).withContract(TarockContract.RUFER, 0).let { it.call(it.callable.first()) }?.takeIf { it.canGiveUp } }
        assertEquals(listOf(-30, 10, 10, 10), resultOf(assertNotNull(round.giveUp())).changes)
    }

    @Test
    fun `Trischaken - who pays, and how much`() {
        fun changes(winners: List<Int>, forehand: Int = 3) = resultOf(played(TarockContract.TRISCHAKEN, winners) { it.copy(forehand = forehand) }).changes
        val most = List(12) { (it + 3) % 4 }
        assertEquals(listOf(10, 10, -30, 10), changes(most))
        assertEquals(listOf(20, 20, -60, 20), changes(most, forehand = 2), "the forehand twice")
        assertEquals(listOf(20, 20, -60, 20), changes(listOf(0, 1, 3) + List(9) { 2 }), "a majority twice")
        assertEquals(listOf(0, 0, -40, 40), changes(listOf(0, 1) + List(10) { 2 }), "all of it for the one without a trick")
    }

    // ── Announcing ──

    @Test
    fun `the declarer first, everybody once, then only who has something to answer`() {
        var round = dealt(4).withContract(TarockContract.SOLODREIER, 2)
        assertEquals(TarockPhase.ANNOUNCING to 2, round.phase to round.currentSeat)
        assertTrue(round.possibleDoubles.isEmpty(), "nobody doubles the own game")
        round = assertNotNull(round.announce(emptySet(), emptySet()))
        assertEquals(3, round.currentSeat)
        round = assertNotNull(round.announce(emptySet(), setOf(DoubleTarget(null))))
        round = assertNotNull(assertNotNull(round.announce(emptySet(), emptySet())).announce(emptySet(), emptySet()))
        assertEquals(2, round.currentSeat, "Kontra has to be answered")
        assertTrue(round.possibleBonuses.isEmpty(), "too late for these")
        round = assertNotNull(round.announce(emptySet(), setOf(DoubleTarget(null))))
        assertEquals(4, round.factorOf(DoubleTarget(null)))
        assertEquals(3, round.currentSeat)
        round = assertNotNull(assertNotNull(assertNotNull(round.announce(emptySet(), emptySet())).announce(emptySet(), emptySet())).announce(emptySet(), emptySet()))
        assertEquals(TarockPhase.PLAYING to 0, round.phase to round.currentSeat)
    }

    // ── Computer players ──

    private val hard get() = TarockAgent(TarockBotLevel.HARD.misjudged, Random(1))

    @Test
    fun `computer players bid games they can win, about as often as they lose them`() {
        val results = (1..400).toList().parallelStream().map { seed ->
            val random = Random(seed)
            var round = TarockRound.deal(random, forehand = seed % 4)
            while (!round.isOver) round = hard.play(round)
            resultOf(round)
        }.toList()
        results.groupBy { it.contract }.toSortedMap().forEach { (contract, games) ->
            println("tarock bots: $contract ${games.size} times, won ${games.count { it.isWon }}, declarer ${games.map { it.changes[it.declarerSeats.first()] }.average().toInt()}")
        }
        val games = results.flatMap { result -> result.lines.take(1) }
        println("tarock bots: factors ${games.groupingBy { it.factor }.eachCount()}, every trick ${games.count { it.target == TarockBonus.VALAT && !it.isAnnounced }}, announced ${games.count { it.target == TarockBonus.VALAT && it.isAnnounced }} times")
        println("tarock bots: bonuses said and won " + results.flatMap { it.lines.drop(1) }.filter { it.isAnnounced }.groupBy { it.target }.map { (target, lines) -> "$target ${lines.size}, factors ${lines.map { it.factor }.average()}" })
        val withGame = results.filter { it.contract != TarockContract.TRISCHAKEN }
        assertTrue(results.map { it.contract }.toSet().size >= 5)
        assertTrue(withGame.count { it.isWon } in withGame.size * 45 / 100..withGame.size * 85 / 100, "${withGame.count { it.isWon }} of ${withGame.size}")
    }

    @Test
    fun `the higher level wins`() {
        TarockBotLevel.entries.zipWithNext().forEach { (weak, strong) ->
            // The same cards again with swapped seats, so they decide nothing
            val gained = (1..800).toList().parallelStream().map { seed ->
                (0..1).sumOf { turn ->
                    val levels = List(4) { if (it % 2 == turn) strong else weak }
                    val random = Random(seed)
                    var round = TarockRound.deal(random, forehand = seed % 4)
                    while (!round.isOver) round = TarockAgent(levels[round.currentSeat].misjudged, random).play(round)
                    resultOf(round).changes.filterIndexed { seat, _ -> levels[seat] == strong }.sum()
                }
            }.toList().average() / 4
            println("tarock bots: $strong against $weak $gained a round")
            assertTrue(gained > 2, "$strong against $weak: $gained")
        }
    }

    @Test
    fun `computer players win against chance`() {
        val totals = (1..200).toList().parallelStream().map { seed ->
            val random = Random(seed)
            var round = TarockRound.deal(random, forehand = seed % 4)
            while (!round.isOver) round = assertNotNull(if (round.currentSeat == seed / 4 % 4) hard.play(round) else if (round.phase == TarockPhase.BIDDING && round.canPass) round.pass() else randomMove(round, random))
            resultOf(round).changes[seed / 4 % 4]
        }.toList()
        println("tarock bots: against chance ${totals.average()} a round")
        assertTrue(totals.average() > 10, "${totals.average()}")
    }

    @Test
    fun `computer players don't look at hidden cards, and don't think too long`() {
        val random = Random(8)
        var slowest = 0L
        repeat(60) { number ->
            var round = TarockRound.deal(random, forehand = number % 4)
            while (!round.isOver) {
                val other = TarockSeatView(round).imagine(random)
                val seat = round.currentSeat
                assertEquals(round.hands[seat], other.hands[seat])
                assertEquals(round.hands.map { it.size }, other.hands.map { it.size })
                assertEquals(TAROCK_DECK.toSet(), cardsOf(other), "${round.phase} of ${round.contract}")
                assertEquals(round.playable to round.possibleDoubles, other.playable to other.possibleDoubles)
                val before = System.nanoTime()
                val next = hard.play(round)
                slowest = maxOf(slowest, (System.nanoTime() - before) / 1_000_000)
                val otherNext = hard.play(other)
                assertEquals(next.table to next.highestBid, otherNext.table to otherNext.highestBid, "${round.phase} of ${round.contract}")
                assertEquals(next.announcements to next.chosenHalf, otherNext.announcements to otherNext.chosenHalf)
                round = if (random.nextInt(3) == 0) assertNotNull(randomMove(round, random)) else next
            }
        }
        println("tarock bots: slowest decision $slowest ms")
        assertTrue(slowest < 500, "$slowest ms")
    }

    @Test
    fun `in every imagined deal the same moves are allowed`() {
        (1..8).toList().parallelStream().forEach { part ->
            val random = Random(part)
            repeat(400) { number ->
                var round = TarockRound.deal(random, forehand = number % 4)
                while (!round.isOver) {
                    val other = TarockSeatView(round).imagine(random)
                    val where = "${round.phase} of ${round.contract}, ${round.announcements}"
                    assertEquals(round.playable, other.playable, where)
                    assertEquals(round.possibleBonuses, other.possibleBonuses, where)
                    assertEquals(round.possibleDoubles, other.possibleDoubles, where)
                    assertEquals(round.callable to round.canGiveUp, other.callable to other.canGiveUp, where)
                    round = assertNotNull(randomMove(round, random))
                }
            }
        }
    }

    /** Everything on the table; the Sechserdreier has the talon in the hand or laid away. */
    private fun cardsOf(round: TarockRound): Set<TarockCard> {
        val played = round.tricks.flatMap { it.cards } + round.table
        return (round.hands.flatten() + played + round.laidAway + round.talon.flatten()).toSet()
    }

    @Test
    fun `the called king of the talon can't be laid away, nor a Trull card`() {
        repeat(500) { seed ->
            var round = dealt(seed).withContract(TarockContract.SECHSERDREIER, 1)
            assertEquals(18, round.hands[1].size)
            assertTrue(round.canLayAway.none { it.rank == KING && !it.isTarock || it in TRULL })
            val plain = round.hands[1].count { !it.isTarock && !it.isKing }
            if (plain >= 6) assertTrue(round.canLayAway.none { it.isTarock }) else assertEquals(plain, round.mustLayAway.size)
            round = assertNotNull(round.layAway((round.mustLayAway + (round.canLayAway - round.mustLayAway.toSet())).take(6).toSet()))
            assertTrue(round.laidAwayOpen.all { it.isTarock })
        }
    }
}
