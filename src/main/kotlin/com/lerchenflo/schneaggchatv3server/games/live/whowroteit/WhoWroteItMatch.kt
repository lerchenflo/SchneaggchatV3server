package com.lerchenflo.schneaggchatv3server.games.live.whowroteit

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
import java.util.UUID
import kotlin.random.Random

data class WhoWroteItSetup(val rounds: Int, val writeMillis: Long, val guessMillis: Long)

/**
 * Everybody writes a text about themselves, then assigns the texts of the others to people.
 *
 * Nobody may learn an author before the reveal: the texts get their order and their ids only after they
 * are shuffled, and no error tells anything but about the player's own text. The texts are only ever in
 * memory and must not get into a log.
 */
class WhoWroteItMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val setup: WhoWroteItSetup,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Player(val id: ObjectId) {
        val hex: String = id.toHexString()
        val presence = Presence()
        var points = 0
        var gained = 0
        var recognized = 0

        // Of this round
        var text: String? = null
        var guesses = emptyMap<String, String>()
        var isDone = false

        fun clearRound() {
            text = null
            guesses = emptyMap()
            isDone = false
        }
    }

    private class Text(val id: String, val author: Player, val text: String)

    private val players = playerIds.map(::Player)
    private var phase = WhoWroteItPhase.WRITE
    private var round = 0
    private var startsAt = 0L
    private var endsAt = 0L

    /** Shuffled. Empty while everybody writes. */
    private var texts = emptyList<Text>()

    /** In another random order. */
    private var authorIds = emptyList<String>()
    private var lastReveal: WhoWroteItFrame.Reveal? = null

    override val tickMillis = 100L

    override fun start() = startWriting(FIRST_ROUND_MS)

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val fields = FrameFields(payload)
        val type = fields.string("t")
        // The host may also watch
        if (type == "next") return next(userId, fields.int("round"))
        val player = playerOf(userId) ?: return context.refuseSpectator(userId)
        when (type) {
            "write" -> write(player, fields.int("round"), fields.optionalLine("text", MAX_SENT_TEXT))
            "assign" -> assign(player, fields.int("round"), fields.texts("guesses", maxSize = players.size), fields.boolean("isDone"))
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun write(player: Player, number: Int, text: String) {
        if (!isRunning(player.id, WhoWroteItPhase.WRITE, number)) return
        if (text.length !in 1..MAX_TEXT) return context.sendError(player.id, BAD_TEXT, "A text has 1 to $MAX_TEXT characters")
        val isFirst = player.text == null
        player.text = text
        if (isFirst) context.broadcast(WhoWroteItFrame.Written(round, player.hex))
    }

    private fun assign(player: Player, number: Int, guesses: Map<String, String>, isDone: Boolean) {
        if (!isRunning(player.id, WhoWroteItPhase.GUESS, number)) return
        if (!isAllowed(player, guesses)) return context.sendError(player.id, BAD_GUESS, "This is not allowed")
        player.guesses = guesses
        if (player.isDone == isDone) return
        player.isDone = isDone
        context.broadcast(WhoWroteItFrame.Done(round, player.hex, isDone))
    }

    /** Texts of others to authors other than the player, and nobody twice. */
    private fun isAllowed(player: Player, guesses: Map<String, String>): Boolean {
        val foreignTexts = texts.filter { it.author !== player }.map { it.id }
        val others = authorIds - player.hex
        return foreignTexts.containsAll(guesses.keys) && others.containsAll(guesses.values) && guesses.values.toSet().size == guesses.size
    }

    private fun next(userId: ObjectId, number: Int) {
        if (!context.isHost(userId)) return context.sendError(userId, ErrorCode.NOT_HOST.name, "Only the host can do that")
        when {
            number != round -> context.sendError(userId, WRONG_ROUND, "Another round is running")
            phase != WhoWroteItPhase.REVEAL -> context.sendError(userId, ErrorCode.WRONG_PHASE.name, "Not now")
            else -> startWriting(leadMillis = 0)
        }
    }

    /** Else the player gets an error. */
    private fun isRunning(userId: ObjectId, wanted: WhoWroteItPhase, number: Int): Boolean {
        if (number != round) {
            context.sendError(userId, WRONG_ROUND, "Another round is running")
            return false
        }
        val isOpen = phase == wanted && now() in startsAt..endsAt + LATE_MS
        if (!isOpen) context.sendError(userId, ErrorCode.WRONG_PHASE.name, "Not now")
        return isOpen
    }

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
            WhoWroteItPhase.WRITE -> if (isTimeUp || haveAll { it.text != null }) endWriting()
            WhoWroteItPhase.GUESS -> if (isTimeUp || haveAll { it.isDone }) reveal()
            WhoWroteItPhase.REVEAL -> if (nowMillis >= (lastReveal?.nextAt ?: Long.MAX_VALUE)) startWriting(leadMillis = 0)
        }
    }

    /** With nobody there the time runs until its end. */
    private fun haveAll(isReady: (Player) -> Boolean): Boolean {
        val awaited = players.filter { it.presence.isAwaited(now()) }
        return awaited.isNotEmpty() && awaited.all(isReady)
    }

    private fun startWriting(leadMillis: Long) {
        round++
        players.forEach { it.clearRound() }
        texts = emptyList()
        authorIds = emptyList()
        enter(WhoWroteItPhase.WRITE, leadMillis, setup.writeMillis)
        context.broadcast(WhoWroteItFrame.WriteStart(round, setup.rounds, startsAt, endsAt, players.map { it.hex }))
    }

    private fun endWriting() {
        texts = players.shuffled(random).mapNotNull { author -> author.text?.let { Text(UUID.randomUUID().toString(), author, it) } }
        authorIds = texts.map { it.author.hex }.shuffled(random)
        if (texts.size < MIN_TEXTS) return reveal()
        enter(WhoWroteItPhase.GUESS, leadMillis = 0, setup.guessMillis)
        players.forEach { player -> context.broadcastTo(guessStartFor(player)) { it == player.id } }
        context.broadcastTo(guessStartFor(null)) { playerOf(it) == null }
    }

    private fun enter(next: WhoWroteItPhase, leadMillis: Long, millis: Long) {
        phase = next
        startsAt = now() + leadMillis
        endsAt = startsAt + millis
    }

    private fun reveal() {
        phase = WhoWroteItPhase.REVEAL
        players.forEach { it.gained = 0 }
        val revealed = texts.map { text ->
            val right = players.filter { it.guesses[text.id] == text.author.hex }
            right.forEach { it.gained++ }
            text.author.recognized += right.size
            WhoWroteItFrame.RevealedText(text.id, text.text, text.author.hex, right.map { it.hex })
        }
        players.forEach { it.points += it.gained }
        val isLast = round == setup.rounds
        val reveal = WhoWroteItFrame.Reveal(round, revealed, scores(), nextAt = if (isLast) null else now() + REVEAL_MS)
        lastReveal = reveal
        context.broadcast(reveal)
        if (isLast) finish()
    }

    private fun finish() {
        val standings = players.ranked(ORDER) { player, place -> WhoWroteItFrame.Standing(player.hex, place, player.points, player.recognized) }
        val winners = standings.filter { it.place == 1 && it.points > 0 }.map { it.userId }
        val matchEnd = WhoWroteItFrame.MatchEnd(winners, standings)
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    // ── Frames ──

    private fun playerOf(userId: ObjectId): Player? = players.find { it.id == userId }

    /** Null for spectators. */
    private fun guessStartFor(player: Player?) = WhoWroteItFrame.GuessStart(round, startsAt, endsAt, textFrames(), authorIds, ownTextIdOf(player))

    private fun snapshotFor(player: Player?) = WhoWroteItFrame.Snapshot(
        phase = phase,
        round = round,
        rounds = setup.rounds,
        startsAt = startsAt,
        endsAt = endsAt,
        players = players.map { it.hex },
        writtenIds = players.filter { it.text != null }.map { it.hex },
        doneIds = players.filter { it.isDone }.map { it.hex },
        myText = player?.text,
        texts = textFrames(),
        authorIds = authorIds,
        ownTextId = ownTextIdOf(player),
        myGuesses = player?.guesses.orEmpty(),
        lastReveal = lastReveal,
        scores = scores(),
    )

    private fun ownTextIdOf(player: Player?): String? = player?.let { texts.find { text -> text.author === it }?.id }

    private fun textFrames(): List<WhoWroteItFrame.Text> = texts.map { WhoWroteItFrame.Text(it.id, it.text) }

    private fun scores(): List<WhoWroteItFrame.Score> = players.map { WhoWroteItFrame.Score(it.hex, it.points, it.gained) }

    companion object {
        const val FIRST_ROUND_MS = 3_000L
        const val REVEAL_MS = 20_000L

        /** What was sent in the last moment still has to arrive. */
        const val LATE_MS = 300L
        const val MAX_TEXT = 200

        /** Longer ones are not even cleaned up. */
        private const val MAX_SENT_TEXT = 1_000

        /** With only one text everybody would know. */
        private const val MIN_TEXTS = 2

        const val WRONG_ROUND = "WRONG_ROUND"
        const val BAD_TEXT = "BAD_TEXT"
        const val BAD_GUESS = "BAD_GUESS"

        private val ORDER = compareByDescending<Player> { it.points }.thenBy { it.recognized }
    }
}
