package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.live.elements.BOX_SIZE
import com.lerchenflo.schneaggchatv3server.games.live.elements.ELEMENTS_STEP_MILLIS
import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsBox
import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsElement
import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsFigure
import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsInput
import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsLevel
import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsRun
import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsSwitchboard
import com.lerchenflo.schneaggchatv3server.games.live.elements.ElementsWorld
import com.lerchenflo.schneaggchatv3server.games.live.elements.FIGURE_WIDTH
import com.lerchenflo.schneaggchatv3server.games.live.elements.isDoorOf
import com.lerchenflo.schneaggchatv3server.games.live.elements.isGemTouchedBy
import com.lerchenflo.schneaggchatv3server.games.live.elements.isUnder
import com.lerchenflo.schneaggchatv3server.games.live.elements.turnedBy
import tools.jackson.databind.JsonNode
import kotlin.math.abs

/** A solution of a level, one line for each figure: `FIRE 0> 84>^ 200-` is the step in which it changes what it does, `<`, `>` or `-` to stand, and `^` for the jump. */
internal class ElementsProof(text: String) {
    private val changes: Map<ElementsElement, List<Pair<Int, ElementsInput>>> = text.lines().filter { it.isNotBlank() }.associate { line ->
        val words = line.trim().split(' ')
        ElementsElement.valueOf(words[0]) to words.drop(1).map(::change)
    }

    private fun change(word: String): Pair<Int, ElementsInput> {
        val step = word.takeWhile { it.isDigit() }
        return step.toInt() to ElementsInput(direction = "<->".indexOf(word[step.length]) - 1, isJumpPressed = word.endsWith('^'))
    }

    val lastStep: Int = changes.values.flatten().maxOf { it.first }

    fun inputAt(element: ElementsElement, step: Int): ElementsInput = changes[element]?.lastOrNull { it.first <= step }?.second ?: ElementsInput()

    companion object {
        fun of(level: String) = ElementsProof(checkNotNull(ElementsProof::class.java.getResource("/games/elements/$level.proof")).readText())
    }
}

/** A level with the real physics and the rules of the server, without a net in between. */
internal class ElementsTrial(private val level: ElementsLevel) {
    private val figures = level.starts.map { start -> ElementsFigure(start.element!!).apply { placeAt(start.x, start.y) } }
    private val world = ElementsWorld(level, startsAt = 0.0)
    private val board = ElementsSwitchboard(level)
    val takenGems = mutableSetOf<Int>()
    var steps = 0
        private set
    var isFinished = false
        private set
    var death: String? = null
        private set

    val millis: Double get() = steps * ELEMENTS_STEP_MILLIS

    fun placeOf(element: ElementsElement): Pair<Double, Double> = figures.single { it.element == element }.body.let { it.x to it.y }

    fun step(proof: ElementsProof) {
        val inputs = figures.associateWith { proof.inputAt(it.element, steps) }
        steps++
        world.moveMachines(millis)
        world.boxes.forEach { it.step(world) }
        figures.forEach { figure ->
            val xBefore = figure.body.x
            figure.step(world, inputs.getValue(figure))
            level.levers.forEach { lever -> lever.turnedBy(xBefore, figure.body.x, figure.body.y)?.let { board.turn(lever.id, it) } }
            takenGems += level.gemsAt(figure)
            figure.deadlyPool(level)?.let { death = "${figure.element} in $it at ${figure.body.x}, ${figure.body.y}" }
        }
        val started = board.update(millis) { button ->
            figures.any { button.isUnder(it.body.x, it.body.y, FIGURE_WIDTH) } || world.boxes.any { button.isUnder(it.body.x, it.body.y, BOX_SIZE) }
        }
        started.forEach { world.start(it, board.runOf(it)) }
        level.fans.indices.forEach { world.turnFan(it, board.isFanOn(it)) }
        isFinished = figures.all { level.hasInDoor(it) }
    }
}

