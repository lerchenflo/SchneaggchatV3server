package com.lerchenflo.schneaggchatv3server.util

import org.springframework.http.HttpStatusCode
import org.springframework.web.server.ResponseStatusException
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.contract

/**
 * A refusal the user can understand and act on ("Event is full"), whose text may be sent to the client.
 * Not for malformed requests (invalid ids, limits, formats): their texts would explain the API to
 * everybody, so they use [require] or a plain [ResponseStatusException].
 */
interface UserMistake {
    val text: String
}

/** Answers 400. Still an [IllegalArgumentException], like a failed [require]. */
open class UserMistakeException(override val text: String) : IllegalArgumentException(text), UserMistake

/** Answers [status]. */
class UserMistakeStatusException(status: HttpStatusCode, override val text: String) : ResponseStatusException(status, text), UserMistake

/** Like [require], for a [UserMistake]. */
@OptIn(ExperimentalContracts::class)
inline fun requireAllowed(value: Boolean, lazyText: () -> String) {
    contract { returns() implies value }
    if (!value) throw UserMistakeException(lazyText())
}

/**
 * Refuses with a [UserMistake] and its own [status].
 * Keywords: refuse, reject, status, error, user, mistake
 */
fun refuse(status: HttpStatusCode, text: String): Nothing = throw UserMistakeStatusException(status, text)

/**
 * Thrown by [requireOrLog]. A [UserMistake] with status 400, but the failure was
 * already logged with its [tag], so the exception handler only forwards the tag to the request log
 * row instead of logging it a second time.
 */
class TaggedRequireException(val tag: String, message: String) : UserMistakeException(message)

/**
 * Like [require], but logs a WARN line tagged with [tag] (a unique call-site id such as
 * `join_event_no_access`, searchable in the admin monitoring dashboard) before throwing.
 *
 * [lazyDebugMessage] is only evaluated on failure - safe to do DB lookups in it
 * (e.g. resolving usernames / group names).
 * [lazyMessage] is the client-facing text; it lands in the 400 response body via
 * [com.lerchenflo.schneaggchatv3server.core.GlobalExceptionHandler].
 */
@OptIn(ExperimentalContracts::class)
inline fun requireOrLog(tag: String, value: Boolean, lazyDebugMessage: () -> String, lazyMessage: () -> Any) {
    contract { returns() implies value }
    if (!value) {
        AppLogger.warn(lazyDebugMessage(), tag = tag)
        throw TaggedRequireException(tag, lazyMessage().toString())
    }
}
