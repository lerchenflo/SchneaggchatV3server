package com.lerchenflo.schneaggchatv3server.games.live.runner

import com.lerchenflo.schneaggchatv3server.games.live.engine.Presence
import org.bson.types.ObjectId

/** One runner: the body and what the rules know about them. */
class Runner(val id: ObjectId, lane: Int, pace: RunnerPace, lanes: Int) {
    val hex: String = id.toHexString()
    val presence = Presence()
    val body = RunnerBody(lane, pace, lanes)

    var lives = LIVES
    var points = 0
        private set
    var coins = 0
    var pushes = 0
    var outAt: Long? = null

    /** The meters the pack had come when somebody joined late in this seat: with POINTS only those after it count. */
    var metresFrom = 0
    val isRunning: Boolean get() = outAt == null

    var protectedUntil = 0L

    /** Only from pushes, crashes count. */
    var pushSafeUntil = 0L
    var shieldUntil = 0L
    var magnetUntil = 0L
    var highJumpUntil = 0L

    /** With the propeller. */
    var flyUntil = 0L
        private set
    var doubleUntil = 0L
    var slowUntil = 0L

    /** SLIME or STRONG_PUSH. */
    var held: RunnerItem? = null
    var pushReadyAt = 0L

    /** Higher after every push that moved this runner: what the phone sent before counts no more. */
    var epoch = 0
    var lastMove: RunnerFrame.LastMove? = null

    /** Coins and items this runner already has, and what they already crashed into. */
    val used = HashSet<Int>()
    var hasNewCoins = false

    /** Counts twice with DOUBLE_POINTS. */
    fun earn(gained: Int, at: Long) {
        points += if (at < doubleUntil) 2 * gained else gained
    }

    fun lose(cost: Int) {
        points = maxOf(0, points - cost)
    }

    /** Both in server time, and nothing harms the runner until shortly after the landing. */
    fun fly(at: Long, until: Long, startsAt: Long) {
        body.fly(at - startsAt, until - startsAt)
        flyUntil = until
        protectedUntil = maxOf(protectedUntil, until + LANDING_SAFE_MS)
    }

    fun isFlying(at: Long): Boolean = at < flyUntil

    /** Uses the shield up. */
    fun isShielded(at: Long): Boolean = (at < shieldUntil).also { if (it) shieldUntil = 0 }

    /** Times of the match in server time: [startsAt] plus those of the body. */
    fun toFrame(startsAt: Long, now: Long) = RunnerFrame.Runner(
        userId = hex, lane = body.lane, lives = lives, points = points, coins = coins, metresFrom = metresFrom,
        stumbles = body.stumbles.map { startsAt + it }.filter { now - it < CATCH_UP_MS },
        protectedUntil = protectedUntil.takeIf { it > now },
        pushSafeUntil = pushSafeUntil.takeIf { it > now },
        shieldUntil = shieldUntil.takeIf { it > now },
        magnetUntil = magnetUntil.takeIf { it > now },
        highJumpUntil = highJumpUntil.takeIf { it > now },
        flyUntil = flyUntil.takeIf { it > now },
        doubleUntil = doubleUntil.takeIf { it > now },
        held = held, outAt = outAt, lastMove = lastMove,
    )

    companion object {
        const val LIVES = 3
    }
}