private fun ElementsLevel.gemsAt(figure: ElementsFigure): List<Int> = gems.indices.filter { id ->
    val gem = gems[id]
    (gem.element == null || gem.element == figure.element) && gem.isGemTouchedBy(figure.body.x, figure.body.y)
}

private fun ElementsLevel.hasInDoor(figure: ElementsFigure): Boolean = doors.any { it.isDoorOf(figure.element, figure.body.x, figure.body.y) }

/** What the app does: moves its own figure by itself, tells the server, and follows what the server says (docs/live-elements-frames.md). */
internal class ElementsPhone(private val player: LivePlayer, private val isSlow: Boolean, private val inputAt: (levelNumber: Int, element: ElementsElement, step: Int) -> ElementsInput) {
    private class OthersPush(val at: Long, val x: Double, val y: Double)

    private var read = 0
    private var arrivedBefore = 0
    private lateinit var level: ElementsLevel
    private lateinit var world: ElementsWorld
    private lateinit var figure: ElementsFigure
    private var epoch = 0
    private var number = 0
    private var startsAt = 0L
    private var steps = 0
    private var isRunning = false
    private var isInDoor = false
    private var isDead = false
    private val gems = mutableSetOf<Int>()
    private var pushed: ElementsBox? = null
    private var pushedAt = 0L
    private var toldAt = 0L
    private var told: List<Any> = emptyList()
    private val othersPushes = mutableMapOf<String, OthersPush>()

    /** Codes of refused frames. */
    val refusals = mutableListOf<String>()

    private val places = mutableListOf<Pair<Double, Double>>()

    /** The first step in which the figure is somewhere else than without a net, or null. */
    fun firstDifference(proof: ElementsProof): Pair<Int, String>? {
        val trial = ElementsTrial(level)
        for ((step, place) in places.withIndex()) {
            trial.step(proof)
            val planned = trial.placeOf(figure.element)
            if (abs(place.first - planned.first) + abs(place.second - planned.second) > 0.6) {
                return step to "step $step ${figure.element} at %.2f/%.2f instead of %.2f/%.2f".format(place.first, place.second, planned.first, planned.second)
            }
        }
        return null
    }

    val whereItEnded: String get() {
        val boxes = world.boxes.joinToString("") { " ${it.start.id} %.2f/%.2f".format(it.body.x, it.body.y) }
        return "${figure.element}${if (isDead) " died" else ""} step $steps at %.2f/%.2f, its boxes:".format(figure.body.x, figure.body.y) + boxes
    }

    /** Called every 100 ms. A slow phone gets everything once more so late. */
    fun readFrames() {
        val frames = player.received
        val arrived = if (isSlow) arrivedBefore else frames.size
        arrivedBefore = frames.size
        while (read < arrived) frames[read++].takeIf { it.text("type") == "game" }?.get("payload")?.let(::handle)
    }

    private fun handle(frame: JsonNode) {
        when (frame.text("t")) {
            "level" -> {
                val content = frame.get("level")
                level = ElementsLevel.of(content.get("rows").toList().map { it.stringValue() }, content.get("machines").toList().map { it.stringValue() })
                number = frame.get("number").intValue()
                val element = frame.get("figures").toList().single { it.text("userId") == player.hex }.text("element")
                begin(frame, ElementsElement.valueOf(element))
            }
            "restart" -> begin(frame, figure.element)
            "machine" -> if (frame.isCurrent()) {
                val run = ElementsRun(frame.get("from").doubleValue(), frame.get("to").doubleValue(), frame.get("startedAt").longValue().toDouble())
                world.start(level.movers.indexOfFirst { it.id == frame.text("id") }, run)
            }
            "switches" -> if (frame.isCurrent()) {
                val active = frame.get("activeIds").toList().map { it.stringValue() }.toSet()
                level.fans.forEachIndexed { index, fan -> world.turnFan(index, fan.trigger.isOn(active)) }
            }
            "taken" -> if (frame.isCurrent()) gems += frame.get("id").intValue()
            "moved" -> if (frame.isCurrent()) frame.get("figures").toList().filter { it.text("userId") != player.hex && !it.get("box").isNull }.forEach { place ->
                val box = place.get("box")
                othersPushes[box.text("id")] = OthersPush(place.get("at").longValue(), box.get("x").doubleValue(), box.get("y").doubleValue())
            }
            "levelEnd", "matchEnd" -> isRunning = false
        }
    }

