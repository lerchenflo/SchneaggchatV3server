package com.lerchenflo.schneaggchatv3server.games.live.protocol

import org.bson.types.ObjectId
import tools.jackson.databind.JsonNode

/**
 * Strict field access for client frames: a missing field, null or another JSON type is refused with
 * BAD_MESSAGE. Jackson's own binding would turn "5" into 5 and "true" into true.
 */
class FrameFields(private val node: JsonNode) {

    private fun required(name: String): JsonNode =
        node.get(name)?.takeUnless { it.isNull } ?: bad("$name is missing")

    fun has(name: String): Boolean = node.get(name)?.isNull == false

    fun string(name: String, maxLength: Int = MAX_ID_LENGTH): String {
        val value = required(name)
        if (!value.isString) bad("$name must be a text")
        return value.stringValue().also { if (it.isEmpty() || it.length > maxLength) bad("$name must have 1 to $maxLength characters") }
    }

    fun boolean(name: String): Boolean {
        val value = required(name)
        if (!value.isBoolean) bad("$name must be true or false")
        return value.booleanValue()
    }

    fun int(name: String): Int {
        val value = required(name)
        if (!value.isIntegralNumber || !value.canConvertToInt()) bad("$name must be a whole number")
        return value.intValue()
    }

    fun double(name: String): Double {
        val value = required(name)
        if (!value.isNumber) bad("$name must be a number")
        return value.asDouble().also { if (!it.isFinite()) bad("$name is out of range") }
    }

    fun id(name: String): ObjectId {
        val value = string(name)
        if (!ObjectId.isValid(value)) bad("$name must be an id")
        return ObjectId(value)
    }

    inline fun <reified T : Enum<T>> enum(name: String): T {
        val value = string(name)
        return enumValues<T>().find { it.name == value } ?: bad("$name must be one of ${enumValues<T>().joinToString()}")
    }

    fun obj(name: String): JsonNode = required(name).also { if (!it.isObject) bad("$name must be an object") }

    fun bad(message: String): Nothing = refuse(ErrorCode.BAD_MESSAGE, message)

    companion object {
        const val MAX_ID_LENGTH = 40
    }
}
