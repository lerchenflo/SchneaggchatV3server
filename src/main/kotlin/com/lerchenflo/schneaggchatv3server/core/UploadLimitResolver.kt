package com.lerchenflo.schneaggchatv3server.core

import com.lerchenflo.schneaggchatv3server.util.ValidationUtils
import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Component
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.multipart.MultipartHttpServletRequest
import org.springframework.web.multipart.support.StandardServletMultipartResolver

/**
 * Keeps big uploads to the one route that needs them. Tomcat knows only one limit for the whole server
 * (spring.servlet.multipart in application.properties), which has to fit the files of chat messages.
 * Every other upload, some of them without a login, gets the smaller limits below. Spring uses this bean
 * because of its name; [GlobalExceptionHandler] answers 413.
 */
@Component("multipartResolver")
class UploadLimitResolver : StandardServletMultipartResolver() {

    companion object {
        const val FILE_MESSAGE_PATH = "/messages/send/file"
        /** The biggest file of all other routes, a chat picture. */
        const val MAX_OTHER_FILE_BYTES = ValidationUtils.MAX_MESSAGE_IMAGE_SIZE.toLong()
        const val MAX_OTHER_REQUEST_BYTES = 10L * 1024 * 1024
    }

    /**
     * Reads the uploaded parts. Throws MaxUploadSizeExceededException over the limit of the route, before
     * anything is read when the request says its size.
     * Keywords: upload, size, limit, multipart, request, too, large, route
     */
    override fun resolveMultipart(request: HttpServletRequest): MultipartHttpServletRequest {
        if (request.requestURI == FILE_MESSAGE_PATH) return super.resolveMultipart(request)

        if (request.contentLengthLong > MAX_OTHER_REQUEST_BYTES) throw MaxUploadSizeExceededException(MAX_OTHER_REQUEST_BYTES)

        val upload = super.resolveMultipart(request)
        val sizes = upload.multiFileMap.values.flatten().map { it.size }
        // A request in chunks does not say its size, so the total is checked here as well
        val exceeded = when {
            sizes.any { it > MAX_OTHER_FILE_BYTES } -> MAX_OTHER_FILE_BYTES
            sizes.sum() > MAX_OTHER_REQUEST_BYTES -> MAX_OTHER_REQUEST_BYTES
            else -> return upload
        }
        cleanupMultipart(upload)
        throw MaxUploadSizeExceededException(exceeded)
    }
}
