package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.cardai.steigernFirstRound
import com.lerchenflo.schneaggchatv3server.cardai.trainedJassBot
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassBot
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassBotLevel
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassBrain
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassCall
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassCard
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassHabit
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassRound
import com.lerchenflo.schneaggchatv3server.games.live.jass.JassTactics
import com.lerchenflo.schneaggchatv3server.games.live.jass.dealSteigernRound
import com.lerchenflo.schneaggchatv3server.games.live.jass.steigernTeams
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.LongAdder
import kotlin.math.sqrt
import kotlin.random.Random

/*
 * A tournament of computer players, only by hand:
 *   ./gradlew jassArena -Pbots=EASY,MEDIUM,RULES -Pgame=ALL -Pprecision=1 [-Pagainst=RULES] [-Pfrom=1]
 * Every bot plays every other one (or only the one of "against"), always two of a kind together. Every deal is played
 * twice with swapped sides, so the cards don't decide. Two bots play until the margin of error (99%) is as small as
 * "precision" in points per round, so small differences need many rounds and get them.
 * With -Ppartner=RULES the seats 0 and 1 are the two bots and all others are this third one: who gets along with a stranger?
 * Another "from" gives other cards: what was tuned on some deals has to hold on others.
 */

/** Anything that can play. A new kind of player only needs these two and a line in [BOTS]. It must only use what its seat knows (JassSeatView). */
interface ArenaBot {
    /** Null: push to the partner. */
    fun chooseCall(round: JassRound): JassCall?
    fun chooseCard(round: JassRound): JassCard
}

private fun level(level: JassBotLevel, habits: Set<JassHabit>): (Random) -> ArenaBot = { random ->
    val brain = JassBrain(level, random, JassTactics(habits))
    object : ArenaBot {
        override fun chooseCall(round: JassRound) = brain.chooseCall(round)
        override fun chooseCard(round: JassRound) = brain.chooseCard(round)
    }
}

/** Only decides by rules, never plays anything out in its head. */
private fun rulesOnly(habits: Set<JassHabit>): (Random) -> ArenaBot {
    val tactics = JassTactics(habits)
    val bot = object : ArenaBot {
        override fun chooseCall(round: JassRound) = if (round.possibleCalls.any { it.trump != null }) JassBot.chooseCall(round) else round.possibleCalls.first()
        override fun chooseCard(round: JassRound) = tactics.chooseCard(round)
    }
    return { bot }
}

private val ALL_HABITS = JassHabit.entries.toSet()

/** "OLD": without the habits. "RULES-LEADS_BACK": without this one, to see what it brings. */
private val BOTS: Map<String, (Random) -> ArenaBot> = buildMap {
    put("RANDOM") { random ->
        object : ArenaBot {
            override fun chooseCall(round: JassRound) = round.possibleCalls.random(random)
            override fun chooseCard(round: JassRound) = round.playableCards.random(random)
        }
    }
    put("EASY", level(JassBotLevel.EASY, emptySet()))
    put("RULES_OLD", rulesOnly(emptySet()))
    put("RULES", rulesOnly(ALL_HABITS))
    put("MEDIUM_OLD", level(JassBotLevel.MEDIUM, emptySet()))
    put("MEDIUM", level(JassBotLevel.MEDIUM, ALL_HABITS))
    put("HARD_OLD", level(JassBotLevel.HARD, emptySet()))
    put("HARD", level(JassBotLevel.HARD, ALL_HABITS))
    // Trained with ./gradlew jassTrain
    put("AI", trainedJassBot(File(System.getProperty("nets"))))
    JassHabit.entries.forEach { put("RULES-$it", rulesOnly(ALL_HABITS - it)) }
}

private fun kreuzjass(calls: List<JassCall>): (Int) -> JassRound =
    { seed -> JassRound.deal(Random(seed), previousStarter = seed % 4, isNoTrumpAllowed = true).copy(allowedCalls = calls) }

private fun steigern(seatCount: Int, partners: Set<Int>): (Int) -> JassRound =
    { seed -> dealSteigernRound(Random(seed), dealer = seed % seatCount, steigernTeams(seatCount, partners), houseSuit = null) }

private val GAMES: Map<String, (Int) -> JassRound> = mapOf(
    "ALL" to kreuzjass(JassCall.entries),
    "TRUMP" to kreuzjass(JassCall.WITH_TRUMP),
    "BOCK" to kreuzjass(listOf(JassCall.BOCK)),
    "GEISS" to kreuzjass(listOf(JassCall.GEISS)),
    "SLALOM" to kreuzjass(listOf(JassCall.SLALOM_BOCK, JassCall.SLALOM_GEISS)),
    "STEIGERN3" to steigern(3, setOf(0)),
    "STEIGERN5" to steigern(5, setOf(0, 2)),
    // One against two, or two against three, with everything the highest bidder does before
    "STEIGERN3_FIRST" to { seed -> steigernFirstRound(Random(seed), 3) },
    "STEIGERN5_FIRST" to { seed -> steigernFirstRound(Random(seed), 5) },
)

