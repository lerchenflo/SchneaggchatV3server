package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.chat.ChatError
import com.lerchenflo.schneaggchatv3server.chat.chatError
import com.lerchenflo.schneaggchatv3server.core.GlobalExceptionHandler
import com.lerchenflo.schneaggchatv3server.util.refuse
import com.lerchenflo.schneaggchatv3server.util.requireAllowed
import com.lerchenflo.schneaggchatv3server.util.requireOrLog
import io.mockk.mockk
import org.bson.types.ObjectId
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.web.server.ResponseStatusException
import kotlin.test.assertEquals
import kotlin.test.assertFails

/** Which refusals explain themselves to the client (docs/done/error-answers-plan.md). */
class ErrorAnswersTest {

    private val handler = GlobalExceptionHandler(mockk(relaxed = true), mockk(relaxed = true))

    /** Status and body the client gets when a request runs into [block]. */
    private fun answerOf(block: () -> Unit): Pair<Int, String?> {
        val request = MockHttpServletRequest("POST", "/test")
        val answer: ResponseEntity<String> = when (val error = assertFails(block)) {
            is IllegalArgumentException -> handler.handleIllegalArgumentException(error, request)
            is ResponseStatusException -> handler.handleResponseStatusException(error, request)
            else -> throw error
        }
        return answer.statusCode.value() to answer.body
    }

    @Test
    fun `a user mistake keeps its text`() {
        assertEquals(400 to "Event is full", answerOf { requireAllowed(false) { "Event is full" } })
        assertEquals(409 to "Already friends", answerOf { refuse(HttpStatus.CONFLICT, "Already friends") })
        assertEquals(400 to "Only the sender can edit", answerOf { requireOrLog("test_denied", false, { "for the log" }) { "Only the sender can edit" } })
    }

    @Test
    fun `everything else answers without a text`() {
        assertEquals(400 to null, answerOf { require(false) { "Invalid chat ID" } })
        assertEquals(400 to null, answerOf { ObjectId("nope") })
        assertEquals(404 to null, answerOf { throw ResponseStatusException(HttpStatus.NOT_FOUND, "User not found") })
        assertEquals(503 to null, answerOf { throw ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Database down") })

        val unexpected = handler.handleGeneralException(IllegalStateException("secret detail"), MockHttpServletRequest("POST", "/test"))
        assertEquals(500 to null, unexpected?.statusCode?.value() to unexpected?.body)
    }

    @Test
    fun `a chat code is the whole body`() {
        assertEquals(403 to "CHAT_NOT_MEMBER", answerOf { chatError(ChatError.CHAT_NOT_MEMBER) })
    }
}
