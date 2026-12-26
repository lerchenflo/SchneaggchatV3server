package com.lerchenflo.schneaggchatv3server.games.live.salt

/** What is said and voted in one meeting. */
class SaltMeeting(val frame: SaltFrame.Meeting) {
    private val votes = linkedMapOf<Int, Int?>()
    private val lines = ArrayDeque<SaltFrame.Said>()

    val votedIds: List<Int> get() = votes.keys.toList()
    val said: List<SaltFrame.Said> get() = lines.toList()

    fun say(line: SaltFrame.Said) {
        lines += line
        if (lines.size > MAX_LINES) lines.removeFirst()
    }

    /** [forId] null: nobody. */
    fun vote(id: Int, forId: Int?) {
        votes[id] = forId
    }

    /** Only the votes of [aliveIds] for each other or for nobody count: somebody may have left after a vote. */
    fun votesOf(aliveIds: Set<Int>): List<SaltFrame.Vote> =
        votes.filter { (id, forId) -> id in aliveIds && (forId == null || forId in aliveIds) }.map { (id, forId) -> SaltFrame.Vote(id, forId) }

    companion object {
        /** Somebody who comes back gets the newest ones. */
        private const val MAX_LINES = 100

        /** Null: a tie, or most votes for nobody. */
        fun outOf(votes: List<SaltFrame.Vote>): Int? {
            val counts = votes.groupingBy { it.forId }.eachCount()
            val most = counts.values.maxOrNull() ?: return null
            return counts.filterValues { it == most }.keys.singleOrNull()
        }
    }
}
