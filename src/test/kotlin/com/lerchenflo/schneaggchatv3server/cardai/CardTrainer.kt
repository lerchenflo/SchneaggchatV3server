package com.lerchenflo.schneaggchatv3server.cardai

import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNet
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardNetShape
import com.lerchenflo.schneaggchatv3server.games.live.cards.CardPosition
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.random.Random
import kotlin.random.asJavaRandom

/** What the training needs to know about a card game: [S] a round at one moment (never changes), [M] a move. A new game (Tarock) only needs one of these. */
interface LearnableGame<S, M> {
    /** For every kind of decision, like naming the trump and playing a card, one net. */
    val shapes: List<CardNetShape>

    /** The decisions with a net of the size that is asked for, all others keep their small one. */
    val bigKinds: Set<Int>

    val mostSeats: Int get() = 5

    /** How often it tries out something else, for each kind of decision, against 1 for playing a card. Less where many choices follow each other. */
    fun curiosity(kind: Int): Double = 1.0

    fun deal(random: Random): S
    fun isOver(state: S): Boolean
    fun kindOf(state: S): Int
    fun seat(state: S): Int
    fun moves(state: S): List<M>
    fun play(state: S, move: M): S

    /**
     * What the last move brought every seat, as far as a decision of [kind] is to blame for it. Usual results lie between
     * -1 and 1. Partners share it and it doesn't have to add up to 0, so every game decides what is worth how much.
     */
    fun gains(state: S, kind: Int): FloatArray

    /** How much 1 of the gains of [kind] is, so the guesses of one net can be used for the lessons of another. [end]: the finished round. */
    fun worth(end: S, kind: Int, seat: Int): Float = 1f

    /** Only with what the player on the move may know. One position for every move. */
    fun look(state: S, moves: List<M>): List<CardPosition>

    /** Plays by rules of thumb. A new net starts with what they bring, so it doesn't have to find out everything by chance. */
    fun byRules(state: S, random: Random): M

    /** [done]: how much of the training is over, 0 to 1. Always 1 for a net that learns on, it needs no help for beginners. */
    fun prepare(done: Double) {}

    /** Other ways to play. Who only knows itself as a partner doesn't get along with anybody else. */
    val strangers: List<(S, Random) -> M>
}

/** Plays with trained nets: no trying out, one look at every possible move. One for each thread. */
class CardAgent<S, M>(private val game: LearnableGame<S, M>, nets: List<CardNet>) {
    val workers = nets.map(::LearningWorker)

    fun choose(state: S): M {
        val moves = game.moves(state)
        return if (moves.size == 1) moves.single() else moves[best(state, game.look(state, moves))]
    }

    fun best(state: S, positions: List<CardPosition>): Int = guess(state, positions).let { guesses -> guesses.indices.maxBy(guesses::get) }

    fun guess(state: S, positions: List<CardPosition>): FloatArray = workers[game.kindOf(state)].guessAll(positions)
}

/**
 * Learns by playing against itself, from two things:
 * - every move that was made: what the round brought its seat from there to the end,
 * - at some moments every possible move is played to the end once. All with the same cards, so luck doesn't hide which one was better.
 */
