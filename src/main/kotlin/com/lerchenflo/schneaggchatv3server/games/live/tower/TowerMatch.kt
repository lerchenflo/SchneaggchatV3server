package com.lerchenflo.schneaggchatv3server.games.live.tower

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotMove
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotPlayer
import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.engine.gaussian
import com.lerchenflo.schneaggchatv3server.games.live.engine.ranked
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import com.lerchenflo.schneaggchatv3server.games.live.tower.TowerFrame.Standing
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/**
 * Everybody builds the same tower, one block each in turn. Whoever misses knocks it over, and
 * everybody sees who it was.
 *
 * Fair with different connections: where the bar was on the player's screen counts, not where it is
 * when the message arrives. A drop may have been on its way for at most [LINE_CREDIT_MS].
 */
class TowerMatch(
    private val context: LiveGameContext,
    /** In the order they build. */
    playerIds: List<ObjectId>,
    private val startSpeed: Double,
    private val towers: Int,
    private val turnMillis: Long,
    private val now: () -> Long,
) : LiveGame {

    private class Player(val id: ObjectId) {
        val hex: String = id.toHexString()
        val presence = Presence()
        val isConnected: Boolean get() = presence.goneSince == null
        var falls = 0
        var perfects = 0
        var blocks = 0
    }

    private class Turn(val number: Int, val player: Player, val bar: SlidingBar, val startsAt: Long, val endsAt: Long)

    private val players = playerIds.map(::Player)
    private var tower = Tower(startSpeed)

    /** Null while everybody looks at the fallen tower. */
    private var turn: Turn? = null
    private var turnNumber = 0
    private var nextPlayer = 0
    private var lastFall: TowerFrame.Fallen? = null
    private val results = mutableListOf<TowerFrame.TowerResult>()

    override val tickMillis = 50L
    override val botPlayer = Bots()

    override fun start() = startTower(FIRST_TURN_MS)

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val player = players.find { it.id == userId } ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "drop" -> drop(player, fields.int("turn"), fields.int("slideMillis").toLong())
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    private fun drop(player: Player, number: Int, claimedSlide: Long) {
        val current = turn
        val time = now()
        if (current == null || current.player !== player || current.number != number || time < current.startsAt) {
            return context.sendError(player.id, NOT_YOUR_TURN, "Not your turn")
        }
        val arrivedAfter = time - current.startsAt
        val slide = claimedSlide.coerceIn(arrivedAfter - LINE_CREDIT_MS, arrivedAfter).coerceIn(0, turnMillis)
        land(current, slide, isTooSlow = false)
    }

    // ── Connections ──

    override fun onDisconnect(userId: ObjectId) {
        players.find { it.id == userId }?.presence?.lost(now())
    }

    override fun onLeave(userId: ObjectId) {
        players.find { it.id == userId }?.presence?.left(now())
    }

    override fun onArrive(userId: ObjectId) {
        players.find { it.id == userId }?.presence?.back()
        val snapshot = TowerFrame.Snapshot(
            tower = towerNumber,
            towers = towers,
            order = order(),
            blocks = tower.blocks,
            bar = turn?.let(::barFrame),
            standings = standings(),
            lastFall = lastFall,
        )
        context.send(userId, snapshot)
    }

    override val botSeats: List<BotSeat> get() = context.botSeats(players.sortedWith(ORDER).map { it.id })

    /** The new player gets the bar from its start. */
    override fun onSeatTaken(userId: ObjectId) {
        turn?.takeIf { it.player.id == userId }?.let { slide(it.player, TURN_LEAD_MS) }
    }

    // ── Turns ──

    override fun tick(nowMillis: Long) {
        val current = turn ?: return if (nowMillis >= (lastFall?.nextAt ?: Long.MAX_VALUE)) startTower(TURN_LEAD_MS) else Unit
        val isTimeUp = nowMillis >= current.endsAt + LINE_CREDIT_MS
        when {
            // A lost connection is nobody's fault, as long as somebody else can go on
            players.any { it.isConnected } && (!current.player.presence.isAwaited(nowMillis) || isTimeUp && !current.player.isConnected) -> startTurn(TURN_LEAD_MS)
            isTimeUp -> land(current, turnMillis, isTooSlow = true)
        }
    }

    private val towerNumber: Int get() = if (turn == null) results.size else results.size + 1

    private fun startTower(leadMillis: Long) {
        tower = Tower(startSpeed)
        context.broadcast(TowerFrame.TowerStart(results.size + 1, towers, order(), tower.blocks))
        startTurn(leadMillis)
    }

    private fun startTurn(leadMillis: Long) = slide(choosePlayer(), leadMillis)

    private fun slide(player: Player, leadMillis: Long) {
        val startsAt = now() + leadMillis
        val next = Turn(++turnNumber, player, tower.nextBar, startsAt, startsAt + turnMillis)
        turn = next
        context.broadcast(TowerFrame.NextBar(towerNumber, barFrame(next)))
    }

    /** The next in order who is there; with nobody there simply the next one. */
    private fun choosePlayer(): Player {
        val inOrder = players.indices.map { (nextPlayer + it) % players.size }
        val chosen = inOrder.firstOrNull { players[it].isConnected } ?: inOrder.first()
        nextPlayer = (chosen + 1) % players.size
        return players[chosen]
    }

    private fun land(current: Turn, slideMillis: Long, isTooSlow: Boolean) {
        val position = current.bar.positionAt(slideMillis)
        val built = tower.place(current.player.hex, position) ?: return fall(current, position, isTooSlow)
        val block = built.blocks.last()
        tower = built
        current.player.blocks++
        if (block.isPerfect) current.player.perfects++
        context.broadcast(TowerFrame.Placed(towerNumber, current.number, block, position))
        startTurn(TURN_LEAD_MS)
    }

    private fun fall(current: Turn, position: Double, isTooSlow: Boolean) {
        current.player.falls++
        results += TowerFrame.TowerResult(tower.height, current.player.hex)
        turn = null
        val isLast = results.size == towers
        val fallen = TowerFrame.Fallen(
            tower = results.size,
            turn = current.number,
            userId = current.player.hex,
            droppedPosition = position,
            height = tower.height,
            isTooSlow = isTooSlow,
            standings = standings(),
            nextAt = if (isLast) null else now() + FALLEN_MS,
        )
        lastFall = fallen
        context.broadcast(fallen)
        if (isLast) finish()
    }

    private fun finish() {
        val standings = standings()
        val winners = standings.filter { it.place == 1 }.map { it.userId }
        val matchEnd = TowerFrame.MatchEnd(winners, standings, results.toList())
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    // ── Bots ──

    inner class Bots : BotPlayer {
        override fun task(botId: ObjectId): Any? = turn?.takeIf { it.player.id == botId }?.number

        /** Waits until the bar is over the tower for the second or third time, and lets go a bit too early or too late. */
        override fun plan(botId: ObjectId, random: Random): BotMove? {
            val current = turn ?: return null
            val target = tower.blocks.last().startOn(current.bar.axis)
            val chances = (0..turnMillis - BOT_STEP_MS step BOT_STEP_MS).filter { slide ->
                (current.bar.positionAt(slide) - target) * (current.bar.positionAt(slide + BOT_STEP_MS) - target) <= 0
            }
            val aim = chances.filter { it >= BOT_FIRST_LOOK_MS }.take(BOT_CHANCES).ifEmpty { chances }.ifEmpty { listOf(turnMillis / 2) }.random(random)
            val slide = (aim + (random.gaussian() * BOT_MISS_MS).toLong()).coerceIn(0, turnMillis)
            return BotMove(current.startsAt + slide) { mapOf("t" to "drop", "turn" to current.number, "slideMillis" to slide) }
        }
    }

    // ── Frames ──

    private fun order(): List<String> = players.map { it.hex }

    private fun barFrame(of: Turn) = TowerFrame.Bar(
        turn = of.number,
        userId = of.player.hex,
        axis = of.bar.axis,
        width = of.bar.width,
        depth = of.bar.depth,
        speed = of.bar.speed,
        fromEnd = of.bar.fromEnd,
        startsAt = of.startsAt,
        endsAt = of.endsAt,
    )

    private fun standings(): List<Standing> =
        players.ranked(ORDER) { player, place -> Standing(player.hex, place, player.falls, player.perfects, player.blocks) }

    companion object {
        const val FIRST_TURN_MS = 3_000L

        /** From the last block to the moment the next bar slides. */
        const val TURN_LEAD_MS = 800L

        /** Time to look at the fallen tower and at whose fault it was. */
        const val FALLEN_MS = 4_000L
        const val LINE_CREDIT_MS = 800L

        const val NOT_YOUR_TURN = "NOT_YOUR_TURN"

        private const val BOT_STEP_MS = 10L
        private const val BOT_FIRST_LOOK_MS = 700L
        private const val BOT_CHANCES = 2

        /** How far off a bot lets go, two times out of three. */
        private const val BOT_MISS_MS = 45.0

        private val ORDER = compareBy<Player> { it.falls }.thenByDescending { it.perfects }.thenByDescending { it.blocks }
    }
}
