package com.lerchenflo.schneaggchatv3server.chat

import com.lerchenflo.schneaggchatv3server.util.refuse
import org.springframework.http.HttpStatus

/**
 * Refused chat actions. The response body is exactly the code ([name]): the
 * exception handler sends the text of a `UserMistake` as plain text. The client matches on these
 * strings, so never rename them (wire contract, docs/E2E_ROADMAP_SERVER_PLAN.md section 2).
 */
enum class ChatError(val status: HttpStatus) {
    /** Unknown or deleted chat. */
    CHAT_NOT_FOUND(HttpStatus.NOT_FOUND),

    /** No member row: never joined, left or removed. */
    CHAT_NOT_MEMBER(HttpStatus.FORBIDDEN),

    /** DIRECT chat without an ACCEPTED friendship, or adding a user who is not the adder's friend (fork: who is not in the parent chat). */
    CHAT_NOT_FRIENDS(HttpStatus.FORBIDDEN),

    /** A GROUP-only field or route used on a DIRECT chat. */
    CHAT_DIRECT_NOT_ALLOWED(HttpStatus.BAD_REQUEST),

    /** An admin-only field or action by a non-admin. */
    CHAT_ADMIN_ONLY(HttpStatus.FORBIDDEN),
}

fun chatError(error: ChatError): Nothing = refuse(error.status, error.name)
