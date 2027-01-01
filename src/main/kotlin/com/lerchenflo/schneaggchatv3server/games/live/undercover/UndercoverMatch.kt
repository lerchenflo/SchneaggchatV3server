package com.lerchenflo.schneaggchatv3server.games.live.undercover

import com.lerchenflo.schneaggchatv3server.games.live.engine.LATE_INPUT_MS
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.engine.givesAway
import com.lerchenflo.schneaggchatv3server.games.live.engine.plainText
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

data class UndercoverSetup(
    val language: UndercoverLanguage,
    val undercovers: Int,
    val mrWhites: Int,
    val hasTip: Boolean,
    val clueMillis: Long,
    val voteMillis: Long,
)

/**
 * Everybody has a word, the undercovers a slightly different one and Mr. White none. Rounds of one clue
 * each and a vote, until one side has won. Win rules as in the app (games/domain/undercover).
 *
 * No error may tell anything about a secret of somebody else: a clue is only checked against the
 * player's own word.
 */
class UndercoverMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val setup: UndercoverSetup,
    random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Player(val userId: ObjectId, val role: UndercoverRole) {
        val hex: String = userId.toHexString()
        var isAlive = true
        val presence = Presence()
    }

    private val words = UndercoverWords.pick(setup.language, random)

    /** In the order of the clues. */
    private val players = deal(playerIds, random)

    private var phase = UndercoverPhase.READ_WORD
    private var phaseEndsAt = 0L
    private var step = 0
    private var round = 0

    /** Who gives a clue or guesses now. */
    private var current: Player? = null
    private var waitingForClue = emptyList<Player>()
    private val clues = mutableListOf<UndercoverFrame.Clue>()

    /** Who voted for whom in this round. */
    private val votes = LinkedHashMap<Player, Player>()
    private var lastVote: UndercoverFrame.VoteResult? = null
    private var roundsWithoutVote = 0
    private val guesses = mutableListOf<UndercoverFrame.Guess>()

    private val alive: List<Player> get() = players.filter { it.isAlive }

    override val tickMillis = 100L

    override fun start() {
        players.forEach { context.send(it.userId, secretOf(it)) }
        enter(UndercoverPhase.READ_WORD, READ_WORD_MS)
    }

    /** Mr. White never starts, they would have nothing to describe. Apart from that the order says nothing. */
    private fun deal(playerIds: List<ObjectId>, random: Random): List<Player> {
        val roles = List(setup.mrWhites) { UndercoverRole.MR_WHITE } + List(setup.undercovers) { UndercoverRole.UNDERCOVER }
        val dealt = playerIds.shuffled(random).mapIndexed { index, id -> Player(id, roles.getOrElse(index) { UndercoverRole.CIVILIAN }) }
        val starter = dealt.filter { it.role != UndercoverRole.MR_WHITE }.random(random)
        return listOf(starter) + (dealt - starter).shuffled(random)
    }

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val player = playerOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "clue" -> clue(player, fields.int("step"), fields.optionalLine("text", MAX_TEXT))
            "vote" -> vote(player, fields.int("step"), fields.id("userId"))
            "guess" -> guess(player, fields.int("step"), fields.optionalLine("text", MAX_TEXT))
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun clue(player: Player, number: Int, text: String) {
        val ownWord = wordOf(player)
        when {
            !player.isAlive -> context.sendError(player.userId, OUT, "You are out")
            !isRunning(UndercoverPhase.CLUES, number) || player !== current -> context.sendError(player.userId, NOT_YOUR_TURN, "Not your turn")
            text.isEmpty() -> context.sendError(player.userId, BAD_CLUE, "The clue is empty")
            ownWord != null && givesAway(text, ownWord) -> context.sendError(player.userId, BAD_CLUE, "The clue contains your word")
            else -> endClue(player, text)
        }
    }

    private fun vote(player: Player, number: Int, targetId: ObjectId) {
        val target = playerOf(targetId)
        when {
            !player.isAlive -> context.sendError(player.userId, OUT, "You are out")
            !isRunning(UndercoverPhase.VOTING, number) -> context.sendError(player.userId, NOT_YOUR_TURN, "This vote is not running")
            player in votes -> context.sendError(player.userId, ALREADY_VOTED, "One vote per round")
            target == null || !target.isAlive || target === player -> context.sendError(player.userId, BAD_VOTE, "You can't vote for this player")
            else -> {
                votes[player] = target
                context.broadcast(state())
            }
        }
    }

    private fun guess(player: Player, number: Int, text: String) {
        when {
            !isRunning(UndercoverPhase.MR_WHITE_GUESS, number) || player !== current -> context.sendError(player.userId, NOT_YOUR_TURN, "Not your turn")
            text.isEmpty() -> context.sendError(player.userId, BAD_CLUE, "The guess is empty")
            else -> endGuess(player, text)
        }
    }

    private fun isRunning(wanted: UndercoverPhase, number: Int): Boolean = phase == wanted && step == number

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) = changePresence(userId) { it.lost(now()) }

    override fun onLeave(userId: ObjectId) = changePresence(userId) { it.left(now()) }

    private fun changePresence(userId: ObjectId, change: (Presence) -> Unit) {
        val player = playerOf(userId) ?: return
        change(player.presence)
        context.broadcast(state())
    }

    override fun onArrive(userId: ObjectId) {
        val player = playerOf(userId)
        if (player?.presence?.goneSince != null) changePresence(userId) { it.back() }
        context.send(userId, state())
        if (player != null) context.send(userId, secretOf(player))
    }

    override fun isOut(userId: ObjectId): Boolean = playerOf(userId)?.isAlive == false

    override fun chatInsiders(): Set<ObjectId> = alive.map { it.userId }.toSet()

    // ── Phases ──

    override fun tick(nowMillis: Long) {
        val isTimeUp = nowMillis >= phaseEndsAt
        val isTooLate = nowMillis >= phaseEndsAt + LATE_INPUT_MS
        val acting = current
        val isActingGone = acting?.presence?.isGoneForGood(nowMillis) == true
        when (phase) {
            UndercoverPhase.READ_WORD -> if (isTimeUp) startRound()
            UndercoverPhase.CLUES -> if (acting != null && (isTooLate || isActingGone)) endClue(acting, text = null)
            UndercoverPhase.VOTING -> if (isTooLate || hasEverybodyVoted()) endVote()
            UndercoverPhase.VOTE_RESULT -> if (isTimeUp) afterVote()
            UndercoverPhase.MR_WHITE_GUESS -> if (acting != null && (isTooLate || isActingGone)) endGuess(acting, text = null)
        }
    }

    private fun enter(next: UndercoverPhase, millis: Long, acting: Player? = null) {
        phase = next
        phaseEndsAt = now() + millis
        current = acting
        step++
        context.broadcast(state())
    }

    /** Every round starts one player later. */
    private fun startRound() {
        if (endedByGonePlayers()) return
        round++
        votes.clear()
        val first = (round - 1) % players.size
        waitingForClue = (players.drop(first) + players.take(first)).filter { it.isAlive }
        nextClue()
    }

    private fun endClue(player: Player, text: String?) {
        clues += UndercoverFrame.Clue(round, player.hex, text)
        if (!endedByGonePlayers()) nextClue()
    }

    private fun nextClue() {
        waitingForClue = waitingForClue.filter { it.isAlive }
        val next = waitingForClue.firstOrNull() ?: return enter(UndercoverPhase.VOTING, setup.voteMillis)
        waitingForClue = waitingForClue.drop(1)
        enter(UndercoverPhase.CLUES, setup.clueMillis, acting = next)
    }

    /** With nobody connected the vote runs until its time is up. */
    private fun hasEverybodyVoted(): Boolean {
        val awaited = alive.filter { it.presence.isAwaited(now()) }
        return awaited.isNotEmpty() && awaited.all { it in votes }
    }

    private fun endVote() {
        val out = mostVoted()
        out?.isAlive = false
        lastVote = UndercoverFrame.VoteResult(round, votes.map { (voter, target) -> UndercoverFrame.Vote(voter.hex, target.hex) }, out?.hex)
        roundsWithoutVote = if (votes.isEmpty()) roundsWithoutVote + 1 else 0
        enter(UndercoverPhase.VOTE_RESULT, VOTE_RESULT_MS)
    }

    /** Null after a tie or without any vote. */
    private fun mostVoted(): Player? {
        val counts = votes.values.groupingBy { it }.eachCount()
        val most = counts.values.maxOrNull() ?: return null
        return counts.filterValues { it == most }.keys.singleOrNull()
    }

    private fun afterVote() {
        val out = players.find { it.hex == lastVote?.outUserId }
        when {
            out?.role == UndercoverRole.MR_WHITE -> enter(UndercoverPhase.MR_WHITE_GUESS, GUESS_MS, acting = out)
            roundsWithoutVote >= MAX_ROUNDS_WITHOUT_VOTE -> abort()
            else -> continueOrFinish()
        }
    }

    /**
     * Mr White wins with the word of the civilians. Capitals, accents, spaces and "ss" for "ß" don't matter. [text] is null when no guess came in time.
     * Keywords: guess, word, mr white, compare, right, win
     */
    private fun endGuess(player: Player, text: String?) {
        val isRight = text != null && plainText(text) == plainText(words.civilianWord)
        guesses += UndercoverFrame.Guess(player.hex, text, isRight)
        if (isRight) finish(UndercoverWinner.MR_WHITE, listOf(player)) else continueOrFinish()
    }

    private fun continueOrFinish() {
        if (!endedByElimination()) startRound()
    }

    /** Whoever is gone for too long is out, so nobody waits for them in every round. True when that ended the match. */
    private fun endedByGonePlayers(): Boolean {
        val gone = alive.filter { it.presence.isGoneForGood(now()) }
        if (gone.isEmpty()) return false
        if (gone.size == alive.size) {
            abort()
            return true
        }
        gone.forEach { it.isAlive = false }
        return endedByElimination()
    }

    private fun endedByElimination(): Boolean {
        val (civilians, others) = alive.partition { it.role == UndercoverRole.CIVILIAN }
        when {
            others.isEmpty() -> finish(UndercoverWinner.CIVILIANS, players.filter { it.role == UndercoverRole.CIVILIAN })
            civilians.size <= 1 -> finish(UndercoverWinner.UNDERCOVERS, players.filter { it.role != UndercoverRole.CIVILIAN })
            else -> return false
        }
        return true
    }

    private fun abort() = context.abort(ErrorCode.MATCH_ABORTED.name, "Nobody is playing any more")

    /** The whole side wins, also those who were voted out. */
    private fun finish(winner: UndercoverWinner, winners: List<Player>) {
        val matchEnd = UndercoverFrame.MatchEnd(
            winner = winner,
            winnerIds = winners.map { it.hex },
            civilianWord = words.civilianWord,
            undercoverWord = words.undercoverWord,
            players = players.map { UndercoverFrame.RevealedPlayer(it.hex, it.role, it.isAlive) },
            guesses = guesses.toList(),
        )
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    // ── State ──

    private fun playerOf(userId: ObjectId): Player? = players.find { it.userId == userId }

    private fun wordOf(player: Player): String? = when (player.role) {
        UndercoverRole.CIVILIAN -> words.civilianWord
        UndercoverRole.UNDERCOVER -> words.undercoverWord
        UndercoverRole.MR_WHITE -> null
    }

    private fun secretOf(player: Player): UndercoverFrame.Secret {
        val isMrWhite = player.role == UndercoverRole.MR_WHITE
        return UndercoverFrame.Secret(wordOf(player), isMrWhite, tip = words.mrWhiteTip.takeIf { isMrWhite && setup.hasTip })
    }

    private fun state() = UndercoverFrame.State(
        step = step,
        round = round,
        phase = phase,
        phaseEndsAt = phaseEndsAt,
        currentPlayerId = current?.hex,
        players = players.map { player ->
            UndercoverFrame.Player(player.hex, player.isAlive, role = player.role.takeUnless { player.isAlive }, player.presence.goneSince)
        },
        clues = clues.toList(),
        votedUserIds = votes.keys.map { it.hex },
        lastVote = lastVote,
        lastGuess = guesses.lastOrNull()?.let { UndercoverFrame.GuessResult(it.userId, it.isRight) },
    )

    companion object {
        const val READ_WORD_MS = 8_000L
        const val VOTE_RESULT_MS = 6_000L
        const val GUESS_MS = 30_000L
        const val MAX_ROUNDS_WITHOUT_VOTE = 2
        const val MAX_TEXT = 40

        const val NOT_YOUR_TURN = "NOT_YOUR_TURN"
        const val OUT = "OUT"
        const val ALREADY_VOTED = "ALREADY_VOTED"
        const val BAD_VOTE = "BAD_VOTE"
        const val BAD_CLUE = "BAD_CLUE"
    }
}
