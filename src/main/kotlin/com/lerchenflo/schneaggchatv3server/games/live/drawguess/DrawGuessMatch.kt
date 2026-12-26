package com.lerchenflo.schneaggchatv3server.games.live.drawguess

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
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
import kotlin.math.roundToInt
import kotlin.random.Random

data class DrawGuessSetup(
    val language: DrawLanguage,
    val rounds: Int,
    val drawMillis: Long,
    val hasHints: Boolean,
    val hasTwists: Boolean,
    val maxPlayers: Int,
)

/**
 * One player draws a word, the others guess it; in every round everybody draws once.
 *
 * Nobody may learn the word before they have guessed it or the turn is over: no error, no broadcast and
 * no log line may tell anything about it, and a guess that is nearly right only goes back to its author.
 */
class DrawGuessMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val setup: DrawGuessSetup,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Player(val id: ObjectId) {
        val hex: String = id.toHexString()
        val presence = Presence()
        var points = 0
        var gained = 0
        var guessed = 0
        var likes = 0
    }

    private class Turn(val number: Int, val drawer: Player, val choices: List<DrawWord>, val twist: DrawTwist) {
        val drawing = Drawing(twist)
        var word: DrawWord? = null
        var masked: MaskedWord? = null
        var hints = 0

        /** Their points, in the order of the right guesses. */
        val guessers = LinkedHashMap<Player, Int>()
        val wrongGuesses = ArrayDeque<DrawGuessFrame.WrongGuess>()
        val likedBy = LinkedHashSet<Player>()
    }

    /** In the order of drawing. */
    private val players = playerIds.shuffled(random).mapTo(mutableListOf(), ::Player)
    private val decks = WordDecks(setup.language, random)

    private var phase = DrawGuessPhase.REVEAL
    private var startsAt = 0L
    private var endsAt = 0L
    private var round = 1

    /** Of the drawer in [players]. */
    private var position = -1

    /** Null before the first one. */
    private var turn: Turn? = null
    private var lastTurnEnd: DrawGuessFrame.TurnEnd? = null
    private var mostLiked: Turn? = null

    override val tickMillis = 100L

    override fun start() = enter(DrawGuessPhase.REVEAL, FIRST_TURN_MS)

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val player = playerOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        val type = fields.string("t")
        val number = fields.int("turn")
        when (type) {
            "choose" -> choose(player, number, fields.int("index"))
            "draw" -> fields.element().let { piece -> changeDrawing(player, number, piece.toFrame(number)) { draw(piece) } }
            "undo" -> changeDrawing(player, number, DrawGuessFrame.Undo(number)) { undo() }
            "paper" -> fields.int("color").let { color -> changeDrawing(player, number, DrawGuessFrame.Paper(number, color)) { paint(color) } }
            "clear" -> changeDrawing(player, number, DrawGuessFrame.Clear(number)) { clear() }
            "guess" -> guess(player, number, fields.optionalLine("text", MAX_SENT_TEXT))
            "like" -> like(player, number)
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun FrameFields.element() = DrawGuessFrame.Element(
        id = int("id"),
        kind = enum<DrawKind>("kind"),
        color = int("color"),
        width = int("width"),
        isFilled = boolean("isFilled"),
        points = ints("points", maxSize = MAX_POINTS_PER_FRAME * 2),
    )

    private fun DrawGuessFrame.Element.toFrame(turn: Int) = DrawGuessFrame.Draw(turn, id, kind, color, width, isFilled, points)

    private fun choose(player: Player, number: Int, index: Int) {
        val turn = runningTurn(player, number, DrawGuessPhase.CHOOSE) ?: return
        when {
            player !== turn.drawer -> refuseNotDrawer(player)
            index !in turn.choices.indices -> context.sendError(player.id, BAD_CHOICE, "There is no such word")
            else -> startDrawing(turn, turn.choices[index])
        }
    }

    private fun changeDrawing(player: Player, number: Int, frame: DrawGuessFrame, change: Drawing.() -> Boolean) {
        val turn = runningTurn(player, number, DrawGuessPhase.DRAW) ?: return
        when {
            player !== turn.drawer -> refuseNotDrawer(player)
            !turn.drawing.change() -> context.sendError(player.id, BAD_DRAWING, "This can't be drawn")
            else -> context.broadcastTo(frame) { it != player.id }
        }
    }

    private fun refuseNotDrawer(player: Player) = context.sendError(player.id, NOT_DRAWER, "Somebody else draws")

    private fun guess(player: Player, number: Int, text: String) {
        val turn = runningTurn(player, number, DrawGuessPhase.DRAW) ?: return
        val word = turn.word ?: return
        when {
            player === turn.drawer -> context.sendError(player.id, ErrorCode.NOT_ALLOWED.name, "The drawer can't guess")
            player in turn.guessers -> context.sendError(player.id, ALREADY_GUESSED, "You have it already")
            text.length !in 1..MAX_GUESS -> context.sendError(player.id, BAD_GUESS, "A guess has 1 to $MAX_GUESS characters")
            else -> when (judge(text, word.word)) {
                GuessVerdict.RIGHT -> rightGuess(turn, word, player)
                GuessVerdict.CLOSE -> context.send(player.id, DrawGuessFrame.Close(turn.number, text))
                GuessVerdict.WRONG -> wrongGuess(turn, DrawGuessFrame.WrongGuess(player.hex, text))
            }
        }
    }

    private fun rightGuess(turn: Turn, word: DrawWord, player: Player) {
        val points = pointsFor(word, isFirst = turn.guessers.isEmpty())
        turn.guessers[player] = points
        player.guessed++
        context.send(player.id, DrawGuessFrame.Word(turn.number, word.word))
        context.broadcast(DrawGuessFrame.Guessed(turn.number, player.hex, points, place = turn.guessers.size))
    }

    private fun wrongGuess(turn: Turn, guess: DrawGuessFrame.WrongGuess) {
        turn.wrongGuesses += guess
        if (turn.wrongGuesses.size > MAX_SHOWN_GUESSES) turn.wrongGuesses.removeFirst()
        context.broadcast(DrawGuessFrame.Guess(turn.number, guess.userId, guess.text))
    }

    private fun like(player: Player, number: Int) {
        val turn = runningTurn(player, number, DrawGuessPhase.DRAW, DrawGuessPhase.REVEAL) ?: return
        when {
            player === turn.drawer -> context.sendError(player.id, ErrorCode.NOT_ALLOWED.name, "Nobody likes the own drawing")
            // The drawer left before there was anything to like
            turn.word == null -> refuseNotNow(player)
            turn.likedBy.add(player) -> {
                turn.drawer.likes++
                if (turn.likedBy.size > (mostLiked?.likedBy?.size ?: 0)) mostLiked = turn
                context.broadcast(DrawGuessFrame.Liked(turn.number, player.hex))
            }
        }
    }

    /** Else the player gets an error. */
    private fun runningTurn(player: Player, number: Int, vararg phases: DrawGuessPhase): Turn? {
        val running = turn
        when {
            number != turnNumber -> context.sendError(player.id, WRONG_TURN, "Another turn is running")
            running == null || phase !in phases || now() > endsAt + LATE_MS -> refuseNotNow(player)
            else -> return running
        }
        return null
    }

    private fun refuseNotNow(player: Player) = context.sendError(player.id, ErrorCode.WRONG_PHASE.name, "Not now")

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

    /** Free seats: there are no computer players. Whoever sits down in the last turn would never draw. */
    override val botSeats: List<BotSeat> get() {
        val isFull = players.count { !it.presence.isGoneForGood(now()) } >= setup.maxPlayers
        if (isFull || isLastTurn) return emptyList()
        return listOf(BotSeat { userId -> players += Player(userId) })
    }

    /** Watchers may have read the word in the chat of those who know it. */
    override val canTakeSeatNow: Boolean get() = phase == DrawGuessPhase.REVEAL

    override fun chatInsiders(): Set<ObjectId>? {
        val running = turn ?: return null
        if (phase == DrawGuessPhase.REVEAL) return null
        return players.filter { it !== running.drawer && it !in running.guessers }.map { it.id }.toSet()
    }

    // ── Phases ──

    override fun tick(nowMillis: Long) {
        if (players.count { !it.presence.isGoneForGood(nowMillis) } == 1) return finish()
        val isTimeUp = nowMillis >= endsAt
        val running = turn
        when {
            running == null || phase == DrawGuessPhase.REVEAL -> if (isTimeUp) nextTurn()
            !running.drawer.presence.isAwaited(nowMillis) -> endTurn(running, TurnEndReason.DRAWER_LEFT)
            phase == DrawGuessPhase.CHOOSE -> if (isTimeUp) startDrawing(running, running.choices[running.choices.size / 2])
            haveAllGuessed(running) -> endTurn(running, TurnEndReason.ALL_GUESSED)
            nowMillis > endsAt + LATE_MS -> endTurn(running, TurnEndReason.TIME)
            setup.hasHints -> giveHints(running, nowMillis)
        }
    }

    private fun enter(next: DrawGuessPhase, millis: Long) {
        phase = next
        startsAt = now()
        endsAt = startsAt + millis
    }

    /** Whoever is not there now is skipped. */
    private fun nextTurn() {
        if (isLastTurn) return finish()
        do {
            position++
            if (position == players.size) {
                position = 0
                round++
            }
            if (round > setup.rounds) return finish()
        } while (!players[position].presence.isAwaited(now()))
        val started = Turn(turnNumber + 1, players[position], decks.draw(), randomTwist())
        turn = started
        enter(DrawGuessPhase.CHOOSE, CHOOSE_MS)
        context.broadcast(DrawGuessFrame.TurnStart(started.number, turnsExpected, round, setup.rounds, started.drawer.hex, endsAt))
        context.send(started.drawer.id, DrawGuessFrame.Choices(started.number, started.choices.toFrames()))
    }

    private fun randomTwist(): DrawTwist =
        if (setup.hasTwists && random.nextInt(TURNS_PER_TWIST) == 0) (DrawTwist.entries - DrawTwist.NONE).random(random) else DrawTwist.NONE

    private fun startDrawing(turn: Turn, word: DrawWord) {
        val masked = MaskedWord(word.word)
        turn.word = word
        turn.masked = masked
        enter(DrawGuessPhase.DRAW, setup.drawMillis)
        context.broadcast(DrawGuessFrame.DrawStart(turn.number, turn.drawer.hex, startsAt, endsAt, masked.mask, word.level, turn.twist))
        context.send(turn.drawer.id, DrawGuessFrame.Word(turn.number, word.word))
    }

    /** With nobody connected the time runs until its end. */
    private fun haveAllGuessed(turn: Turn): Boolean {
        val awaited = players.filter { it !== turn.drawer && it.presence.goneSince == null }
        return awaited.isNotEmpty() && awaited.all { it in turn.guessers }
    }

    private fun giveHints(turn: Turn, nowMillis: Long) {
        val masked = turn.masked ?: return
        val due = HINT_SHARES.count { shareLeft(nowMillis) <= it }.coerceAtMost(masked.maxHints)
        while (turn.hints < due) {
            turn.hints++
            masked.uncoverLetter(random)
            context.broadcast(DrawGuessFrame.Hint(turn.number, masked.mask))
        }
    }

    private fun endTurn(turn: Turn, reason: TurnEndReason) {
        players.forEach { it.gained = turn.guessers[it] ?: 0 }
        if (reason != TurnEndReason.DRAWER_LEFT) turn.drawer.gained = drawerPoints(turn)
        players.forEach { it.points += it.gained }
        val nextAt = (now() + REVEAL_MS).takeUnless { isLastTurn }
        enter(DrawGuessPhase.REVEAL, REVEAL_MS)
        val turnEnd = DrawGuessFrame.TurnEnd(turn.number, turn.drawer.hex, turn.word?.word, reason, scores(), nextAt)
        lastTurnEnd = turnEnd
        context.broadcast(turnEnd)
    }

    private fun finish() {
        val standings = players.ranked(ORDER) { player, place -> DrawGuessFrame.Standing(player.hex, place, player.points, player.guessed, player.likes) }
        val winners = standings.filter { it.place == 1 && it.points > 0 }.map { it.userId }
        val results = DrawGuessFrame.MatchEnd(winners, standings, mostLiked = null)
        context.finish(results.copy(mostLiked = mostLiked?.toLikedDrawing()), winners, summary = results)
    }

    // ── Points ──

    /** 1 at the start, 0 when the time is up. */
    private fun shareLeft(time: Long): Double = ((endsAt - time).toDouble() / setup.drawMillis).coerceIn(0.0, 1.0)

    private fun pointsFor(word: DrawWord, isFirst: Boolean): Int {
        val forTime = (50 + 50 * shareLeft(now())) * LEVEL_FACTORS.getValue(word.level)
        return (forTime + if (isFirst) FIRST_BONUS else 0).roundToInt()
    }

    /** The average of all who could guess, so it is best when everybody is fast. */
    private fun drawerPoints(turn: Turn): Int {
        val possible = players.filter { it !== turn.drawer && (it in turn.guessers || it.presence.isAwaited(now())) }
        return if (possible.isEmpty()) 0 else possible.map { turn.guessers[it] ?: 0 }.average().roundToInt()
    }

    // ── Frames ──

    private fun playerOf(userId: ObjectId): Player? = players.find { it.id == userId }

    private val turnNumber: Int get() = turn?.number ?: 0

    /** Grows when somebody joins, shrinks when somebody goes. */
    private val turnsExpected: Int get() {
        val stillInRound = players.drop(position + 1).count { it.presence.isAwaited(now()) }
        return turnNumber + stillInRound + (setup.rounds - round) * players.count { it.presence.isAwaited(now()) }
    }

    /** Once told in [DrawGuessFrame.TurnEnd] it stays true, also when somebody comes back. */
    private val isLastTurn: Boolean get() =
        if (phase == DrawGuessPhase.REVEAL) lastTurnEnd?.let { it.nextAt == null } ?: false else turnsExpected == turnNumber

    private fun scores(): List<DrawGuessFrame.Score> = players.map { DrawGuessFrame.Score(it.hex, it.points, it.gained) }

    private fun List<DrawWord>.toFrames() = map { DrawGuessFrame.Choice(it.word, it.level) }

    private fun Turn.toLikedDrawing(): DrawGuessFrame.LikedDrawing? =
        word?.let { DrawGuessFrame.LikedDrawing(drawer.hex, it.word, drawing.paper, drawing.elements, likedBy.size) }

    private fun mayKnowWord(player: Player?, turn: Turn): Boolean =
        phase == DrawGuessPhase.REVEAL || player === turn.drawer || player in turn.guessers

    /** [player] is null for spectators. */
    private fun snapshotFor(player: Player?) = DrawGuessFrame.Snapshot(
        phase = phase,
        turn = turnNumber,
        turns = turnsExpected,
        round = round,
        rounds = setup.rounds,
        drawerId = (turn?.drawer ?: players.first()).hex,
        startsAt = startsAt,
        endsAt = endsAt,
        mask = turn?.masked?.mask,
        level = turn?.word?.level,
        twist = turn?.takeIf { it.word != null }?.twist,
        paper = turn?.drawing?.paper ?: Drawing.WHITE,
        elements = turn?.drawing?.elements.orEmpty(),
        choices = turn?.takeIf { phase == DrawGuessPhase.CHOOSE && player === it.drawer }?.choices?.toFrames(),
        word = turn?.takeIf { mayKnowWord(player, it) }?.word?.word,
        guessedIds = turn?.guessers?.keys.orEmpty().map { it.hex },
        likedIds = turn?.likedBy.orEmpty().map { it.hex },
        guesses = turn?.wrongGuesses.orEmpty().toList(),
        lastTurnEnd = lastTurnEnd,
        scores = scores(),
    )

    companion object {
        const val FIRST_TURN_MS = 3_000L
        const val CHOOSE_MS = 12_000L
        const val REVEAL_MS = 6_000L

        /** What was sent in the last moment still has to arrive. */
        const val LATE_MS = 300L

        const val MAX_POINTS_PER_FRAME = 200
        const val MAX_GUESS = 60
        const val MAX_SHOWN_GUESSES = 30

        /** Longer ones are not even cleaned up. */
        private const val MAX_SENT_TEXT = 1_000

        private const val TURNS_PER_TWIST = 3
        private const val FIRST_BONUS = 20
        private val LEVEL_FACTORS = mapOf(1 to 1.0, 2 to 1.25, 3 to 1.5)

        /** A letter each when only this much of the time is left. */
        private val HINT_SHARES = listOf(0.5, 0.25)

        const val NOT_DRAWER = "NOT_DRAWER"
        const val WRONG_TURN = "WRONG_TURN"
        const val BAD_CHOICE = "BAD_CHOICE"
        const val BAD_DRAWING = "BAD_DRAWING"
        const val BAD_GUESS = "BAD_GUESS"
        const val ALREADY_GUESSED = "ALREADY_GUESSED"

        private val ORDER = compareByDescending<Player> { it.points }.thenByDescending { it.guessed }
    }
}