class CardTrainer<S, M>(
    private val game: LearnableGame<S, M>,
    private val threads: Int,
    val nets: List<CardNet>,
    /** In how many of the rounds every move of one moment is tried. Exact, but as slow as several rounds. */
    private val triesPerRound: Double,
    /** 1: a move learns from the end of the round. Less: also from what the same player expected at its next move, which has less luck in it. */
    val trustInEnd: Float,
    /** How many lessons change the net at once. */
    private val batch: Int,
    /** Part of the time it does nothing, so the computer stays cool. */
    private val rest: Double = 0.0,
) {
    private val teachers = nets.map(::CardNetTeacher)
    private val agents = List(threads) { CardAgent(game, nets) }

    /** How it played at some moments before: good players with other habits, the last ones stronger. */
    private val earlierNets = List(MEMORIES) { nets.map { newCardNet(it.shape, Random(0)) } }
    private val earlierAgents = List(threads) { earlierNets.map { CardAgent(game, it) } }
    private var memories = 0

    private fun rememberNow() {
        // At first all of them, then always the oldest one
        val forgotten = if (memories == 0) earlierNets else listOf(earlierNets[memories % MEMORIES])
        forgotten.forEach { earlier -> nets.forEachIndexed { index, net -> net.weights.forEachIndexed { layer, rows -> rows.forEachIndexed { row, own -> own.copyInto(earlier[index].weights[layer][row]) } } } }
        memories++
    }

    /** Moves of the same moment with what they brought. */
    private class Lesson(val kind: Int, val positions: List<CardPosition>, val results: FloatArray)

    class Progress(val rounds: Int, val missed: Double, val lessons: Int)

    fun train(minutes: Double, firstRate: Double, isNew: Boolean, report: (Progress) -> Unit) {
        val pool = Executors.newFixedThreadPool(threads)
        val start = System.nanoTime()
        val seed = Random.nextLong()
        var rounds = 0
        var lessonCount = 0
        var nextMemory = 0.0
        fun <T> all(jobs: List<() -> T>): List<T> = pool.invokeAll(jobs.map { job -> Callable { job() } }).map { it.get() }
        try {
            while (true) {
                val done = (System.nanoTime() - start) / 6e10 / minutes
                if (done >= 1) break
                val roundStart = System.nanoTime()
                if (done >= nextMemory) {
                    rememberNow()
                    nextMemory += 0.1
                }
                val curiosity = 0.08 * (1 - done) + 0.01
                val byRules = if (isNew) 1 - done / RULES_UNTIL else 0.0
                game.prepare(if (isNew) done else 1.0)
                val rate = (firstRate * (0.02 + 0.98 * (1 + cos(PI * done)) / 2)).toFloat()
                val lessons = all(agents.mapIndexed { index, agent -> { play(agent, earlierAgents[index], Random(seed + rounds.toLong() * 64 + index), ROUNDS_AT_ONCE / threads, curiosity, byRules) } }).flatten()
                rounds += ROUNDS_AT_ONCE
                lessonCount += lessons.count { it.positions.size > 1 }
                var missed = 0.0
                nets.indices.forEach { kind ->
                    lessons.filter { it.kind == kind }.shuffled(Random(rounds)).chunked(batch).filter { it.size > batch / 2 }.forEach { batch ->
                        val part = (batch.size + threads - 1) / threads
                        missed += all(batch.chunked(part).mapIndexed { index, own -> { own.sumOf { learn(agents[index].workers[kind], it) } } }).sum()
                        all(teachers[kind].step(agents.map { it.workers[kind] }, batch.size, rate))
                    }
                }
                report(Progress(rounds, missed / lessons.size, lessonCount))
                if (rest > 0) Thread.sleep(((System.nanoTime() - roundStart) / 1e6 * rest / (1 - rest)).toLong())
            }
        } finally {
            pool.shutdown()
        }
    }

    /** Returns how wrong the guesses were. */
    private fun learn(worker: LearningWorker, lesson: Lesson): Double {
        val misses = worker.guessAll(lesson.positions)
        for (i in misses.indices) misses[i] -= lesson.results[i]
        val common = misses.average().toFloat()
        var missed = 0.0
        lesson.positions.forEachIndexed { index, position ->
            val own = misses[index] - common
            if (lesson.positions.size > 1) worker.guess(position)
            // Never cut a miss here: then it would learn what mostly happens, not what it brings on average
            worker.learn(position, own + common)
            missed += misses[index] * misses[index] / misses.size
        }
        return missed
    }

    /** Who decides on every seat: mostly the agent itself, at times strangers on some seats, or everybody makes mistakes. */
    private inner class Players(private val agent: CardAgent<S, M>, earlier: List<CardAgent<S, M>>, private val random: Random) {
        private val hasStrangers = random.nextInt(10) < STRANGERS_IN_TEN
        private val strangeSeats = random.nextInt(1, 1 shl game.mostSeats)
        /** Everyone is somebody else, so no two tables are alike. */
        private val strangers: List<(S, Random) -> M> =
            if (hasStrangers) List(game.mostSeats) { if (random.nextBoolean()) human(earlier.random(random), MISJUDGED.random(random)) else game.strangers.random(random) } else emptyList()
        private val mistakes = if (random.nextInt(10) == 0) 0.25 else 0.0

        /** Plays well, but is wrong about every move by some points, like people are. */
        private fun human(earlier: CardAgent<S, M>, misjudged: Double): (S, Random) -> M = { state, random ->
            val moves = game.moves(state)
            if (moves.size == 1) moves.single() else {
                val guesses = earlier.guess(state, game.look(state, moves))
                moves[guesses.indices.maxBy { guesses[it] + random.asJavaRandom().nextGaussian() * misjudged }]
            }
        }

        fun isAgent(state: S) = !hasStrangers || strangeSeats shr game.seat(state) and 1 == 0

        fun choose(state: S): M = when {
            !isAgent(state) -> strangers[game.seat(state)](state, random)
            mistakes > 0 && random.nextDouble() < mistakes -> game.moves(state).random(random)
            else -> agent.choose(state)
        }
    }

    private inner class Moment(val number: Int, val state: S, val moves: List<M>, val positions: List<CardPosition>, val chosen: Int, val aheadBefore: Float, val expected: Float, val isUsual: Boolean) {
        val kind = game.kindOf(state)
    }

    private fun play(agent: CardAgent<S, M>, earlier: List<CardAgent<S, M>>, random: Random, rounds: Int, curiosity: Double, byRules: Double): List<Lesson> = buildList {
        repeat(rounds) {
            val moments = mutableListOf<Moment>()
            val players = Players(agent, earlier, random)
            val isByRules = random.nextDouble() < byRules
            var state = game.deal(random)
            // For every kind of decision and every seat
            val ahead = List(nets.size) { FloatArray(game.mostSeats) }
            var number = 0
            while (!game.isOver(state)) {
                number++
                val moves = game.moves(state)
                val move = if (moves.size == 1) moves.single() else if (!players.isAgent(state)) players.choose(state) else {
                    val positions = game.look(state, moves)
                    val guesses = agent.guess(state, positions)
                    val best = guesses.indices.maxBy(guesses::get)
                    // What it would do itself
                    val usual = if (isByRules) moves.indexOf(game.byRules(state, random)) else best
                    val index = if (random.nextDouble() < curiosity * game.curiosity(game.kindOf(state))) random.nextInt(moves.size) else usual
                    moments += Moment(number, state, moves, positions, index, ahead[game.kindOf(state)][game.seat(state)], guesses[usual], index == usual)
                    moves[index]
                }
                state = game.play(state, move)
                ahead.forEachIndexed { kind, own -> game.gains(state, kind).forEachIndexed { seat, gained -> own[seat] += gained } }
            }
            val tryouts = moments.filter { !it.isUsual }
            moments.groupBy { game.seat(it.state) }.forEach { (seat, own) ->
                fun gainedFrom(moment: Moment) = ahead[moment.kind][seat] - moment.aheadBefore
                var next: Moment? = null
                // What the next moment brought less than expected by luck, in what its own kind counts
                var luck = 0f
                own.asReversed().forEach { moment ->
                    val later = next
                    val result = gainedFrom(moment) - if (later == null) 0f else luck * game.worth(state, later.kind, seat) / game.worth(state, moment.kind, seat)
                    // Somebody else tried out something in between, so it says nothing about good players
                    val isDisturbed = tryouts.any { it.number > moment.number && it.number < (later?.number ?: Int.MAX_VALUE) && game.seat(it.state) != seat }
                    if (!isDisturbed) add(Lesson(moment.kind, listOf(moment.positions[moment.chosen]), floatArrayOf(result.coerceIn(-MOST_RESULT, MOST_RESULT))))
                    val trust = if (isDisturbed || !moment.isUsual) 0f else trustInEnd
                    luck = gainedFrom(moment) - (trust * result + (1 - trust) * moment.expected)
                    next = moment
                }
            }
            if (moments.isNotEmpty() && random.nextDouble() < triesPerRound) {
                val moment = moments.random(random)
                val tried = moment.moves.indices.shuffled(random).take(MOST_TRIED)
                add(
                    Lesson(
                        kind = game.kindOf(moment.state),
                        positions = tried.map(moment.positions::get),
                        results = FloatArray(tried.size) { playToEnd(players, game.play(moment.state, moment.moves[tried[it]]), game.kindOf(moment.state), game.seat(moment.state)) },
                    ),
                )
            }
        }
    }

    private fun playToEnd(players: Players, start: S, kind: Int, seat: Int): Float {
        var state = start
        var ahead = game.gains(state, kind)[seat]
        while (!game.isOver(state)) {
            state = game.play(state, players.choose(state))
            ahead += game.gains(state, kind)[seat]
        }
        return ahead
    }

    private companion object {
        const val ROUNDS_AT_ONCE = 2048
        const val MOST_TRIED = 9
        /** Until then a new net plays by rules in fewer and fewer rounds. */
        const val RULES_UNTIL = 0.2
        /** Results beyond that are so rare that they would only disturb. */
        const val MOST_RESULT = 15f
        const val MEMORIES = 3
        const val STRANGERS_IN_TEN = 6
        /** How wrong it usually is, in what [LearnableGame.gains] counts. */
        val MISJUDGED = listOf(0.0, 0.04, 0.08, 0.15)
    }
}

fun loadNets(game: LearnableGame<*, *>, file: File): List<CardNet> = CardNet.loadAll(file.inputStream(), game.shapes)
