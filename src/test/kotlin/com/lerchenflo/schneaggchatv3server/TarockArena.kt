package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.cardai.TarockLearning
import com.lerchenflo.schneaggchatv3server.cardai.loadNets
import com.lerchenflo.schneaggchatv3server.cardai.trainedTarockPlayer
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TAROCK_SEATS
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockAgent
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockBotLevel
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockBrain
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockContract
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockDecision
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockMove
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockNetKind
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockPhase
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockResult
import com.lerchenflo.schneaggchatv3server.games.live.tarock.TarockRound
import com.lerchenflo.schneaggchatv3server.games.live.tarock.resultOf
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.LongAdder
import kotlin.math.sqrt
import kotlin.random.Random

/*
 * A tournament of Tarock computer players, only by hand:
 *   ./gradlew tarockArena -Pbots=AI,TODAY [-Pgame=ALL or a contract] [-Pseconds=60] [-Pfrom=1] [-Pnets=file] [-Pnets2=file]
 * The same cards are played once from every seat, so neither they nor the seats decide. First one of a kind sits among three
 * of the other, then the other way round, then two and two. Points per round for everyone of the first kind; whoever plays
 * exactly like the others gets 0.
 */

/** Makes one move of the round; more than one small choice when it takes several. */
private typealias TarockPlayer = (TarockRound) -> TarockRound

private fun byDecisions(choose: (TarockDecision) -> TarockMove): TarockPlayer = { round ->
    var decision = TarockDecision(round)
    while (decision.round === round) decision = decision.after(choose(decision))
    decision.round
}

private fun today(random: Random): TarockPlayer {
    val brain = TarockBrain(random)
    return { round ->
        checkNotNull(
            when (round.phase) {
                TarockPhase.BIDDING -> brain.chooseBid(round)?.let(round::bid) ?: round.pass()
                TarockPhase.CALLING_KING -> round.call(brain.chooseCalled(round))
                TarockPhase.CHOOSING_TALON -> brain.chooseHalf(round)?.let(round::chooseHalf) ?: round.giveUp()
                TarockPhase.LAYING_AWAY -> round.layAway(brain.chooseAway(round))
                TarockPhase.ANNOUNCING -> brain.chooseAnnouncement(round).let { (bonuses, doubles) -> round.announce(bonuses, doubles) }
                else -> round.play(brain.chooseCard(round))
            },
        )
    }
}

private val nets by lazy { loadNets(TarockLearning, File(System.getProperty("nets"))) }
private val otherNets by lazy { loadNets(TarockLearning, File(System.getProperty("nets2"))) }

private val PLAYERS: Map<String, (Random) -> TarockPlayer> = mapOf(
    "AI" to { _ -> byDecisions(trainedTarockPlayer(nets)) },
    "AI2" to { _ -> byDecisions(trainedTarockPlayer(otherNets)) },
    "TODAY" to ::today,
    "RULES" to { random -> byDecisions { TarockLearning.byRules(it, random) } },
    "RANDOM" to { random -> byDecisions { TarockLearning.strangers.first()(it, random) } },
)

/** The player of the server with a level, or with any number for how much it misjudges, like N0.2. */
private fun ofServer(name: String): ((Random) -> TarockPlayer)? {
    val misjudged = TarockBotLevel.entries.find { it.name == name }?.misjudged ?: name.removePrefix("N").toDoubleOrNull() ?: return null
    return { random -> TarockAgent(misjudged, random)::play }
}

/** The nets for some kinds of decisions, rules of thumb for all others: shows which net is good. */
private fun partly(name: String): ((Random) -> TarockPlayer)? {
    if (!name.startsWith("AI-")) return null
    val kinds = name.split("-").drop(1).map(TarockNetKind::valueOf)
    return { random ->
        val trained = trainedTarockPlayer(nets)
        byDecisions { if (TarockNetKind.of(it.round) in kinds) trained(it) else TarockLearning.byRules(it, random) }
    }
}