private class Player(val name: String, val create: (Random) -> ArenaBot) {
    val nanos = LongAdder()
    val rounds = LongAdder()
}

/** Points of both sides. */
private fun play(start: JassRound, seed: Int, sides: List<Player>, partner: Player?): IntArray {
    val stranger = partner?.create?.invoke(Random(seed * 31 + 7))
    // The first seat of each team
    val own = List(2) { team -> start.teams.indexOf(team) }
    val bots = sides.mapIndexed { side, player -> player.create(Random(seed * 31 + side)) }
    val points = IntArray(2)
    var round = start
    while (!round.isOver) {
        val side = round.teams[round.currentSeat]
        val isStranger = stranger != null && round.currentSeat !in own
        val bot = if (isStranger) checkNotNull(stranger) else bots[side]
        val before = System.nanoTime()
        val next = if (round.call == null) bot.chooseCall(round)?.let(round::name) ?: round.push() else round.play(bot.chooseCard(round))
        if (!isStranger) sides[side].nanos.add(System.nanoTime() - before)
        round = checkNotNull(next) { "${sides[side].name} did something that is not allowed" }
        round.scores.forEach { points[it.team] += it.points }
    }
    sides.forEach { it.rounds.increment() }
    return points
}

private const val BLOCK = 500
private const val MOST_DEALS = 1_000_000

private class Result(val ahead: Double, val margin: Double, val deals: Int) {
    val verdict get() = if (ahead > margin) "better" else if (ahead < -margin) "worse" else "no difference"
    fun reversed() = Result(-ahead, margin, deals)
}

/** How many points a round [first] is ahead of [second]. */
private fun duel(first: Player, second: Player, deal: (Int) -> JassRound, from: Int, precision: Double, partner: Player?): Result {
    var count = 0
    var sum = 0.0
    var squares = 0.0
    while (true) {
        val ahead = (from + count until from + count + BLOCK).toList().parallelStream().map { seed ->
            val start = deal(seed)
            val there = play(start, seed, listOf(first, second), partner)
            val back = play(start, seed, listOf(second, first), partner)
            (there[0] - there[1] + back[1] - back[0]) / 2.0
        }.toList()
        count += BLOCK
        sum += ahead.sum()
        squares += ahead.sumOf { it * it }
        val mean = sum / count
        val margin = 2.58 * sqrt((squares / count - mean * mean) / count)
        if (margin <= precision || count >= MOST_DEALS) return Result(mean, margin, count)
    }
}

fun main(args: Array<String>) {
    Locale.setDefault(Locale.ROOT)
    val (names, game, precision, from, against) = args
    val players = names.split(",").map { Player(it, requireNotNull(BOTS[it]) { "No bot $it, there are ${BOTS.keys}" }) }
    val deal = requireNotNull(GAMES[game]) { "No game $game, there are ${GAMES.keys}" }
    require(against.isEmpty() || players.any { it.name == against }) { "$against does not play" }

    val partner = System.getProperty("partner").ifEmpty { null }?.let { Player(it, BOTS.getValue(it)) }
    if (partner != null) println("All other seats: ${partner.name}")
    println("$game: points per round ahead, ± margin of error (99%)")
    val results = HashMap<Pair<Player, Player>, Result>()
    for ((index, first) in players.withIndex()) for (second in players.drop(index + 1)) {
        if (against.isNotEmpty() && first.name != against && second.name != against) continue
        val result = duel(first, second, deal, from.toInt(), precision.toDouble(), partner)
        results[first to second] = result
        results[second to first] = result.reversed()
        val (shown, other) = if (first.name == against) second to first else first to second
        with(checkNotNull(results[shown to other])) { println("  %-32s %+7.2f ±%.2f  %-14s than %s (%d rounds)".format(shown.name, ahead, margin, verdict, other.name, deals * 2)) }
    }
    println("Ranking, with the CPU time of one side for a whole round:")
    players.associateWith { player -> results.filterKeys { it.first == player }.values.map { it.ahead }.average() }.entries.sortedByDescending { it.value }
        .forEach { (player, ahead) -> println("  %-32s %+7.2f  %8.2f ms".format(player.name, ahead, player.nanos.sum() / 1e6 / player.rounds.sum())) }
}
