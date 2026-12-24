package com.lerchenflo.schneaggchatv3server.games.live.schneaggguess

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotIds
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotMove
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LATE_INPUT_MS
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.engine.gaussian
import com.lerchenflo.schneaggchatv3server.games.live.engine.humanMillis
import com.lerchenflo.schneaggchatv3server.games.live.engine.ranked
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import com.lerchenflo.schneaggchatv3server.games.live.schneaggguess.GuessFrame.Standing
import com.lerchenflo.schneaggchatv3server.games.model.Game
import com.lerchenflo.schneaggchatv3server.games.model.ServerScore
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessPhotoPicker.PickedPhoto
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.SchneaggguessRegion
import com.lerchenflo.schneaggchatv3server.games.schneaggguess.model.mapillaryPageUrl
import com.lerchenflo.schneaggchatv3server.schneaggmap.model.LatLong
import com.lerchenflo.schneaggchatv3server.util.GeoUtils
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.random.Random

/** What a match needs from the photo pool; both calls may wait for the database or Mapillary. */
interface GuessPhotos {
    /** Up to [count] photos the players have not seen lately, null when there are too few. */
    fun pick(region: SchneaggguessRegion, playerIds: List<ObjectId>, count: Int): List<PickedPhoto>?

    fun markSeen(photo: PickedPhoto, playerIds: List<ObjectId>)
}

