package com.lerchenflo.schneaggchatv3server.games.live.categories

import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.engine.ranked
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

data class CategoriesSetup(val rounds: Int, val writeMillis: Long, val hasRareLetters: Boolean, val stopsEarly: Boolean)

/**
 * Stadt-Land-Fluss: everybody chooses the categories, then writes a word with the letter of the round for each of them.
 * The others vote on words that only one player has.
 *
 * What the players write is only ever in memory and must not get into a log.
 */
class CategoriesMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val setup: CategoriesSetup,
    random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Player(val id: ObjectId) {
        val hex: String = id.toHexString()
        val presence = Presence()
        var points = 0
        var gained = 0
        var uniqueWords = 0

        // Of this round
        var answers = emptyMap<String, String>()
        var votes = emptyMap<String, Boolean>()

        /** With writing or with voting. */
        var isDone = false

        fun clearRound() {
            answers = emptyMap()
            votes = emptyMap()
            isDone = false
        }
    }

    private class Word(val id: String, val answer: WrittenAnswer<Player>)

    private val players = playerIds.map(::Player)
    private val letters: List<Char> = ('A'..'Z').filter { setup.hasRareLetters || it !in RARE_LETTERS }.shuffled(random)
    private val categories = CategoryList(rememberedCategories())
    private var phase = CategoriesPhase.PICK
    private var round = 0
    private var startsAt = 0L
    private var endsAt = 0L
    private var isHurrying = false

    /** The others vote on them. Empty before the vote. */
    private var words = emptyList<Word>()
    private var lastReveal: CategoriesFrame.Reveal? = null

    private val letter: Char get() = letters[round - 1]

    override val tickMillis = 100L

    override fun start() {
        enter(CategoriesPhase.PICK, leadMillis = 0, PICK_MS)
        context.broadcast(CategoriesFrame.PickStart(setup.rounds, startsAt, endsAt, players.map { it.hex }, categories.all))
    }

    private fun rememberedCategories(): List<CategoriesFrame.Category>? =
        (context.keptForNextMatch as? List<*>)?.filterIsInstance<CategoriesFrame.Category>()

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val fields = FrameFields(payload)
        val type = fields.string("t")
        // The host may also watch
        when (type) {
            "start" -> return startEarly(userId)
            "next" -> return next(userId, fields.int("round"))
        }
        val player = playerOf(userId) ?: return context.refuseSpectator(userId)
        when (type) {
            "addCategory" -> changeCategories(player) { addCategory(fields) }
            "removeCategory" -> changeCategories(player) { categories.remove(fields.string("id")) }
            "answers" -> answer(player, fields.int("round"), answersIn(fields), fields.boolean("isDone"))
            "votes" -> vote(player, fields.int("round"), fields.booleans("votes", maxSize = players.size * CategoryList.MOST), fields.boolean("isDone"))
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun changeCategories(player: Player, change: () -> String?) {
        if (!isOpen(CategoriesPhase.PICK)) return context.refuseNow(player.id)
        val refusal = change()
        if (refusal != null) return context.sendError(player.id, refusal, "The categories can't be changed like this")
        context.keptForNextMatch = categories.all
        context.broadcast(CategoriesFrame.Categories(categories.all))
    }

    private fun addCategory(fields: FrameFields): String? {
        if (fields.has("preset") == fields.has("text")) fields.bad("A category has either preset or text")
        return if (fields.has("preset")) categories.add(fields.enum<CategoryPreset>("preset")) else categories.addOwn(fields.optionalLine("text", MAX_SENT_TEXT))
    }

    /** Cleaned up, without the empty ones. */
    private fun answersIn(fields: FrameFields): Map<String, String> {
        val sent = fields.texts("answers", maxSize = CategoryList.MOST)
        val lines = FrameFields(fields.obj("answers"))
        return sent.keys.associateWith { lines.optionalLine(it, MAX_SENT_TEXT) }
    }

    private fun answer(player: Player, number: Int, answers: Map<String, String>, isDone: Boolean) {
        if (!isRunning(player, CategoriesPhase.WRITE, number)) return
        val isAllowed = categories.all.map { it.id }.containsAll(answers.keys) && answers.values.all { it.length <= MAX_ANSWER }
        if (!isAllowed) return context.sendError(player.id, BAD_ANSWER, "Only the categories of this match, at most $MAX_ANSWER characters each")
        player.answers = answers.filterValues { it.isNotEmpty() }
        if (player.isDone != isDone) {
            player.isDone = isDone
            context.broadcast(CategoriesFrame.Done(round, player.hex, isDone))
        }
        if (isDone && player.answers.size == categories.all.size) hurryOthers(player)
    }

    private fun hurryOthers(first: Player) {
        if (!setup.stopsEarly || isHurrying) return
        isHurrying = true
        endsAt = minOf(endsAt, now() + HURRY_MS)
        context.broadcast(CategoriesFrame.Hurry(round, first.hex, endsAt))
    }

    private fun vote(player: Player, number: Int, votes: Map<String, Boolean>, isDone: Boolean) {
        if (!isRunning(player, CategoriesPhase.VOTE, number)) return
        if (!wordsFor(player).map { it.id }.containsAll(votes.keys)) return context.sendError(player.id, BAD_VOTE, "Only on the words of the others")
        player.votes = votes
        if (player.isDone == isDone) return
        player.isDone = isDone
        context.broadcast(CategoriesFrame.Voted(round, player.hex, isDone))
    }

    private fun wordsFor(voter: Player): List<Word> = words.filter { it.answer.author !== voter }

    private fun startEarly(userId: ObjectId) = when {
        !context.isHost(userId) -> context.refuseNotHost(userId)
        phase != CategoriesPhase.PICK -> context.refuseNow(userId)
        else -> startWriting()
    }

    private fun next(userId: ObjectId, number: Int) = when {
        !context.isHost(userId) -> context.refuseNotHost(userId)
        number != round -> context.refuseRound(userId)
        phase != CategoriesPhase.REVEAL -> context.refuseNow(userId)
        else -> startWriting()
    }

    /** Else the player gets an error. */
    private fun isRunning(player: Player, wanted: CategoriesPhase, number: Int): Boolean {
        val isRightRound = number == round
        val isRunning = isRightRound && isOpen(wanted)
        if (!isRightRound) context.refuseRound(player.id) else if (!isRunning) context.refuseNow(player.id)
        return isRunning
    }

    private fun isOpen(wanted: CategoriesPhase): Boolean = phase == wanted && now() in startsAt..endsAt + LATE_MS

    private fun LiveGameContext.refuseNotHost(userId: ObjectId) = sendError(userId, ErrorCode.NOT_HOST.name, "Only the host can do that")

    private fun LiveGameContext.refuseNow(userId: ObjectId) = sendError(userId, ErrorCode.WRONG_PHASE.name, "Not now")

    private fun LiveGameContext.refuseRound(userId: ObjectId) = sendError(userId, WRONG_ROUND, "Another round is running")

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        playerOf(userId)?.presence?.lost(now())
    }

    override fun onLeave(userId: ObjectId) {
        playerOf(userId)?.presence?.left(now())
    }

    override fun onArrive(userId: ObjectId) {
        val player = playerOf(userId)
        player?.presence?.back()
        context.send(userId, snapshotFor(player))
    }

    // ── Phases ──

    override fun tick(nowMillis: Long) {
        val isTimeUp = nowMillis > endsAt + LATE_MS
        when (phase) {
            CategoriesPhase.PICK -> if (isTimeUp) startWriting()
            CategoriesPhase.WRITE -> if (isTimeUp || haveAll { it.isDone }) endWriting()
            CategoriesPhase.VOTE -> if (isTimeUp || haveAll { it.isDone || wordsFor(it).isEmpty() }) reveal()
            CategoriesPhase.REVEAL -> if (nowMillis >= (lastReveal?.nextAt ?: Long.MAX_VALUE)) startWriting()
        }
    }

    /** With nobody there the time runs until its end. */
    private fun haveAll(isReady: (Player) -> Boolean): Boolean {
        val awaited = players.filter { it.presence.isAwaited(now()) }
        return awaited.isNotEmpty() && awaited.all(isReady)
    }

    private fun enter(next: CategoriesPhase, leadMillis: Long, millis: Long) {
        phase = next
        startsAt = now() + leadMillis
        endsAt = startsAt + millis
    }

    private fun startWriting() {
        round++
        isHurrying = false
        words = emptyList()
        players.forEach { it.clearRound() }
        enter(CategoriesPhase.WRITE, LEAD_MS, setup.writeMillis)
        context.broadcast(CategoriesFrame.WriteStart(round, setup.rounds, letter.toString(), startsAt, endsAt, categories.all))
    }

    private fun writtenAnswers(): List<WrittenAnswer<Player>> =
        categories.all.flatMap { category -> players.map { WrittenAnswer(category.id, it, it.answers[category.id].orEmpty()) } }

    private fun endWriting() {
        players.forEach { it.isDone = false }
        words = wordsOfOne(writtenAnswers(), letter).mapIndexed { index, answer -> Word("w${index + 1}", answer) }
        if (words.isEmpty()) return reveal()
        enter(CategoriesPhase.VOTE, leadMillis = 0, minOf(VOTE_BASE_MS + words.size * VOTE_WORD_MS, VOTE_MOST_MS))
        context.broadcast(CategoriesFrame.VoteStart(round, startsAt, endsAt, wordFrames()))
    }

    private fun reveal() {
        phase = CategoriesPhase.REVEAL
        val voters = players.filterNot { it.presence.hasLeft }
        val votes = words.associate { word -> word.answer to voters.mapNotNull { it.votes[word.id] } }
        val refused = votes.filterValues { all -> all.count { !it } > all.count { it } }.keys
        val rated = rate(writtenAnswers(), letter, refused)
        players.forEach { player ->
            val own = rated.filter { it.answer.author === player }
            player.gained = own.sumOf { it.state.points }
            player.points += player.gained
            player.uniqueWords += own.count { it.state == AnswerState.UNIQUE || it.state == AnswerState.ONLY }
        }
        val answers = rated.map { (answer, state) ->
            val onThis = votes[answer].orEmpty()
            CategoriesFrame.Answer(answer.categoryId, answer.author.hex, answer.text, state, state.points, yes = onThis.count { it }, no = onThis.count { !it })
        }
        val isLast = round == setup.rounds
        val reveal = CategoriesFrame.Reveal(round, letter.toString(), answers, scores(), nextAt = if (isLast) null else now() + REVEAL_MS)
        lastReveal = reveal
        context.broadcast(reveal)
        if (isLast) finish()
    }

    private fun finish() {
        val standings = players.ranked(compareByDescending { it.points }) { player, place -> CategoriesFrame.Standing(player.hex, place, player.points, player.uniqueWords) }
        val winners = standings.filter { it.place == 1 && it.points > 0 }.map { it.userId }
        context.finish(CategoriesFrame.MatchEnd(winners, standings), winners)
    }

    // ── Frames ──

    private fun playerOf(userId: ObjectId): Player? = players.find { it.id == userId }

    /** [player] is null for spectators. */
    private fun snapshotFor(player: Player?) = CategoriesFrame.Snapshot(
        phase = phase,
        round = round,
        rounds = setup.rounds,
        letter = if (round == 0) null else letter.toString(),
        startsAt = startsAt,
        endsAt = endsAt,
        players = players.map { it.hex },
        categories = categories.all,
        doneIds = players.filter { it.isDone }.map { it.hex },
        myAnswers = player?.answers.orEmpty(),
        words = wordFrames(),
        myVotes = player?.votes.orEmpty(),
        lastReveal = lastReveal,
        scores = scores(),
    )

    private fun wordFrames(): List<CategoriesFrame.Word> =
        words.map { CategoriesFrame.Word(it.id, it.answer.categoryId, it.answer.text, it.answer.author.hex) }

    private fun scores(): List<CategoriesFrame.Score> = players.map { CategoriesFrame.Score(it.hex, it.points, it.gained) }

    companion object {
        const val PICK_MS = 90_000L
        const val LEAD_MS = 3_000L
        const val HURRY_MS = 10_000L
        const val VOTE_BASE_MS = 20_000L
        const val VOTE_WORD_MS = 3_000L
        const val VOTE_MOST_MS = 90_000L
        const val REVEAL_MS = 15_000L

        /** What was sent in the last moment still has to arrive. */
        const val LATE_MS = 300L
        const val MAX_ANSWER = 40

        /** Longer ones are not even cleaned up. */
        private const val MAX_SENT_TEXT = 200
        private const val RARE_LETTERS = "QXY"

        const val WRONG_ROUND = "WRONG_ROUND"
        const val BAD_ANSWER = "BAD_ANSWER"
        const val BAD_VOTE = "BAD_VOTE"
    }
}
