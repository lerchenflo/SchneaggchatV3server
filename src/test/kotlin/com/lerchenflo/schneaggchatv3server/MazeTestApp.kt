package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.maze.Maze
import com.lerchenflo.schneaggchatv3server.games.live.maze.MazeDirection
import com.lerchenflo.schneaggchatv3server.games.live.walk.Spot
import tools.jackson.databind.JsonNode
import kotlin.random.Random

/** Walks through the maze at random like the app does: by itself, and tells the server where it is. */
internal class MazeTestApp(private val player: LivePlayer, private val world: LiveWorld, private val random: Random) {
    private var read = 0
    private var actorId = -1
    private var isRunner = true
    private var powerUntil = 0L
    private var putNumber = 0
    private var startsAt = Long.MAX_VALUE
    private var spot = Spot(0.0, 0.0)
    private var nextTile = 0

    /** Reads what has arrived, walks for [millis] and reports. */
    fun walk(millis: Long) {
        readFrames()
        if (world.time < startsAt) return
        var left = millis.toDouble() / millisPerTile()
        while (left > 0) {
            val target = Maze.spotOf(nextTile)
            val distance = maxOf(kotlin.math.abs(target.x - spot.x), kotlin.math.abs(target.y - spot.y))
            if (distance > left) {
                spot = Spot(spot.x + (target.x - spot.x) / distance * left, spot.y + (target.y - spot.y) / distance * left)
                left = 0.0
            } else {
                spot = target
                left -= distance
                nextTile = MazeDirection.entries.mapNotNull { Maze.neighbour(nextTile, it, isRunner) }.filterNot { Maze.isWrap(nextTile, it) }.random(random)
            }
        }
        report(spot.x, spot.y)
    }

    fun report(x: Double, y: Double, number: Int = putNumber): String? = player.game("""{"t":"move","x":$x,"y":$y,"put":$number}""")

    fun readFrames() {
        val frames = player.received
        while (read < frames.size) frames[read++].takeIf { it.get("type").stringValue() == "game" }?.let { take(it.get("payload")) }
    }

    private fun take(frame: JsonNode) {
        when (frame.get("t").stringValue()) {
            "roundStart", "snapshot" -> {
                val own = frame.get("actors").toList().find { actor -> actor.get("userId").let { !it.isNull && it.stringValue() == player.hex } } ?: return
                actorId = own.get("id").intValue()
                isRunner = own.get("isRunner").booleanValue()
                startsAt = Long.MAX_VALUE
            }
            "power" -> powerUntil = frame.get("until").longValue()
            "caught" -> if (frame.get("id").intValue() == actorId) startsAt = Long.MAX_VALUE
            "roundEnd" -> startsAt = Long.MAX_VALUE
            "put" -> {
                putNumber = frame.get("number").intValue()
                spot = Spot(frame.get("x").doubleValue(), frame.get("y").doubleValue())
                nextTile = Maze.tileOf(spot)
                startsAt = frame.get("at").longValue()
            }
        }
    }

    private fun millisPerTile(): Long = when {
        isRunner -> 190
        world.time < powerUntil -> 320
        else -> 200
    }
}