/** [livePins]: whoever watches sees where the players put their pins. */
data class GuessRules(val mode: GuessMode, val region: SchneaggguessRegion, val roundMillis: Long, val rush: Boolean, val livePins: Boolean)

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

    /** The pin of a player who has not guessed yet. [isSent]: the watchers know its [position]. */
    private class Pin(var position: LatLong) {
        var isSent = false
        var sentAt = 0L
    }

    private class Player(val id: ObjectId) {
        val hex: String = id.toHexString()

        val presence = Presence()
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
        val pins = LinkedHashMap<Player, Pin>()
        var end: GuessFrame.RoundEnd? = null
        val wantNext = HashSet<ObjectId>()
        val multiplier = GuessScoring.multiplier(number)
    }

    private val players = LinkedHashMap<ObjectId, Player>().also { all -> playerIds.forEach { all[it] = Player(it) } }
    private val isDuel = rules.mode == GuessMode.DUEL
    private var photoRow: List<PickedPhoto> = emptyList()
    private var round: Round? = null
    private var lastRoundEnd: GuessFrame.RoundEnd? = null

    private val people = playerIds.filterNot(BotIds::isBot)

    override val tickMillis = 100L
    override val botPlayer = Bots()

    override fun start() {
        context.runInBackground(
            work = { photos.pick(rules.region, people, if (isDuel) MAX_DUEL_ROUNDS else POINTS_ROUNDS) },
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
        val player = players[userId] ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "guess" -> guess(player, fields)
            "pin" -> movePin(player, fields)
            "continue" -> wantNext(player, fields.int("round"))
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun guess(player: Player, fields: FrameFields) {
        val number = fields.int("round")
        val position = LatLong(fields.double("lat"), fields.double("long"))
        val current = round ?: return context.sendError(player.id, ErrorCode.NOT_RUNNING.name, "The first round has not started yet")
        val time = now()
        when {
            !position.isOnEarth() -> return context.sendError(player.id, BAD_GUESS, "Not a place on earth")
            player.eliminated -> return context.sendError(player.id, ELIMINATED, "You are out")
            number == current.number && player.id in current.guesses -> return context.sendError(player.id, ALREADY_GUESSED, "Your guess is final")
            number != current.number || current.end != null || time < current.startsAt - EARLY_GUESS_MS ->
                return context.sendError(player.id, WRONG_ROUND, "This round is not running")
        }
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

    /** A pin that comes too late or that nobody may see is no mistake of the player: it is just not used. */
    private fun movePin(player: Player, fields: FrameFields) {
        val number = fields.int("round")
        val position = LatLong(fields.double("lat"), fields.double("long"))
        if (!position.isOnEarth()) return context.sendError(player.id, BAD_GUESS, "Not a place on earth")
        val current = round ?: return
        val isThinking = !player.eliminated && number == current.number && current.end == null && player.id !in current.guesses
        if (!rules.livePins || !isThinking) return
        val pin = current.pins.getOrPut(player) { Pin(position) }
        pin.position = position
        pin.isSent = false
    }

    /** Never to anybody who still plays. When a pin moves often, only its newest place is sent. */
    private fun sendMovedPins(current: Round, nowMillis: Long) {
        current.pins.filterValues { !it.isSent && nowMillis - it.sentAt >= PIN_INTERVAL_MS }.forEach { (player, pin) ->
            pin.isSent = true
            pin.sentAt = nowMillis
            context.broadcastTo(GuessFrame.Pin(current.number, player.hex, pin.position.lat, pin.position.long), ::isWatching)
        }
    }

    private fun isWatching(userId: ObjectId): Boolean = players[userId]?.eliminated ?: true

    /** None after the end: `roundEnd` has the guesses. */
    private fun Round.pinFrames(): List<GuessFrame.PlayerPin> =
        if (end != null) emptyList() else pins.map { (player, pin) -> GuessFrame.PlayerPin(player.hex, pin.position.lat, pin.position.long) }

    private fun LatLong.isOnEarth(): Boolean = lat in -90.0..90.0 && long in -180.0..180.0

    private fun wantNext(player: Player, number: Int) {
        val current = round
        if (current?.end == null || number != current.number) return context.sendError(player.id, WRONG_ROUND, "This round has not ended")
        current.wantNext += player.id
        nextRoundWhenAllWant()
    }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        players[userId]?.presence?.lost(now())
    }

    override fun onLeave(userId: ObjectId) {
        players[userId]?.presence?.left(now())
    }

    override fun onArrive(userId: ObjectId) {
        players[userId]?.presence?.back()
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
                pins = if (isWatching(userId)) current.pinFrames() else emptyList(),
            ),
        )
    }

    override fun isOut(userId: ObjectId): Boolean = players[userId]?.eliminated == true

    override val botSeats: List<BotSeat> get() = context.botSeats(players.values.filterNot { it.eliminated }.sortedWith(if (isDuel) DUEL_ORDER else POINTS_ORDER).map { it.id })

    /** Viewers see the pins of everybody. */
    override val canTakeSeatNow: Boolean get() = round?.end != null

    // ── Rounds ──

    override fun tick(nowMillis: Long) {
        val current = round ?: return
        val end = current.end
        if (end == null) sendMovedPins(current, nowMillis)
        when {
            end == null -> if (nowMillis >= current.endsAt + LATE_INPUT_MS) endRound(current) else endRoundWhenAllGuessed()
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
        context.runInBackground(work = { photos.markSeen(next.photo, people) }, then = {})
    }

    /** The players a round waits for. */
    private fun awaited(): List<Player> = players.values.filter { !it.eliminated && it.presence.isAwaited(now()) }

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

    // ── Bots ──

    inner class Bots : BotPlayer {
        override fun task(botId: ObjectId): Any? {
            val current = round ?: return null
            if (players[botId]?.eliminated != false) return null
            return if (current.end == null) current.number else "seen ${current.number}"
        }

        override fun plan(botId: ObjectId, random: Random): BotMove {
            val current = round ?: error("Only asked while a round runs")
            if (current.end != null) return BotMove(now() + BOT_LOOKS_MS) { mapOf("t" to "continue", "round" to current.number) }
            val thinking = random.humanMillis(rules.roundMillis / 3).coerceAtMost(rules.roundMillis * 9 / 10)
            val place = somewhereNear(LatLong(current.photo.photo.lat, current.photo.photo.long), random)
            return BotMove(current.startsAt + thinking) { mapOf("t" to "guess", "round" to current.number, "lat" to place.lat, "long" to place.long) }
        }

        /** A bot can't look at a photo, so it is told the place and misses it like a person would: by a share of the region's size. */
        private fun somewhereNear(place: LatLong, random: Random): LatLong {
            val share = exp(ln(BOT_TYPICAL_MISS) + random.gaussian() * BOT_MISS_SPREAD).coerceAtMost(BOT_LARGEST_MISS)
            val degrees = share * rules.region.diagonalMeters / METERS_PER_DEGREE
            val direction = random.nextDouble() * 2 * PI
            val lat = (place.lat + sin(direction) * degrees).coerceIn(-85.0, 85.0)
            val long = place.long + cos(direction) * degrees / cos(lat * PI / 180).coerceAtLeast(0.1)
            return LatLong(lat, (long + 540).mod(360.0) - 180)
        }
    }

    private fun finish() {
        val counts = !isDuel && players.size > 1 && people.size == players.size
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
        context.finish(matchEnd, scores)
    }

    /** Best first; players who are equal in everything share a place. */
    private fun standings(): List<Standing> = players.values.ranked(if (isDuel) DUEL_ORDER else POINTS_ORDER) { player, place ->
        Standing(player.hex, place, player.totalPoints, player.health.takeIf { isDuel }, player.eliminated)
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
        const val EARLY_GUESS_MS = 500L
        const val PIN_INTERVAL_MS = 200L
        const val BOT_LOOKS_MS = 3_000L

        /** Of the region's diagonal; brings about 2,200 of 5,000 points. */
        private const val BOT_TYPICAL_MISS = 0.08
        private const val BOT_MISS_SPREAD = 0.8
        private const val BOT_LARGEST_MISS = 0.4
        private const val METERS_PER_DEGREE = 111_000.0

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
