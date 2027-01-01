package com.lerchenflo.schneaggchatv3server.util

import org.bson.types.ObjectId
import org.springframework.http.InvalidMediaTypeException
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.multipart.MultipartFile
import java.io.File

/**
 * Stores the files of FILE messages on the disk, next to [ImageManager] and [AudioManager] for
 * pictures and voice. A file is named after its message id only, never after the name the user gave
 * it: that one is cleaned by [cleanFileName] and kept in the message.
 */
@Component
class FileManager {

    companion object {
        private const val MESSAGE_FILES_DIR = "/app/files_messages"
        private const val FALLBACK_NAME = "file"
        /** Phones and computers allow 255 bytes, the rest is left for endings like " (1)". */
        private const val MAX_NAME_BYTES = 200
        /** What comes after the last dot counts as the ending up to this length, longer is part of the name. */
        private const val MAX_ENDING_BYTES = 20
        private const val MAX_MIME_TYPE_LENGTH = 100
        /** Not allowed in Windows file names. */
        private const val RESERVED_CHARACTERS = "<>:\"|?*"
        /** Joins emojis (families, flags), the only invisible character that stays. */
        private const val ZERO_WIDTH_JOINER = '\u200D'
        private val REMOVED_CATEGORIES = setOf(
            CharCategory.CONTROL,
            CharCategory.FORMAT, // also the text-direction characters that make "exe.pdf" out of "fdp.exe"
            CharCategory.LINE_SEPARATOR,
            CharCategory.PARAGRAPH_SEPARATOR,
        )
    }

    /**
     * Writes [file] to the disk in pieces, so a big one never sits in memory. A write that fails (disk
     * full, lost connection) leaves nothing behind.
     * Keywords: save, store, write, file, upload, document, attachment, disk
     */
    fun saveMessageFile(file: MultipartFile, messageId: ObjectId) {
        val target = messageFile(messageId)
        target.parentFile.mkdirs()
        try {
            file.inputStream.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        } catch (e: Exception) {
            target.delete()
            throw e
        }
    }

    /**
     * The stored file of a message, to be sent out in pieces. Throws IllegalArgumentException when it is missing.
     * Keywords: load, read, file, download, document, attachment, message
     */
    fun loadMessageFile(messageId: ObjectId): File {
        val file = messageFile(messageId)
        require(file.exists()) { "File not found: ${file.name}" }
        return file
    }

    /**
     * Removes the stored file of a message. A missing one (already expired or deleted) is fine.
     * Keywords: delete, remove, file, document, attachment, expire, message
     */
    fun deleteMessageFile(messageId: ObjectId) {
        messageFile(messageId).delete()
    }

    /**
     * Makes a name from the sender safe to show and to save on every device: no path, no invisible or
     * reserved characters, at most [MAX_NAME_BYTES] bytes with the ending kept, never empty.
     * Keywords: clean, sanitize, file, name, extension, ending, path, unsafe
     */
    fun cleanFileName(originalName: String?): String {
        val name = originalName.orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .filter { it == ZERO_WIDTH_JOINER || it.category !in REMOVED_CATEGORIES }
            .map { if (it in RESERVED_CHARACTERS) '_' else it }
            .joinToString("")
            .trim()
            .trimEnd('.', ' ') // Windows drops them, and "." and ".." are folders
        if (name.isEmpty()) return FALLBACK_NAME

        val ending = name.substringAfterLast('.', "")
            .let { if (it.isEmpty() || it.encodeToByteArray().size > MAX_ENDING_BYTES) "" else ".$it" }
        return shortenToBytes(name.removeSuffix(ending), MAX_NAME_BYTES - ending.encodeToByteArray().size) + ending
    }

    /**
     * The type the sender claims for a file, without parameters, or "application/octet-stream" when it is
     * missing or malformed. Nobody checked it against the content.
     * Keywords: clean, mime, content, type, file, media
     */
    fun cleanMimeType(contentType: String?): String {
        val type = try {
            contentType?.let(MediaType::parseMediaType)
        } catch (_: InvalidMediaTypeException) {
            null
        }
        return type?.takeIf { it.isConcrete }
            ?.let { "${it.type}/${it.subtype}".lowercase() }
            ?.takeIf { it.length <= MAX_MIME_TYPE_LENGTH }
            ?: MediaType.APPLICATION_OCTET_STREAM_VALUE
    }

    /**
     * Cuts [text] at the end to at most [maxBytes] bytes of UTF-8, never in the middle of a character.
     * Keywords: shorten, truncate, cut, text, bytes, utf8, length
     */
    private fun shortenToBytes(text: String, maxBytes: Int): String {
        var bytes = 0
        var end = 0
        while (end < text.length) {
            val codePoint = text.codePointAt(end)
            bytes += Character.toString(codePoint).encodeToByteArray().size
            if (bytes > maxBytes) break
            end += Character.charCount(codePoint)
        }
        return text.substring(0, end)
    }

    /**
     * Where the file of a message lies, whether it exists or not.
     * Keywords: path, location, file, message, disk
     */
    private fun messageFile(messageId: ObjectId): File = File(MESSAGE_FILES_DIR, messageId.toHexString())
}
