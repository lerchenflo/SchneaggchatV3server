package com.lerchenflo.schneaggchatv3server.games.live.engine

import org.bson.types.ObjectId

/**
 * Who sits where, for games that know their seats by user id. When somebody takes over a computer player, the
 * game goes on with the old id for that seat, and this exchanges the ids of everything that goes in or out.
 */
class SeatIds(seatIds: List<ObjectId>) {
    /** By the id the game knows. */
    private val people = LinkedHashMap<ObjectId, ObjectId>().also { all -> seatIds.forEach { all[it] = it } }

    /** Only seats with another id than at the start. */
    private var shownIds: Map<String, String> = emptyMap()

    /** Seats of computer players, as the game knows them. */
    val bots: List<ObjectId> get() = people.filterValues(BotIds::isBot).keys.toList()

    /** As the game knows them. */
    val all: Collection<ObjectId> get() = people.keys

    /** Somebody without a seat keeps their id. */
    fun seatOf(userId: ObjectId): ObjectId = people.entries.find { it.value == userId }?.key ?: userId

    fun userIn(seatId: ObjectId): ObjectId = people[seatId] ?: seatId

    /** An old seat of [userId] goes to the computer player. */
    fun handOver(botSeat: ObjectId, userId: ObjectId) {
        val old = people.entries.find { it.value == userId }
        old?.setValue(people.getValue(botSeat))
        people[botSeat] = userId
        shownIds = people.filter { (seat, user) -> seat != user }.map { (seat, user) -> seat.toHexString() to user.toHexString() }.toMap()
    }

    /** For a seat the game filled itself. */
    fun add(userId: ObjectId) {
        if (userId !in people.values) people[userId] = userId
    }

    /** [json] with the ids of the people. A text somebody wrote can't be mistaken for one: its quotation marks are escaped. */
    fun shown(json: String): String =
        if (shownIds.isEmpty()) json else QUOTED_ID.replace(json) { match -> shownIds[match.groupValues[1]]?.let { "\"$it\"" } ?: match.value }

    private companion object {
        val QUOTED_ID = Regex("\"([0-9a-f]{24})\"")
    }
}
