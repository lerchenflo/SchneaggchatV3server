package com.lerchenflo.schneaggchatv3server.user.wake

import com.lerchenflo.schneaggchatv3server.core.security.requireAuth
import com.lerchenflo.schneaggchatv3server.util.ValidationUtils
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.bson.types.ObjectId
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

const val MAX_REASON_LENGTH = 200

@RestController
@RequestMapping("/wake")
class WakeController(
    private val wakeService: WakeService
) {

    data class WakeRequest(
        /** A DIRECT chat wakes the partner, a GROUP chat its members. */
        @field:NotBlank(message = "Chat ID must not be blank")
        @field:Size(max = 24, message = "Chat ID too long")
        val chatId: String,

        @field:Size(max = MAX_REASON_LENGTH, message = "Reason too long")
        val reason: String = "",
    )

    /**
     * Wake the partner of a DIRECT chat or the members of a GROUP chat: plays an alarm on every consenting Android device.
     * Whoever is not reachable is reported back through [WakeResponse.outcome] rather than an
     * error, so the sender can tell "nobody allows this" apart from "it went through".
     */
    @PostMapping("/send")
    fun sendWake(@Valid @RequestBody request: WakeRequest): WakeResponse {
        val senderId = requireAuth()
        require(ValidationUtils.validateObjectId(request.chatId)) { "Invalid chat ID" }

        return wakeService.sendWake(
            senderId = senderId,
            chatId = ObjectId(request.chatId),
            reason = request.reason.trim(),
        )
    }
}
