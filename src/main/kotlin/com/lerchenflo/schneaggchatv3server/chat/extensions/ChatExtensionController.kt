package com.lerchenflo.schneaggchatv3server.chat.extensions

import com.lerchenflo.schneaggchatv3server.core.security.requireAuth
import com.lerchenflo.schneaggchatv3server.chat.extensions.model.*
import com.lerchenflo.schneaggchatv3server.user.UserService
import com.lerchenflo.schneaggchatv3server.util.ValidationUtils
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.bson.types.ObjectId
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/chatextensions")
class ChatExtensionController(
    private val chatExtensionService: ChatExtensionService,
) {

    data class ExtensionRequest(
        val extensionId: String?,
        val chatId: String,
        val type: ChatExtensionType,
        @field:NotBlank(message = "Title must not be blank")
        @field:Size(max = 100, message = "Title too long")
        val title: String,
        val settings: ExtensionSettings,
    )

    data class ItemRequest(
        val extensionId: String,
        val itemId: String?,
        val data: ExtensionItemData,
    )


    @PostMapping("/upsert")
    fun upsertExtension(@Valid @RequestBody request: ExtensionRequest): ChatExtensionResponse {
        val requesterId = requireAuth()
        request.extensionId?.let { require(ValidationUtils.validateObjectId(it)) { "Invalid extension ID" } }
        require(ValidationUtils.validateObjectId(request.chatId)) { "Invalid chat ID" }

        return chatExtensionService.upsertExtension(
            extensionId = request.extensionId?.let { ObjectId(it) },
            chatId      = ObjectId(request.chatId),
            type        = request.type,
            title       = request.title.trim(),
            settings    = request.settings,
            requesterId = requesterId,
        ).toChatExtensionResponse()
    }

    @DeleteMapping("/delete")
    fun deleteExtension(@RequestParam extensionid: String) {
        val requesterId = requireAuth()
        require(ValidationUtils.validateObjectId(extensionid)) { "Invalid extension ID" }
        chatExtensionService.deleteExtension(ObjectId(extensionid), requesterId)
    }

    @PostMapping("/items/upsert")
    fun upsertItem(@RequestBody request: ItemRequest): ChatExtensionResponse {
        val requesterId = requireAuth()
        require(ValidationUtils.validateObjectId(request.extensionId)) { "Invalid extension ID" }
        request.itemId?.let { require(ValidationUtils.validateObjectId(it)) { "Invalid item ID" } }

        return chatExtensionService.upsertItem(
            extensionId = ObjectId(request.extensionId),
            itemId      = request.itemId?.let { ObjectId(it) },
            data        = request.data,
            requesterId = requesterId,
        ).toChatExtensionResponse()
    }

    @DeleteMapping("/items/delete")
    fun deleteItem(@RequestParam extensionid: String, @RequestParam itemid: String): ChatExtensionResponse {
        val requesterId = requireAuth()
        require(ValidationUtils.validateObjectId(extensionid)) { "Invalid extension ID" }
        require(ValidationUtils.validateObjectId(itemid)) { "Invalid item ID" }
        return chatExtensionService.deleteItem(ObjectId(extensionid), ObjectId(itemid), requesterId)
            .toChatExtensionResponse()
    }

    @PostMapping("/sync")
    fun syncExtensions(
        @RequestParam(value = "page", defaultValue = "0") page: Int,
        @RequestParam(value = "page_size", defaultValue = "100") pageSize: Int,
        @RequestBody clientEntries: List<UserService.IdTimeStamp>,
    ): ChatExtensionSyncResponse {
        val requesterId = requireAuth()
        require(ValidationUtils.validatePaginationPage(page)) { "Invalid page number" }
        require(ValidationUtils.validatePaginationPageSize(pageSize)) { "Invalid page size" }
        require(clientEntries.size <= 10_000) { "Too many sync entries" }
        return chatExtensionService.extensionSync(clientEntries, page, pageSize, requesterId)
    }
}
