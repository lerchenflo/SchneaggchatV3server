package com.lerchenflo.schneaggchatv3server.games.live.maze

import kotlin.random.Random

enum class MazeWinner { RUNNERS, GHOSTS }

enum class MazeEndReason { CLEARED, CAUGHT, TIME }

sealed interface MazeEvent {
    data class Stepped(val step: MazeStep) : MazeEvent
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
 * timer changes nothing. Every step is planned [LEAD_MS] before the one before it ends, and never changed after.
 */
class MazeRound(val actors: List<MazeActor>, val startsAt: Long, val endsAt: Long, private val random: Random) {
    private val tiles = Maze.LAYOUT.joinToString("").toCharArray()
    private var time = startsAt - LEAD_MS - TICK_MS
    private val events = mutableListOf<MazeEvent>()
    private var hasEnded = false

    private val runners = actors.filter { it.isRunner }
    private val ghosts = actors - runners.toSet()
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
            actors.filterNot { it.isOut }.forEach(::move)
            if (time >= startsAt) touch()
            checkEnd()
        }
        return events.toList().also { events.clear() }
    }

    fun turn(actor: MazeActor, direction: MazeDirection) {
        actor.wanted = direction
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
        if (actor.next == null && time >= actor.step.endsAt - LEAD_MS) plan(actor)
        val next = actor.next ?: return
        if (time < next.at) return
        actor.step = next
        actor.next = null
        if (actor.isRunner) eat(actor, next.from)
    }

    /** Who stands still is only told once. */
    private fun plan(actor: MazeActor) {
        val tile = actor.step.to
        val at = maxOf(actor.step.endsAt, time)
        val direction = chooseDirection(actor, tile)
        val target = direction?.let { Maze.neighbour(tile, it, actor.isRunner) }
        val next = when {
            target != null -> MazeStep(actor.id, tile, target, at, millisOf(actor, at), Maze.isWrap(tile, target))
            actor.step.from != actor.step.to -> actor.standing(tile, at)
            else -> return
        }
        direction?.let { actor.direction = it }
        actor.next = next
        events += MazeEvent.Stepped(next)
    }

    private fun chooseDirection(actor: MazeActor, tile: Int): MazeDirection? {
        if (actor.userId == null) {
            val targets = runners.filter { it.isThere(time) && time >= it.safeUntil }.map { it.step.to }
            return MazeGhostBot.chooseDirection(actor, tile, targets, isScared = time < powerUntil, random)
        }
        val wanted = actor.wanted?.takeIf { Maze.neighbour(tile, it, actor.isRunner) != null }
        if (wanted != null) actor.wanted = null
        return wanted ?: actor.direction.takeIf { Maze.neighbour(tile, it, actor.isRunner) != null }
    }

    private fun millisOf(actor: MazeActor, at: Long): Long = when {
        actor.isRunner -> RUNNER_MS
        at < powerUntil -> SCARED_GHOST_MS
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

    private fun touch() {
        for (runner in runners) for (ghost in ghosts) {
            val isTouching = runner.isThere(time) && ghost.isThere(time) && runner.distanceTo(ghost, time) < TOUCH_DISTANCE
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
        events += MazeEvent.Stepped(ghost.sendHome(backAt))
    }

    private fun catch(runner: MazeActor, by: MazeActor) {
        runner.lives--
        if (runner.isOut) {
            events += MazeEvent.Caught(runner, by, backAt = null)
            return
        }
        val backAt = time + RUNNER_AWAY_MS
        events += MazeEvent.Caught(runner, by, backAt)
        events += MazeEvent.Stepped(runner.sendHome(backAt))
        runner.safeUntil = backAt + SAFE_MS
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
        const val LEAD_MS = 100L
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
