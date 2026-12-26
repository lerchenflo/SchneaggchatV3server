package com.lerchenflo.schneaggchatv3server.games.live.maze

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import com.lerchenflo.schneaggchatv3server.games.live.engine.ranked
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.ErrorCode
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import com.lerchenflo.schneaggchatv3server.games.live.protocol.refuse
import com.lerchenflo.schneaggchatv3server.games.live.walk.PositionsFrame
import com.lerchenflo.schneaggchatv3server.games.live.walk.PutFrame
import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import com.lerchenflo.schneaggchatv3server.games.live.walk.rounded
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode
import kotlin.random.Random

data class MazeSetup(val runners: Int, val rounds: Int, val roundMillis: Long, val fillWithBots: Boolean)

/** Rounds in the maze with changing roles. What happens in a round is in [MazeRound]; this has the players, the points and the frames. */
class MazeMatch(
    private val context: LiveGameContext,
    playerIds: List<ObjectId>,
    private val setup: MazeSetup,
    private val random: Random,
    private val now: () -> Long,
) : LiveGame {

    private class Player(val id: ObjectId) {
        val hex: String = id.toHexString()
        val presence = Presence()
        var points = 0
        var gained = 0
        var dots = 0
        var catches = 0

        /** Rounds as a runner. */
        var runs = 0

        /** In this round; null when it began without this player or goes on without them. */
        var actor: MazeActor? = null

        fun score(gain: Int) {
            points += gain
            gained += gain
        }
    }

    /** In a random order: it says who runs first. */
    private val players = playerIds.shuffled(random).map(::Player).toMutableList()
    private lateinit var round: MazeRound
    private var roundNumber = 0
    private var lastPutNumber = 0
    private var lastRoundEnd: MazeFrame.RoundEnd? = null
    private val isRoundOver: Boolean get() = lastRoundEnd?.round == roundNumber

    override val tickMillis = MazeRound.TICK_MS

    override fun start() = startRound()

    // ── Input ──

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val player = playerOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        when (fields.string("t")) {
            "move" -> move(player, Spot(fields.double("x"), fields.double("y")), fields.int("put"))
            else -> refuse(ErrorCode.BAD_MESSAGE, "Unknown game frame")
        }
    }

    /** Moves from before the newest [put] were still on the way. */
    private fun move(player: Player, spot: Spot, putNumber: Int) {
        val actor = player.actor ?: return
        if (isRoundOver || putNumber != actor.putNumber) return
        if (!round.report(actor, spot, now())) put(actor, now())
    }

    /** Tells the player that the server has decided where the snail is. */
    private fun put(actor: MazeActor, at: Long) {
        actor.putNumber = ++lastPutNumber
        sendPut(actor, at)
    }

    private fun sendPut(actor: MazeActor, at: Long) {
        val player = playerOf(actor) ?: return
        val (x, y) = actor.walker.goal.rounded()
        context.send(player.id, PutFrame(actor.putNumber, x, y, at))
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
        context.send(userId, snapshot())
        // With the number it already has: an app that was there all the time goes on walking
        player?.actor?.takeUnless { it.isOut || isRoundOver }?.let { sendPut(it, maxOf(now(), round.startsAt, it.awayUntil)) }
    }

    /** Computer ghosts have no points, so whoever takes one begins with none. */
    override val botSeats: List<BotSeat> get() = round.actors.filter { !it.isRunner && it.userId == null }.map { ghost ->
        BotSeat { userId ->
            ghost.takeOver(userId.toHexString())
            ghost.putNumber = ++lastPutNumber
            players += Player(userId).also { it.actor = ghost }
        }
    }

    /** After a round there are no ghosts to take until the next one begins. */
    override val canTakeSeatNow: Boolean get() = !isRoundOver

    // ── Rounds ──

    override fun tick(nowMillis: Long) {
        if (isRoundOver) {
            if (nowMillis >= (lastRoundEnd?.nextAt ?: return)) startRound()
            return
        }
        players.filter { it.actor != null && !it.presence.isAwaited(nowMillis) }.forEach { player ->
            player.actor?.let(round::leave)
            player.actor = null
        }
        round.advance(nowMillis).forEach(::report)
    }

    private fun startRound() {
        roundNumber++
        val startsAt = now() + LEAD_MS
        round = MazeRound(castActors(), startsAt, startsAt + setup.roundMillis, random)
        context.broadcast(
            MazeFrame.RoundStart(
                roundNumber, setup.rounds, round.startsAt, round.endsAt, Maze.COLUMNS, round.maze, MazeRound.LIVES, actorFrames(), scores(),
            ),
        )
        round.actors.forEach { put(it, round.startsAt) }
    }

    /** Whoever has run the least runs. Players who are gone get no actor. */
    private fun castActors(): List<MazeActor> {
        players.forEach {
            it.gained = 0
            it.actor = null
        }
        val present = players.filter { it.presence.isAwaited(now()) }.ifEmpty { players }
        val runners = present.sortedBy { it.runs }.take(setup.runners.coerceIn(1, maxOf(1, present.size - 1)))
        runners.forEach { it.runs++ }
        val ghosts = present - runners.toSet()
        val bots = (if (setup.fillWithBots) GHOSTS_WITH_BOTS else 1) - ghosts.size
        val runnerActors = runners.mapIndexed { index, player -> MazeActor(index, player.hex, isRunner = true, Maze.RUNNER_STARTS[index]).also { player.actor = it } }
        val ghostActors = (ghosts + List(bots.coerceAtLeast(0)) { null }).mapIndexed { index, player ->
            val actor = MazeActor(runners.size + index, player?.hex, isRunner = false, Maze.HOUSE[index % Maze.HOUSE.size])
            player?.actor = actor
            actor
        }
        return runnerActors + ghostActors
    }

    private fun report(event: MazeEvent) = when (event) {
        is MazeEvent.Moved -> context.broadcast(PositionsFrame(event.at, event.snails))
        is MazeEvent.SentHome -> put(event.actor, event.at)
        is MazeEvent.Eaten -> {
            playerOf(event.runner)?.let {
                it.dots++
                it.score(if (event.isBig) BIG_DOT_POINTS else DOT_POINTS)
            }
            context.broadcast(MazeFrame.Eaten(event.runner.id, event.tile, event.isBig, event.dotsLeft))
        }
        is MazeEvent.Power -> context.broadcast(MazeFrame.Power(event.until))
        is MazeEvent.Caught -> {
            event.by?.let(::playerOf)?.let {
                it.catches++
                it.score(CATCH_POINTS)
            }
            context.broadcast(MazeFrame.Caught(event.runner.id, event.by?.id, event.runner.lives, event.backAt))
        }
        is MazeEvent.GhostEaten -> {
            playerOf(event.by)?.score(GHOST_POINTS)
            context.broadcast(MazeFrame.GhostEaten(event.ghost.id, event.by.id, event.backAt))
        }
        is MazeEvent.Replaced -> context.broadcast(MazeFrame.Replaced(event.ghost.id))
        is MazeEvent.Ended -> endRound(event)
    }

    /** The whole side gets the points for winning, also a runner who is out. */
    private fun endRound(end: MazeEvent.Ended) {
        players.filter { it.actor?.isRunner == (end.winner == MazeWinner.RUNNERS) }.forEach { it.score(WIN_POINTS) }
        val isLast = roundNumber == setup.rounds
        val roundEnd = MazeFrame.RoundEnd(
            round = roundNumber,
            winner = end.winner,
            reason = end.reason,
            scores = players.map { MazeFrame.GainedScore(it.hex, it.points, it.gained) },
            nextAt = if (isLast) null else now() + PAUSE_MS,
        )
        lastRoundEnd = roundEnd
        context.broadcast(roundEnd)
        if (isLast) finish()
    }

    private fun finish() {
        val standings = players.ranked(compareByDescending { it.points }) { player, place -> MazeFrame.Standing(player.hex, place, player.points, player.dots, player.catches) }
        val winners = standings.filter { it.place == 1 && it.points > 0 }.map { it.userId }
        val matchEnd = MazeFrame.MatchEnd(winners, standings)
        context.finish(matchEnd, matchEnd.winnerIds)
    }

    // ── Frames ──

    private fun playerOf(userId: ObjectId): Player? = players.find { it.id == userId }

    private fun playerOf(actor: MazeActor): Player? = players.find { it.actor === actor }

    private fun scores(): List<MazeFrame.Score> = players.map { MazeFrame.Score(it.hex, it.points) }

    private fun actorFrames(): List<MazeFrame.Actor> = round.actors.map { actor ->
        val (x, y) = actor.spot.rounded()
        MazeFrame.Actor(actor.id, actor.userId, actor.isRunner, x, y)
    }

    private fun snapshot(): MazeFrame.Snapshot {
        val time = now()
        val runners = round.actors.filter { it.isRunner }
        return MazeFrame.Snapshot(
            round = roundNumber,
            rounds = setup.rounds,
            startsAt = round.startsAt,
            endsAt = round.endsAt,
            columns = Maze.COLUMNS,
            maze = round.maze,
            lives = MazeRound.LIVES,
            actors = actorFrames(),
            scores = scores(),
            powerUntil = round.powerUntil.takeIf { it > time },
            livesById = runners.associate { it.id to it.lives },
            outIds = runners.filter { it.isOut }.map { it.id },
            backAtById = round.actors.filter { !it.isOut && it.awayUntil > time }.associate { it.id to it.awayUntil },
            lastRoundEnd = lastRoundEnd,
        )
    }

    companion object {
        const val LEAD_MS = 3_000L
        const val PAUSE_MS = 6_000L

        /** With computer ghosts there are at least this many. */
        const val GHOSTS_WITH_BOTS = 4

        const val DOT_POINTS = 1
        const val BIG_DOT_POINTS = 5
        const val GHOST_POINTS = 10
        const val CATCH_POINTS = 15
        const val WIN_POINTS = 20
    }
}
