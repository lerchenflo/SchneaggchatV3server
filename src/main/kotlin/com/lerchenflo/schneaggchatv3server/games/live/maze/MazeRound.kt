package com.lerchenflo.schneaggchatv3server.games.live.maze

import com.lerchenflo.schneaggchatv3server.games.live.walk.SnailAt
import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import com.lerchenflo.schneaggchatv3server.games.live.walk.ofSnail
import kotlin.random.Random

enum class MazeWinner { RUNNERS, GHOSTS }

enum class MazeEndReason { CLEARED, CAUGHT, TIME }

sealed interface MazeEvent {
    /** Everybody who was somewhere else before. */
    data class Moved(val at: Long, val snails: List<SnailAt>) : MazeEvent

    /** Appears at the start again at [at]. */
    data class SentHome(val actor: MazeActor, val at: Long) : MazeEvent
    data class Eaten(val runner: MazeActor, val tile: Int, val isBig: Boolean, val dotsLeft: Int) : MazeEvent
    data class Power(val until: Long) : MazeEvent

    /** [by] is null for a runner who left, [backAt] for one who is out. */
    data class Caught(val runner: MazeActor, val by: MazeActor?, val backAt: Long?) : MazeEvent
    data class GhostEaten(val ghost: MazeActor, val by: MazeActor, val backAt: Long) : MazeEvent
    data class Replaced(val ghost: MazeActor) : MazeEvent
    data class Ended(val winner: MazeWinner, val reason: MazeEndReason) : MazeEvent
}

/**
 * One round: who is where, what is eaten, who catches whom. It runs in fixed steps of [TICK_MS], so a late
 * timer changes nothing. People walk where their apps say, as far as [MazeWays] and their speed allow.
 */
class MazeRound(val actors: List<MazeActor>, val startsAt: Long, val endsAt: Long, private val random: Random) {
    private val tiles = Maze.LAYOUT.joinToString("").toCharArray()
    private var time = startsAt - TICK_MS
    private val events = mutableListOf<MazeEvent>()
    private var hasEnded = false

    private val runners = actors.filter { it.isRunner }
    private val ghosts = actors - runners.toSet()
    private val ways = MazeWays(isRunner = true)
    private var dotsLeft = tiles.count { it == Maze.DOT || it == Maze.BIG_DOT }

    /** Until then all ghosts are scared. */
    var powerUntil = 0L
        private set

    /** As it is now. */
    val maze: List<String> get() = tiles.concatToString().chunked(Maze.COLUMNS)

    /** Everything that happens until [now], in order. */
    fun advance(now: Long): List<MazeEvent> {
        while (!hasEnded && time + TICK_MS <= now) {
            time += TICK_MS
            actors.filter { it.isThere(time) }.forEach(::move)
            tellMoves()
            touch()
            checkEnd()
        }
        return events.toList().also { events.clear() }
    }

    /** False: [spot] can't be reached, the snail stays where it is. Without an effect before the start and for whoever is away. */
    fun report(actor: MazeActor, spot: Spot, now: Long): Boolean {
        if (hasEnded || now < startsAt || !actor.isThere(now)) return true
        return actor.walker.goTo(spot, millisPerTile(actor))
    }

    /** The player is gone: a runner is out, a ghost is played by the computer. */
    fun leave(actor: MazeActor) {
        if (!actor.isRunner) {
            actor.replace()
            events += MazeEvent.Replaced(actor)
        } else if (!actor.isOut) {
            actor.lives = 0
            events += MazeEvent.Caught(actor, by = null, backAt = null)
        }
    }

    // ── Moves ──

    private fun move(actor: MazeActor) {
        val isComputer = actor.userId == null
        if (isComputer) planWay(actor)
        actor.walker.walk(time, TICK_MS, millisPerTile(actor), canCatchUp = !isComputer)
        if (actor.isRunner) eat(actor, actor.tile)
    }

    private fun tellMoves() {
        val moved = actors.filter { it.isThere(time) && it.spot != it.toldSpot }
        if (moved.isEmpty()) return
        moved.forEach { it.toldSpot = it.spot }
        events += MazeEvent.Moved(time, moved.map { it.spot.ofSnail(it.id) })
    }

