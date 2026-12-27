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

    /** A user's own text on one line: line breaks and other control characters become spaces. "" when it is missing or has nothing to see. */
    fun optionalLine(name: String, maxLength: Int): String {
        if (!has(name)) return ""
        val value = required(name)
        if (!value.isString) bad("$name must be a text")
        val line = value.stringValue().replace(NOT_ON_ONE_LINE, " ").trim()
        if (line.length > maxLength) bad("$name must have at most $maxLength characters")
        return if (line.all { it.category == CharCategory.FORMAT }) "" else line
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

    fun ints(name: String, maxSize: Int): List<Int> {
        val value = required(name)
        if (!value.isArray || value.size() > maxSize) bad("$name must be a list of at most $maxSize numbers")
        return value.toList().map { if (it.isIntegralNumber && it.canConvertToInt()) it.intValue() else bad("$name must only have whole numbers") }
    }

    fun strings(name: String, maxSize: Int): List<String> {
        val value = required(name)
        if (!value.isArray || value.size() > maxSize) bad("$name must be a list of at most $maxSize texts")
        return value.toList().map { if (it.isString && it.stringValue().length <= MAX_ID_LENGTH) it.stringValue() else bad("$name must only have short texts") }
    }

    fun objects(name: String, maxSize: Int): List<FrameFields> {
        val value = required(name)
        if (!value.isArray || value.size() > maxSize) bad("$name must be a list of at most $maxSize objects")
        return value.toList().map { if (it.isObject) FrameFields(it) else bad("$name must only have objects") }
    }

    /** An object that only has texts, like {"a": "b"}. */
    fun texts(name: String, maxSize: Int): Map<String, String> {
        val value = obj(name)
        if (value.size() > maxSize) bad("$name must have at most $maxSize entries")
        return value.properties().associate { (key, text) -> key to if (text.isString) text.stringValue() else bad("$name must only have texts") }
    }

    /** An object that only has true and false, like {"a": true}. */
    fun booleans(name: String, maxSize: Int): Map<String, Boolean> {
        val value = obj(name)
        if (value.size() > maxSize) bad("$name must have at most $maxSize entries")
        return value.properties().associate { (key, flag) -> key to if (flag.isBoolean) flag.booleanValue() else bad("$name must only have true or false") }
    }

    fun double(name: String): Double {
        val value = required(name)
        if (!value.isNumber) bad("$name must be a number")
        // Without a default Jackson throws for a number with hundreds of digits, which would end the match for everybody
        return value.asDouble(Double.NaN).also { if (!it.isFinite()) bad("$name is out of range") }
    }

    /** For values that don't matter enough to refuse the frame. */
    fun doubleOrNull(name: String): Double? = node.get(name)?.takeIf { it.isNumber }?.asDouble(Double.NaN)?.takeIf { it.isFinite() }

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

        /** Spaces, control characters, line and paragraph separators, and the marks that turn the writing direction around. */
        private val NOT_ON_ONE_LINE = Regex("[\\s\\p{Cc}\\u2028\\u2029\\u202A-\\u202E\\u2066-\\u2069]+")
    }
}
