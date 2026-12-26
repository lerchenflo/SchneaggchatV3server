package com.lerchenflo.schneaggchatv3server.games.live.elements

import com.lerchenflo.schneaggchatv3server.games.live.engine.BotSeat
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGame
import com.lerchenflo.schneaggchatv3server.games.live.engine.LiveGameContext
import com.lerchenflo.schneaggchatv3server.games.live.engine.refuseSpectator
import com.lerchenflo.schneaggchatv3server.games.live.protocol.FrameFields
import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode

/** One team on a journey, or two that race through the same levels, each in a world of its own. */
class ElementsMatch(
    private val context: LiveGameContext,
    seatsOfTeams: List<List<ElementsSeat>>,
    journey: List<ElementsLevelFile>,
    isRespawning: Boolean,
    private val now: () -> Long,
) : LiveGame, ElementsTeam.Outlet {

    private class Verdict(val winner: ElementsTeam?, val shownAt: Long)

    private val teams = seatsOfTeams.mapIndexed { index, seats -> ElementsTeam(index, seats, journey, isRespawning, outlet = this, now) }
    private val mode = if (teams.size > 1) ElementsMode.RACE else ElementsMode.TOGETHER
    private var verdict: Verdict? = null

    override val tickMillis = 50L

    override fun start() = teams.forEach { it.nextLevel() }

    override fun tick(nowMillis: Long) {
        val decided = verdict
        when {
            decided == null -> {
                teams.forEach { it.tick() }
                verdict = judge()
            }
            nowMillis >= decided.shownAt -> finish(decided.winner)
        }
    }

    private fun judge(): Verdict? {
        // Two at once are through in the same tick, then the stars decide
        val through = teams.filter { it.isThrough }.maxByOrNull { it.stars }
        val stillIn = teams.filterNot { it.isOut || mode == ElementsMode.RACE && isAbandoned(it) }
        return when {
            through != null -> Verdict(through, shownAt = now() + LAST_STARS_MS)
            stillIn.isEmpty() -> Verdict(null, shownAt = now())
            stillIn.size < teams.size -> Verdict(stillIn.single(), shownAt = now())
            else -> null
        }
    }

    private fun isAbandoned(team: ElementsTeam): Boolean = team.seats.all { it.isStone(now()) }

    private fun finish(winner: ElementsTeam?) {
        // Together everybody has to finish every level, in the race it is enough to be first
        val hasWon = winner != null && (mode == ElementsMode.RACE || winner.scores.none { it.isSkipped })
        val winnerIds = if (hasWon) winner.seats.filterNot { it.isStone(now()) }.map { it.hex } else emptyList()
        val matchEnd = ElementsFrame.MatchEnd(
            winnerIds = winnerIds,
            levels = (winner ?: teams.first()).scores.map { ElementsFrame.LevelResult(it.number, it.stars, it.millis, it.deaths) },
            teams = teams.map { team -> ElementsFrame.TeamResult(team.index, team.seats.map { it.hex }, levels = team.scores.count { !it.isSkipped }, stars = team.stars) },
        )
        context.finish(matchEnd, winnerIds)
    }

    override fun onInput(userId: ObjectId, payload: JsonNode) {
        val seat = seatOf(userId) ?: return context.refuseSpectator(userId)
        val fields = FrameFields(payload)
        val type = fields.string("t")
        if (verdict == null) teamOf(seat).onInput(seat, type, fields)
    }

    private fun seatOf(userId: ObjectId): ElementsSeat? = teams.firstNotNullOfOrNull { team -> team.seats.find { it.userId == userId } }

    private fun teamOf(seat: ElementsSeat): ElementsTeam = teams.first { seat in it.seats }

    // ── What the teams tell ──

    /** Who watches sees the first team. */
    private fun shownTeam(userId: ObjectId): ElementsTeam = seatOf(userId)?.let(::teamOf) ?: teams.first()

    override fun tell(team: ElementsTeam, frame: ElementsFrame) = context.broadcastTo(frame) { shownTeam(it) === team }

    override fun tellEverybody(frame: ElementsFrame) = context.broadcast(frame)

    override fun refuse(seat: ElementsSeat, message: String) = context.sendError(seat.userId, OUT_OF_REACH, message)

    override fun levelFrame(team: ElementsTeam) = ElementsFrame.Level(
        epoch = team.epoch,
        number = team.number,
        levels = team.levelCount,
        startsAt = team.startsAt,
        level = team.file.let { ElementsFrame.LevelContent(it.name, it.rows, it.machines) },
        figures = teams.flatMap { all -> all.seats.map { ElementsFrame.Figure(it.hex, it.element, all.index) } },
        targetSeconds = team.file.targetSeconds,
        mode = mode,
        team = team.index,
        isRespawning = team.isRespawning,
        penaltyMillis = team.penaltyMillis,
        progress = progress(),
    )

    private fun progress(): List<ElementsFrame.TeamProgress> =
        if (mode == ElementsMode.RACE) teams.map { ElementsFrame.TeamProgress(it.index, number = it.scores.size, stars = it.stars) } else emptyList()

    override fun onLevelEnd(team: ElementsTeam) {
        if (mode == ElementsMode.RACE) context.broadcast(ElementsFrame.Progress(progress()))
    }

    /** In the race a team can't get ahead of the other one by skipping. */
    override fun maySkip(team: ElementsTeam): Boolean = teams.all { it === team || it.scores.size > team.scores.size }

    // ── Coming and going ──

    override fun onDisconnect(userId: ObjectId) {
        seatOf(userId)?.lost(now())
    }

    override fun onLeave(userId: ObjectId) {
        seatOf(userId)?.left(now())
    }

    override fun onArrive(userId: ObjectId) {
        seatOf(userId)?.back()
        context.send(userId, shownTeam(userId).snapshot())
    }

    override fun isOut(userId: ObjectId): Boolean = seatOf(userId) == null

    /** Stones wait for somebody who plays on with them. */
    override val botSeats: List<BotSeat>
        get() = if (verdict != null) emptyList() else teams.flatMap { team ->
            val (gone, there) = team.seats.partition { it.isStone(now()) }
            gone.map { seat -> BotSeat(team.index.takeIf { mode == ElementsMode.RACE }, peopleInTeam = there.size) { seat.userId = it } }
        }

    override fun onSeatTaken(userId: ObjectId) {
        val seat = seatOf(userId) ?: return
        seat.back()
        // What the player before wanted
        seat.wantsAgain = false
        seat.givesUp = false
    }

    private companion object {
        const val OUT_OF_REACH = "OUT_OF_REACH"

        /** The stars of the last level, before the end of the match covers them. */
        const val LAST_STARS_MS = 3_000L
    }
}
