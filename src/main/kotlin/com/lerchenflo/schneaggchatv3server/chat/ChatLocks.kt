package com.lerchenflo.schneaggchatv3server.chat

import org.bson.types.ObjectId

/**
 * One monitor per chat (striped) for every change of a GROUP chat's member set or roles. Mongo runs
 * without transactions, so a change that reads the members and then writes several rows (a leave
 * that hands the admin role on, the last leave that deletes the chat, a demote that must keep one
 * admin, a join under the event's cap) would otherwise see a state another change is about to undo.
 *
 * Hold it with `synchronized(ChatLocks.of(chatId))` around the read and the writes. It is
 * reentrant, so a locked change may call another locked change of the same chat. Never acquire
 * the monitor of a second chat while holding one: two chats can share a stripe, and two threads
 * taking two stripes in opposite order would deadlock.
 *
 * Only correct while one server instance runs (the WebSocket sessions are in memory as well); a
 * second instance needs a shared lock instead.
 */
object ChatLocks {
    private val stripes = Array(256) { Any() }

    fun of(chatId: ObjectId): Any = stripes[Math.floorMod(chatId.hashCode(), stripes.size)]
}