/** What the declarer's kind and contract brought. */
private class Played(val points: Double, val declarers: List<Triple<Boolean, TarockContract, TarockResult>>)

private class Clock { val nanos = LongAdder(); val moves = LongAdder() }

private fun playAll(start: TarockRound, seed: Int, makers: List<(Random) -> TarockPlayer>, isFirst: (Int, Int) -> Boolean, clocks: List<Clock>): Played {
    val rounds = (0 until TAROCK_SEATS).map { turn ->
        val firsts = (0 until TAROCK_SEATS).filter { isFirst(it, turn) }
        val players = (0 until TAROCK_SEATS).map { makers[if (it in firsts) 0 else 1](Random(seed * 31 + it)) }
        var round = start
        while (!round.isOver) {
            val seat = round.currentSeat
            val before = System.nanoTime()
            round = players[seat](round)
            clocks[if (seat in firsts) 0 else 1].run { nanos.add(System.nanoTime() - before); moves.increment() }
        }
        val result = resultOf(round)
        firsts.sumOf { result.changes[it] }.toDouble() / firsts.size to Triple(round.declarer in firsts, result.contract, result)
    }
    return Played(rounds.map { it.first }.average(), rounds.map { it.second })
}

fun main(args: Array<String>) {
    Locale.setDefault(Locale.ROOT)
    val (names, game, seconds, from) = args
    val makers = names.split(",").map { requireNotNull(PLAYERS[it] ?: partly(it) ?: ofServer(it)) { "No bot $it, there are ${PLAYERS.keys} and those that only use the nets for some decisions, like AI-PLAY-BID" } }
    val (first, second) = names.split(",")
    val clocks = List(2) { Clock() }
    val tables = listOf<Pair<String, (Int, Int) -> Boolean>>(
        "one $first, three $second" to { seat, turn -> seat == turn },
        "three $first, one $second" to { seat, turn -> seat != turn },
        "two and two" to { seat, turn -> (seat - turn).mod(TAROCK_SEATS) < 2 },
    )
    println("$game: points per round for each $first, ± margin of error (99%)")
    for ((table, isFirst) in tables) {
        val end = System.nanoTime() + (seconds.toDouble() * 1e9 / tables.size).toLong()
        val played = mutableListOf<Played>()
        while (System.nanoTime() < end) {
            played += (from.toInt() + played.size until from.toInt() + played.size + BLOCK).toList().parallelStream().map { seed ->
                val start = Random(seed * 7919).let { if (game == "ALL") TarockRound.deal(it, forehand = seed % TAROCK_SEATS) else TarockLearning.withGame(TarockContract.valueOf(game), it) }
                playAll(start, seed, makers, isFirst, clocks)
            }.toList()
        }
        val mean = played.map { it.points }.average()
        val margin = 2.58 * sqrt(played.sumOf { (it.points - mean) * (it.points - mean) }) / played.size
        println("  %-28s %+7.2f ±%.2f  (%d deals)".format(table, mean, margin, played.size))
        if (table != tables.last().first) continue
        println("  Who plays what (share of the rounds, won, points of the declarer):")
        val all = played.flatMap { it.declarers }
        TarockContract.entries.forEach { contract ->
            val (own, others) = all.filter { it.second == contract }.partition { it.first }
            if (own.size + others.size < all.size / 1000) return@forEach
            fun show(games: List<Triple<Boolean, TarockContract, TarockResult>>) =
                if (games.isEmpty()) "     -              " else "%5.1f%% won %3.0f%% %+6.1f".format(games.size * 100.0 / all.size, games.count { it.third.isWon } * 100.0 / games.size, games.map { it.third.changes[it.third.declarerSeats.first()] }.average())
            println("    %-16s %s: %s   %s: %s".format(contract, first, show(own), second, show(others)))
        }
    }
    names.split(",").zip(clocks).forEach { (name, clock) -> println("  %-8s %.2f ms per move".format(name, clock.nanos.sum() / 1e6 / clock.moves.sum())) }
}

private const val BLOCK = 100
