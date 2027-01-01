package com.lerchenflo.schneaggchatv3server.core.security

import org.bson.types.ObjectId
import org.springframework.http.HttpStatus
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.server.ResponseStatusException

fun requireAuth(): ObjectId =
    optionalAuth() ?: throw ResponseStatusException(HttpStatus.FORBIDDEN, "Not logged in")

/**
 * The authenticated user, or null when the request carries no valid access token. Only for
 * endpoints that must still work for a client whose access token already expired (logout).
 */
fun optionalAuth(): ObjectId? =
    // Without a token Spring's anonymous principal is the String "anonymousUser", which is no user id
    (SecurityContextHolder.getContext().authentication?.principal as? String)
        ?.takeIf { ObjectId.isValid(it) }
        ?.let { ObjectId(it) }

/**
 * The device this request came from, the id of its [com.lerchenflo.schneaggchatv3server.authentication.model.RefreshToken].
 * Null for a token without one.
 * Keywords: device, session, current, request, token, id
 */
fun currentDeviceOrNull(): ObjectId? =
    (SecurityContextHolder.getContext().authentication?.details as? String)
        ?.takeIf { ObjectId.isValid(it) }
        ?.let { ObjectId(it) }
