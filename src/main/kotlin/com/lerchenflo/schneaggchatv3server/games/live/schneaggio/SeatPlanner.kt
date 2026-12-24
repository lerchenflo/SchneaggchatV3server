package com.lerchenflo.schneaggchatv3server.games.live.schneaggio

import kotlin.random.Random

/** A human who wants to play. [team] is only set when teams are picked by hand. */
data class IoHuman(val userId: String, val team: Int? = null)

/** One place in a round: a human, or a bot when [userId] is null. */
data class IoSeat(val userId: String?, val team: Int)

enum class SeatProblem { TOO_MANY_PLAYERS, NOT_ENOUGH_PLAYERS, UNKNOWN_TEAM }

/** Spreads humans over teams and fills up with bots. */
object SeatPlanner {

    /** Why these humans can't start with these settings; null when they can. */
    fun problem(humans: List<IoHuman>, settings: IoSettings): SeatProblem? = when {
        humans.isEmpty() -> SeatProblem.NOT_ENOUGH_PLAYERS
        settings.mode == IoMode.SOLO -> soloProblem(humans, settings)
        else -> teamProblem(humans, settings)
    }

    fun botCount(humans: List<IoHuman>, settings: IoSettings): Int = when {
        settings.bots == 0 -> 0
        settings.mode == IoMode.SOLO -> minOf(settings.bots, IoTuning.MAX_SLOTS - humans.size)
        else -> settings.teamCount * teamSize(humans, settings) - humans.size
    }

    /** Seats sorted by team. Only call it when [problem] is null. */
    fun plan(humans: List<IoHuman>, settings: IoSettings, seed: Long): List<IoSeat> {
        val problem = problem(humans, settings)
        require(problem == null) { "These players can't start: $problem" }
        val random = Random(seed)
        return if (settings.mode == IoMode.SOLO) planSolo(humans, settings, random) else planTeams(humans, settings, random)
    }

    /** How many snails fit into one team. */
    fun teamCap(teamCount: Int): Int = if (teamCount == 2) 4 else 2

    private fun soloProblem(humans: List<IoHuman>, settings: IoSettings): SeatProblem? = when {
        humans.size > IoTuning.MAX_SLOTS -> SeatProblem.TOO_MANY_PLAYERS
        humans.size + settings.bots < IoTuning.MIN_SLOTS -> SeatProblem.NOT_ENOUGH_PLAYERS
        else -> null
    }

    private fun teamProblem(humans: List<IoHuman>, settings: IoSettings): SeatProblem? {
        val picks = pickCounts(humans)
        val cap = teamCap(settings.teamCount)
        val unpicked = humans.size - picks.values.sum()
        val emptyTeams = settings.teamCount - picks.size
        return when {
            picks.keys.any { it !in 0 until settings.teamCount } -> SeatProblem.UNKNOWN_TEAM
            humans.size > settings.teamCount * cap || picks.values.any { it > cap } -> SeatProblem.TOO_MANY_PLAYERS
            settings.bots == 0 && unpicked < emptyTeams -> SeatProblem.NOT_ENOUGH_PLAYERS
            else -> null
        }
    }

    private fun planSolo(humans: List<IoHuman>, settings: IoSettings, random: Random): List<IoSeat> {
        val userIds = humans.map { it.userId } + List(botCount(humans, settings)) { null }
        return userIds.shuffled(random).mapIndexed { index, userId -> IoSeat(userId, team = index) }
    }

    private fun planTeams(humans: List<IoHuman>, settings: IoSettings, random: Random): List<IoSeat> {
        val (picked, unpicked) = humans.partition { it.team != null }
        val teams = List(settings.teamCount) { team -> picked.filter { it.team == team }.mapTo(mutableListOf<String?>()) { it.userId } }
        unpicked.shuffled(random).forEach { human -> teams.shuffled(random).minBy { it.size }.add(human.userId) }
        if (settings.bots > 0) {
            val size = teamSize(humans, settings)
            teams.forEach { team -> repeat(size - team.size) { team.add(null) } }
        }
        return teams.flatMapIndexed { team, userIds -> userIds.map { IoSeat(it, team) } }
    }

    /** All teams get the same size: at most the wanted bots, and more only when the people alone don't fill the teams evenly. */
    private fun teamSize(humans: List<IoHuman>, settings: IoSettings): Int {
        val withBots = ((humans.size + settings.bots) / settings.teamCount).coerceAtMost(teamCap(settings.teamCount))
        val humansAlone = (humans.size + settings.teamCount - 1) / settings.teamCount
        return maxOf(withBots, humansAlone, pickCounts(humans).values.maxOrNull() ?: 0)
    }

    private fun pickCounts(humans: List<IoHuman>): Map<Int, Int> = humans.mapNotNull { it.team }.groupingBy { it }.eachCount()
}
