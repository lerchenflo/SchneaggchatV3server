package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.cardai.CardAgent
import com.lerchenflo.schneaggchatv3server.cardai.SchneaggoLearning
import com.lerchenflo.schneaggchatv3server.cardai.SchneaggoTurn
import com.lerchenflo.schneaggchatv3server.cardai.loadNets
import com.lerchenflo.schneaggchatv3server.cardai.trainedSchneaggoPlayer
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoAgent
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoBotLevel
import com.lerchenflo.schneaggchatv3server.games.live.schneaggo.SchneaggoDecision
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.LongAdder
import kotlin.math.sqrt
import kotlin.random.Random

/*
 * A tournament of Schneaggo computer players, only by hand. Arguments: two bots (AI,TODAY), seconds, first deal.
 * The nets come from the system properties "nets" (AI) and "nets2" (AI2).
 * Every deal is played twice, the second time with swapped seats. The rules of the lobby are mixed.
 */

private typealias SchneaggoPlayer = (SchneaggoTurn) -> SchneaggoDecision

private val nets by lazy { loadNets(SchneaggoLearning, File(System.getProperty("nets"))) }
private val otherNets by lazy { loadNets(SchneaggoLearning, File(System.getProperty("nets2"))) }

private val PLAYERS: Map<String, (Random) -> SchneaggoPlayer> = mapOf(
    "AI" to { _ -> trainedSchneaggoPlayer(nets) },
    "AI2" to { _ -> trainedSchneaggoPlayer(otherNets) },
    // Never draws a card with one that fits
    "BRAVE" to { _ -> CardAgent(SchneaggoLearning, nets).let { agent -> { turn -> turn.moves.let { all -> all.dropLast(1).ifEmpty { all } }.let { moves -> moves[agent.best(turn, SchneaggoLearning.look(turn, moves))] } } } },
    // On the server: a level, or N and how wrong it is
    *(SchneaggoBotLevel.entries.map { it.name to it.misjudged } + listOf(0.05, 0.1, 0.15, 0.2, 0.25, 0.3, 0.4, 0.5, 0.7, 1.0).map { "N$it" to it }).map { (name, misjudged) ->
        name to { random: Random -> { turn: SchneaggoTurn -> SchneaggoAgent(misjudged, turn.table.withSchneaggCards, random).decide(turn.table.round) } }
    }.toTypedArray(),
    "TODAY" to { random -> { SchneaggoLearning.byRules(it, random) } },
)

/** [wins] and [points] of one player of the first kind, minus one of the second. */
private class SchneaggoPlayed(val wins: Double, val points: Double, val moves: Int, val isFinished: Boolean)

private class SchneaggoClock { val nanos = LongAdder(); val moves = LongAdder() }

private fun play(seed: Int, seatCount: Int, firsts: Set<Int>, makers: List<(Random) -> SchneaggoPlayer>, clocks: List<SchneaggoClock>): SchneaggoPlayed {
    val players = List(seatCount) { makers[if (it in firsts) 0 else 1](Random(seed * 31 + it)) }
    var state = SchneaggoLearning.deal(Random(seed * 7919), seatCount)
    while (!SchneaggoLearning.isOver(state)) {
        val seat = state.seat
        val before = System.nanoTime()
        val move = players[seat](state)
        clocks[if (seat in firsts) 0 else 1].run { nanos.add(System.nanoTime() - before); moves.increment() }
        state = SchneaggoLearning.play(state, move)
    }
    val winner = state.table.round.winner ?: return SchneaggoPlayed(0.0, 0.0, state.table.moveCount, isFinished = false)
    val share = if (winner in firsts) 1.0 / firsts.size else -1.0 / (seatCount - firsts.size)
    return SchneaggoPlayed(share, share * state.table.round.pointsOfWinner(), state.table.moveCount, isFinished = true)
}

private fun List<Double>.shown(factor: Double, format: String): String {
    val mean = average()
    return format.format(mean * factor, 2.58 * factor * sqrt(sumOf { (it - mean) * (it - mean) }) / size)
}

fun main(args: Array<String>) {
    Locale.setDefault(Locale.ROOT)
    val (names, seconds, from) = args
    val makers = names.split(",").map { requireNotNull(PLAYERS[it]) { "No bot $it, there are ${PLAYERS.keys}" } }
    val clocks = List(2) { SchneaggoClock() }
    println("$names, ± margin of error (99%). Wins: 100% means one of the first kind wins one average share more often than one of the second")
    for (seatCount in SEAT_COUNTS) {
        val end = System.nanoTime() + (seconds.toDouble() * 1e9 / SEAT_COUNTS.size).toLong()
        val pairs = mutableListOf<List<SchneaggoPlayed>>()
        while (System.nanoTime() < end) {
            pairs += (from.toInt() + pairs.size until from.toInt() + pairs.size + BLOCK).toList().parallelStream().map { seed ->
                val firsts = (0 until seatCount).shuffled(Random(seed)).take(seatCount / 2).toSet()
                val others = (0 until seatCount).toSet() - firsts
                listOf(play(seed, seatCount, firsts, makers, clocks), play(seed, seatCount, others, makers, clocks))
            }.toList()
        }
        println(
            "  %2d players: wins %s, points a round %s  (%d deals, %.0f moves a round, %d rounds without a winner)".format(
                seatCount,
                pairs.map { pair -> pair.map { it.wins }.average() }.shown(100.0 * seatCount, "%+6.1f%% ±%.1f"),
                pairs.map { pair -> pair.map { it.points }.average() }.shown(1.0, "%+6.1f ±%.1f"),
                pairs.size, pairs.flatten().map { it.moves }.average(), pairs.flatten().count { !it.isFinished },
            ),
        )
    }
    names.split(",").zip(clocks).forEach { (name, clock) -> println("  %-8s %.3f ms per move".format(name, clock.nanos.sum() / 1e6 / clock.moves.sum())) }
}

private val SEAT_COUNTS = System.getProperty("seats")?.split(",")?.map(String::toInt) ?: listOf(2, 3, 4, 6, 10)
private const val BLOCK = 100