    /** The next tile, before the way to the last one is over. A ghost that was left between two tiles goes to the nearest one first. */
    private fun planWay(ghost: MazeActor) {
        if (ghost.walker.millisLeft(millisPerTile(ghost)) >= TICK_MS) return
        val tile = ghost.nextTile
        val target = if (tile == null) ghost.tile else neighbourFor(ghost, tile) ?: return
        ghost.nextTile = target
        check(ghost.walker.goTo(Maze.spotOf(target), millisPerTile(ghost))) { "The computer walked into a wall" }
    }

    private fun neighbourFor(ghost: MazeActor, tile: Int): Int? {
        val targets = runners.filter { it.isThere(time) && time >= it.safeUntil }.map { it.tile }
        val direction = MazeGhostBot.chooseDirection(ghost, tile, targets, isScared = time < powerUntil, random) ?: return null
        ghost.direction = direction
        return Maze.neighbour(tile, direction, isRunner = false)
    }

    private fun millisPerTile(actor: MazeActor): Long = when {
        actor.isRunner -> RUNNER_MS
        time < powerUntil -> SCARED_GHOST_MS
        else -> GHOST_MS
    }

    private fun eat(runner: MazeActor, tile: Int) {
        val isBig = tiles[tile] == Maze.BIG_DOT
        if (!isBig && tiles[tile] != Maze.DOT) return
        tiles[tile] = Maze.EMPTY
        dotsLeft--
        events += MazeEvent.Eaten(runner, tile, isBig, dotsLeft)
        if (!isBig) return
        powerUntil = time + POWER_MS
        events += MazeEvent.Power(powerUntil)
    }

    // ── Touches ──

    /** The runner's view counts: a ghost is where the runner's app shows it. */
    private fun touch() {
        for (runner in runners) for (ghost in ghosts) {
            val isTouching = runner.isThere(time) && ghost.isThere(time) && ways.distance(runner.spot, ghost.walker.shownSpot(time)) < TOUCH_DISTANCE
            when {
                !isTouching -> Unit
                time < powerUntil -> eatGhost(ghost, runner)
                time >= runner.safeUntil -> catch(runner, ghost)
            }
        }
    }

    private fun eatGhost(ghost: MazeActor, by: MazeActor) {
        val backAt = time + GHOST_AWAY_MS
        events += MazeEvent.GhostEaten(ghost, by, backAt)
        sendHome(ghost, backAt)
    }

    private fun catch(runner: MazeActor, by: MazeActor) {
        runner.lives--
        if (runner.isOut) {
            events += MazeEvent.Caught(runner, by, backAt = null)
            return
        }
        val backAt = time + RUNNER_AWAY_MS
        events += MazeEvent.Caught(runner, by, backAt)
        sendHome(runner, backAt)
        runner.safeUntil = backAt + SAFE_MS
    }

    private fun sendHome(actor: MazeActor, backAt: Long) {
        actor.sendHome(backAt)
        events += MazeEvent.SentHome(actor, backAt)
    }

    private fun checkEnd() {
        val end = when {
            dotsLeft == 0 -> MazeEvent.Ended(MazeWinner.RUNNERS, MazeEndReason.CLEARED)
            runners.all { it.isOut } -> MazeEvent.Ended(MazeWinner.GHOSTS, MazeEndReason.CAUGHT)
            time >= endsAt -> MazeEvent.Ended(MazeWinner.GHOSTS, MazeEndReason.TIME)
            else -> return
        }
        hasEnded = true
        events += end
    }

    companion object {
        const val TICK_MS = 50L
        const val LIVES = 3
        const val RUNNER_MS = 190L
        const val GHOST_MS = 200L
        const val SCARED_GHOST_MS = 320L
        const val POWER_MS = 7_000L
        const val RUNNER_AWAY_MS = 2_000L
        const val SAFE_MS = 2_000L
        const val GHOST_AWAY_MS = 3_000L

        /** In tiles. */
        const val TOUCH_DISTANCE = 0.6
    }
}
