package com.lerchenflo.schneaggchatv3server.games.live.jass

import kotlin.random.Random

const val JASS_SEATS = 4
const val JASS_TRICKS = 9
const val STOECK_POINTS = 20
const val LAST_TRICK_POINTS = 5
const val MATSCH_POINTS = 100

/** Partners sit opposite each other. */
fun teamOf(seat: Int): Int = seat % 2

fun partnerOf(seat: Int): Int = (seat + 2) % JASS_SEATS

/** A finished trick; [cards] in the order they were played, the first one by [leader]. */
data class JassTrick(val leader: Int, val cards: List<JassCard>, val winner: Int)

enum class ScoreReason { TRICK, STOECK, WEIS, MATSCH, WEIS_LOST }

data class JassScore(val team: Int, val points: Int, val reason: ScoreReason)

/**
 * One round of Kreuzjass as played in Vorarlberg (docs/LIVE_JASS_PLAN.md), from the deal to the last
 * trick. Never changes: every move makes a new one, null when the rules don't allow it. Seats 0 to 3
 * sit clockwise.
 */
data class JassRound(
    val hands: List<List<JassCard>>,
    /** Names the trump or pushes, and leads the first trick either way. */
    val starter: Int,
    /** The first round of a match: the starter has to name a suit. */
    val isFirst: Boolean,
    val isNoTrumpAllowed: Boolean = false,
    val isPushed: Boolean = false,
    val call: JassCall? = null,
    /** Who held König and Ober of trump. */
    val stoeckSeat: Int? = null,
    val leader: Int = starter,
    val table: List<JassCard> = emptyList(),
    val tricks: List<JassTrick> = emptyList(),
    val announced: List<AnnouncedWeis> = emptyList(),
    /** The team that writes its Weis, known after the first trick. */
    val weisTeam: Int? = null,
    /** What the last move scored, in the order it counts: the match can end between two of them. */
    val scores: List<JassScore> = emptyList(),
) {
    val isOver: Boolean get() = tricks.size == JASS_TRICKS

    val currentSeat: Int
        get() = when {
            call != null -> (leader + table.size) % JASS_SEATS
            isPushed -> partnerOf(starter)
            else -> starter
        }

    val canPush: Boolean get() = call == null && !isFirst && !isPushed

    val possibleCalls: List<JassCall>
        get() = when {
            call != null -> emptyList()
            isFirst || !isNoTrumpAllowed -> JassCall.WITH_TRUMP
            else -> JassCall.entries
        }

    /** The cards the current seat may play. */
    val playableCards: List<JassCard> get() = if (isOver) emptyList() else call?.playableCards(hands[currentSeat], table).orEmpty()

    fun push(): JassRound? = if (canPush) copy(isPushed = true) else null

    fun name(call: JassCall): JassRound? {
        if (call !in possibleCalls) return null
        val stoeck = call.trump?.let { trump -> setOf(JassCard(trump, Rank.KOENIG), JassCard(trump, Rank.OBER)) }
        return copy(
            call = call,
            stoeckSeat = stoeck?.let { pair -> hands.indices.find { hands[it].containsAll(pair) } },
        )
    }

    /** The current seat plays [card]; [announcesWeis] only matters in the first trick. */
    fun play(card: JassCard, announcesWeis: Boolean = true): JassRound? {
        val call = call ?: return null
        if (card !in playableCards) return null
        val seat = currentSeat
        val weis = if (tricks.isEmpty() && announcesWeis) findWeis(hands[seat]) else emptyList()
        val played = copy(
            hands = hands.mapIndexed { index, hand -> if (index == seat) hand - card else hand },
            table = table + card,
            announced = if (weis.isEmpty()) announced else announced + AnnouncedWeis(seat, weis),
        )
        val stoeck = if (played.completesStoeck(seat, card)) listOf(JassScore(teamOf(seat), STOECK_POINTS, ScoreReason.STOECK)) else emptyList()
        return if (played.table.size < JASS_SEATS) played.copy(scores = stoeck) else played.finishTrick(call, stoeck)
    }

    private fun completesStoeck(seat: Int, card: JassCard): Boolean {
        if (seat != stoeckSeat || card.suit != call?.trump) return false
        val other = when (card.rank) {
            Rank.KOENIG -> Rank.OBER
            Rank.OBER -> Rank.KOENIG
            else -> return false
        }
        return JassCard(card.suit, other) !in hands[seat]
    }

    private fun finishTrick(call: JassCall, stoeck: List<JassScore>): JassRound {
        val winner = (leader + call.winningIndex(table, trickIndex = tricks.size)) % JASS_SEATS
        val allTricks = tricks + JassTrick(leader, table, winner)
        val isLast = allTricks.size == JASS_TRICKS
        val points = table.sumOf(call::pointsOf) + if (isLast) LAST_TRICK_POINTS else 0
        val weisTeam = if (allTricks.size == 1) bestWeisSeat(announced, call)?.let(::teamOf) else weisTeam
        val matschTeam = teamOf(winner).takeIf { isLast && allTricks.all { trick -> teamOf(trick.winner) == teamOf(winner) } }
        return copy(
            leader = winner,
            table = emptyList(),
            tricks = allTricks,
            weisTeam = weisTeam,
            scores = buildList {
                addAll(stoeck)
                add(JassScore(teamOf(winner), points, ScoreReason.TRICK))
                if (allTricks.size == 1 && weisTeam != null) add(JassScore(weisTeam, weisPointsOf(weisTeam), ScoreReason.WEIS))
                if (matschTeam != null) {
                    add(JassScore(matschTeam, MATSCH_POINTS, ScoreReason.MATSCH))
                    // Without a trick the Weis don't count
                    if (weisTeam == 1 - matschTeam) add(JassScore(weisTeam, -weisPointsOf(weisTeam), ScoreReason.WEIS_LOST))
                }
            },
        )
    }

    private fun weisPointsOf(team: Int): Int = announced.filter { teamOf(it.seat) == team }.sumOf { said -> said.weis.sumOf { it.points } }

    companion object {
        /** [previousStarter] is null in the first round, then the holder of the Weli starts. */
        fun deal(random: Random, previousStarter: Int?, isNoTrumpAllowed: Boolean): JassRound {
            val hands = JASS_DECK.shuffled(random).chunked(JASS_DECK.size / JASS_SEATS) { cards -> cards.sortedWith(compareBy({ it.suit }, { it.rank })) }
            return JassRound(
                hands = hands,
                starter = previousStarter?.let { (it + 1) % JASS_SEATS } ?: hands.indexOfFirst { WELI in it },
                isFirst = previousStarter == null,
                isNoTrumpAllowed = isNoTrumpAllowed,
            )
        }
    }
}
