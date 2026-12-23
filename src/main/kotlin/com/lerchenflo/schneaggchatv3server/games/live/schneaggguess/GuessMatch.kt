package com.lerchenflo.schneaggchatv3server.games.live.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.live.engine.GameResults
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import com.lerchenflo.schneaggchatv3server.games.live.schneaggguess.GuessFrame.Standing
import com.lerchenflo.schneaggchatv3server.games.model.Game
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoPicker.PickedPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.mapillaryPageUrl
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoUtils
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode

/** What a match needs from the photo pool; both calls may wait for the database or Mapillary. */
interface GuessPhotos {
    /** Up to [count] photos the players have not seen lately, null when there are too few. */
    fun pick(region: SchneaggguessRegion, playerIds: List<ObjectId>, count: Int): List<PickedPhoto>?

    fun markSeen(photo: PickedPhoto, playerIds: List<ObjectId>)
}

data class GuessRules(val mode: GuessMode, val region: SchneaggguessRegion, val roundMillis: Long, val rush: Boolean)

/**
 * One Schneaggguess match: everybody sees the same photo, a guess is final, the server scores it.
 * Position, image id and Mapillary link of a photo leave the server only in `roundEnd`.
 */
class GuessMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val rules: GuessRules,
    private val photos: GuessPhotos,
    private val now: () -> Long,
) : LiveGame {

    private class Guess(val position: LatLong, val timeMillis: Long, val points: Int)

    private class Player(val id: ObjectId) {
        val hex: String = id.toHexString()

        /** Null while connected. */
        var goneSince: Long? = null
        var totalPoints = 0

        /** Sum of the guess times, and the same with full rounds for missing guesses, to break ties. */
        var guessMillis = 0L
        var rankMillis = 0L
        var guesses = 0
        var health = GuessScoring.START_HEALTH
        var eliminatedInRound: Int? = null
        val eliminated: Boolean get() = eliminatedInRound != null
    }

    private class Round(val number: Int, val photo: PickedPhoto, val startsAt: Long, var endsAt: Long) {
        val guesses = LinkedHashMap<ObjectId, Guess>()
        var end: GuessFrame.RoundEnd? = null
        val wantNext = HashSet<ObjectId>()
        val multiplier = GuessScoring.multiplier(number)
    }

    private val players = LinkedHashMap<ObjectId, Player>().also { all -> playerIds.forEach { all[it] = Player(it) } }
    private val isDuel = rules.mode == GuessMode.DUEL
    private var photoRow: List<PickedPhoto> = emptyList()
    private var round: Round? = null
    private var lastRoundEnd: GuessFrame.RoundEnd? = null

    override val tickMillis = 100L

    override fun start() {
        val ids = players.keys.toList()
        context.runInBackground(
            work = { photos.pick(rules.region, ids, if (isDuel) MAX_DUEL_ROUNDS else POINTS_ROUNDS) },
            then = { picked ->
                if (picked == null) {
                    context.abort(PHOTOS_UNAVAILABLE, "Photos can't be loaded right now")
                } else {
                    photoRow = picked
                    startRound(1)
                }
            },
        )
    }

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val player = players[userId] ?: return context.sendError(userId, NOT_PLAYER, "Only players can do that")
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "guess" -> guess(player, fields)
            "continue" -> wantNext(player, fields.int("round"))
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun guess(player: Player, fields: FrameFields) {
        val number = fields.int("round")
        val lat = fields.double("lat")
        val long = fields.double("long")
        val current = round ?: return context.sendError(player.id, ErrorCode.NOT_RUNNING.name, "The first round has not started yet")
        val time = now()
        when {
            lat !in -90.0..90.0 || long !in -180.0..180.0 -> return context.sendError(player.id, BAD_GUESS, "Not a place on earth")
            player.eliminated -> return context.sendError(player.id, ELIMINATED, "You are out")
            number == current.number && player.id in current.guesses -> return context.sendError(player.id, ALREADY_GUESSED, "Your guess is final")
            number != current.number || current.end != null || time < current.startsAt - EARLY_GUESS_MS ->
                return context.sendError(player.id, WRONG_ROUND, "This round is not running")
        }
        val position = LatLong(lat, long)
        val distance = GeoUtils.haversineMeters(position, LatLong(current.photo.photo.lat, current.photo.photo.long))
        current.guesses[player.id] = Guess(
            position = position,
            timeMillis = (time - current.startsAt).coerceIn(0, rules.roundMillis),
            points = GuessScoring.points(distance, rules.region.diagonalMeters),
        )
        if (rules.rush) current.endsAt = minOf(current.endsAt, maxOf(time, current.startsAt) + RUSH_MS)
        context.broadcast(GuessFrame.Guessed(current.number, player.hex, current.endsAt))
        endRoundWhenAllGuessed()
    }

    private fun wantNext(player: Player, number: Int) {
        val current = round
        if (current?.end == null || number != current.number) return context.sendError(player.id, WRONG_ROUND, "This round has not ended")
        current.wantNext += player.id
        nextRoundWhenAllWant()
    }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        val player = players[userId] ?: return
        player.goneSince = now()
    }

    override fun onArrive(userId: ObjectId) {
        players[userId]?.goneSince = null
        val current = round ?: return // roundStart reaches them as well
        context.send(
            userId,
            GuessFrame.Snapshot(
                round = current.number,
                rounds = photoRow.size,
                mode = rules.mode,
                regionId = rules.region.id,
                photo = current.photo.toFrame(),
                startsAt = current.startsAt,
                endsAt = current.endsAt,
                multiplier = current.multiplier,
                standings = standings(),
                guessedUserIds = current.guesses.keys.map { it.toHexString() },
                myGuess = current.guesses[userId]?.position?.let { GuessFrame.Position(it.lat, it.long) },
                lastRoundEnd = lastRoundEnd,
            ),
        )
    }

    override fun isOut(userId: ObjectId): Boolean = players[userId]?.eliminated == true

    // ── Rounds ──

    override fun tick(nowMillis: Long) {
        val current = round ?: return
        val end = current.end
        when {
            // A guess the app sends when the time is up still has to arrive
            end == null -> if (nowMillis >= current.endsAt + LATE_GUESS_MS) endRound(current) else endRoundWhenAllGuessed()
            end.nextAt != null -> if (nowMillis >= end.nextAt) startRound(current.number + 1) else nextRoundWhenAllWant()
        }
    }

    private fun startRound(number: Int) {
        val startsAt = now() + PHOTO_LOAD_MS
        val next = Round(number, photoRow[number - 1], startsAt, startsAt + rules.roundMillis)
        round = next
        context.broadcast(
            GuessFrame.RoundStart(
                round = number,
                rounds = photoRow.size,
                mode = rules.mode,
                regionId = rules.region.id,
                photo = next.photo.toFrame(),
                startsAt = next.startsAt,
                endsAt = next.endsAt,
                multiplier = next.multiplier,
                standings = standings(),
            )
        )
        val ids = players.keys.toList()
        context.runInBackground(work = { photos.markSeen(next.photo, ids) }, then = {})
    }

    /** The players a round waits for. A short connection loss doesn't cost anybody the round. */
    private fun awaited(): List<Player> = players.values.filter { player ->
        !player.eliminated && player.goneSince.let { it == null || now() - it < GONE_GRACE_MS }
    }

    /** With nobody connected the round runs until its time is up. */
    private fun endRoundWhenAllGuessed() {
        val current = round?.takeIf { it.end == null } ?: return
        val awaited = awaited()
        if (awaited.isNotEmpty() && awaited.all { it.id in current.guesses }) endRound(current)
    }

    private fun nextRoundWhenAllWant() {
        val current = round?.takeIf { it.end?.nextAt != null } ?: return
        val awaited = awaited()
        if (awaited.isNotEmpty() && awaited.all { it.id in current.wantNext }) startRound(current.number + 1)
    }

    private fun endRound(current: Round) {
        val playing = players.values.filter { !it.eliminated }
        val best = current.guesses.values.maxOfOrNull { it.points } ?: 0
        val guesses = playing.map { player ->
            val guess = current.guesses[player.id]
            val points = guess?.points ?: 0
            val damage = if (isDuel) GuessScoring.damage(best, points, current.multiplier) else 0
            player.totalPoints += points
            player.guessMillis += guess?.timeMillis ?: 0
            player.rankMillis += guess?.timeMillis ?: rules.roundMillis
            if (guess != null) player.guesses++
            player.health = (player.health - damage).coerceAtLeast(0)
            if (player.health == 0) player.eliminatedInRound = current.number
            GuessFrame.Guess(player.hex, guess?.position?.lat, guess?.position?.long, points, guess?.timeMillis, damage)
        }
        // Whoever scored best takes no damage, so a duel never ends without a survivor
        val isDecided = isDuel && players.size > 1 && players.values.count { !it.eliminated } == 1
        val isLast = isDecided || current.number == photoRow.size
        val photo = current.photo.photo
        val end = GuessFrame.RoundEnd(
            round = current.number,
            imageId = photo.imageId,
            lat = photo.lat,
            long = photo.long,
            mapillaryUrl = mapillaryPageUrl(photo.imageId),
            guesses = guesses,
            standings = standings(),
            nextAt = if (isLast) null else now() + BREAK_MS,
        )
        current.end = end
        lastRoundEnd = end
        context.broadcast(end)
        if (isLast) finish()
    }

    private fun finish() {
        val counts = !isDuel && players.size > 1
        val scores = players.values.filter { counts && it.guesses > 0 }
            .map { ServerScore(it.id, Game.SCHNEAGGGUESS, it.totalPoints.toLong(), it.guessMillis, rules.region.id) }
        val standings = standings()
        val nobodyGuessed = players.values.all { it.guesses == 0 }
        val matchEnd = GuessFrame.MatchEnd(
            mode = rules.mode,
            regionId = rules.region.id,
            winnerIds = if (nobodyGuessed) emptyList() else standings.filter { it.place == 1 }.map { it.userId },
            standings = standings,
            countsForHighscore = scores.isNotEmpty(),
        )
        context.broadcast(matchEnd)
        context.finish(GameResults(matchEnd, scores))
    }

    /** Best first; players who are equal in everything share a place. */
    private fun standings(): List<Standing> {
        val order = if (isDuel) DUEL_ORDER else POINTS_ORDER
        val sorted = players.values.sortedWith(order)
        var place = 1
        return sorted.mapIndexed { index, player ->
            if (index > 0 && order.compare(sorted[index - 1], player) != 0) place = index + 1
            Standing(player.hex, place, player.totalPoints, player.health.takeIf { isDuel }, player.eliminated)
        }
    }

    private fun PickedPhoto.toFrame() = GuessFrame.Photo(
        url = url.url,
        urlExpiresAt = url.expiresAt.toEpochMilliseconds(),
        photographer = photo.photographer,
        panorama = photo.panorama,
        compassAngle = photo.compassAngle,
    )

    companion object {
        const val POINTS_ROUNDS = 5
        const val MAX_DUEL_ROUNDS = 10
        const val PHOTO_LOAD_MS = 3_000L
        const val BREAK_MS = 12_000L
        const val RUSH_MS = 15_000L
        const val LATE_GUESS_MS = 1_000L
        const val EARLY_GUESS_MS = 500L
        const val GONE_GRACE_MS = 5_000L

        const val NOT_PLAYER = "NOT_PLAYER"
        const val WRONG_ROUND = "WRONG_ROUND"
        const val ALREADY_GUESSED = "ALREADY_GUESSED"
        const val ELIMINATED = "ELIMINATED"
        const val BAD_GUESS = "BAD_GUESS"
        const val PHOTOS_UNAVAILABLE = "PHOTOS_UNAVAILABLE"

        private val POINTS_ORDER = compareByDescending<Player> { it.totalPoints }.thenBy { it.rankMillis }
        private val DUEL_ORDER = compareByDescending<Player> { it.eliminatedInRound ?: Int.MAX_VALUE }
            .thenByDescending { it.health }.then(POINTS_ORDER)
    }
}