    private fun JsonNode.isCurrent() = get("epoch").intValue() == epoch

    private fun begin(frame: JsonNode, element: ElementsElement) {
        epoch = frame.get("epoch").intValue()
        startsAt = frame.get("startsAt").longValue()
        world = ElementsWorld(level, startsAt.toDouble())
        val start = level.starts.single { it.element == element }
        figure = ElementsFigure(element).apply { placeAt(start.x, start.y) }
        steps = 0
        places.clear()
        isRunning = true
        isInDoor = false
        isDead = false
        gems.clear()
        pushed = null
        toldAt = 0
        othersPushes.clear()
    }

    /** One step of the physics if its time has come. */
    fun stepUntil(now: Long): Boolean {
        val time = startsAt + (steps + 1) * ELEMENTS_STEP_MILLIS
        if (!isRunning || isDead || time > now) return false
        val at = time.toLong()
        val input = inputAt(number, figure.element, steps)
        steps++
        world.moveMachines(time)
        world.boxes.forEach { moveBox(it, at) }
        val xBefore = figure.body.x
        figure.step(world, input)
        places += figure.body.x to figure.body.y
        figure.body.stoppedBy?.let(world::boxOf)?.takeIf { input.direction != 0 }?.let { box ->
            pushed = box
            pushedAt = at
        }
        level.levers.forEach { lever -> lever.turnedBy(xBefore, figure.body.x, figure.body.y)?.let { tell(""""t":"lever","id":"${lever.id}","at":$at,"isOn":$it""") } }
        level.gemsAt(figure).filter { gems.add(it) }.forEach { tell(""""t":"gem","id":$it""") }
        level.hasInDoor(figure).takeIf { it != isInDoor }?.let { isInside ->
            isInDoor = isInside
            tell(""""t":"door","isInside":$isInside""")
        }
        tellPlace(at)
        figure.deadlyPool(level)?.let { pool ->
            isDead = true
            tell(""""t":"died","at":$at,"cause":"${pool.name}"""")
        }
        return true
    }

    private fun moveBox(box: ElementsBox, at: Long) {
        val push = othersPushes[box.start.id]
        val isOwn = push == null || at - push.at >= FOLLOWED_MS || box === pushed && pushedAt > push.at
        if (isOwn) box.step(world) else box.moveTo(box.body.x + (push.x - box.body.x) * APPROACH, box.body.y + (push.y - box.body.y) * APPROACH)
    }

    private fun tellPlace(at: Long) {
        val body = figure.body
        val turn = listOf(body.isGrounded, body.speedX > 0, body.speedX < 0)
        val isDue = turn != told || at - toldAt >= if (abs(body.speedX) + abs(body.speedY) > 0.1) 66 else 1_000
        if (!isDue) return
        told = turn
        toldAt = at
        val lift = level.movers.indices.find { world.solidOf(it) === body.support }?.let { "\"${level.movers[it].id}\"" }
        val box = pushed?.takeIf { at - pushedAt < 1_500 }?.let { """{"id":"${it.start.id}","x":${it.body.x},"y":${it.body.y}}""" }
        tell(""""t":"moves","at":$at,"x":${body.x},"y":${body.y},"vx":${body.speedX},"vy":${body.speedY},"isGrounded":${body.isGrounded},"onLift":$lift,"box":$box""")
    }

    private fun tell(fields: String) {
        player.game("""{"epoch":$epoch,$fields}""")?.let { refusals += it }
    }

    private fun JsonNode.text(name: String): String = get(name).stringValue()

    private companion object {
        const val FOLLOWED_MS = 350
        const val APPROACH = 0.15
    }
}
