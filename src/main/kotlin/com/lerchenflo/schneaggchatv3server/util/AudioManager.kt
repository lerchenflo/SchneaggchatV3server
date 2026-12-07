package com.lerchenflo.schneaggchatv3server.util

import org.bson.types.ObjectId
import org.springframework.stereotype.Component
import org.springframework.web.multipart.MultipartFile
import java.io.File

@Component
class AudioManager {

    fun loadMessageAudioFromFile(fileName: String): ByteArray {
        val audiosDir = File("/app/audio_messages")
        val targetFile = File(audiosDir, fileName)

        if (!targetFile.exists()) {
            throw IllegalArgumentException("Audio file not found: $fileName")
        }

        return targetFile.readBytes()
    }

    fun saveAudioMessage(audio: MultipartFile, messageId: ObjectId): String {
        val filename = getAudioMessageFileName(messageId)
        //val downscaledImage = downscaleIfNeeded(ImageIO.read(image.inputStream))

        val audiosDir = File("/app/audio_messages")
        if (!audiosDir.exists()) {
            audiosDir.mkdirs()
        }
        val targetFile = File(audiosDir, filename)
        audio.inputStream.use { input ->
            targetFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }

        //println("Image saved in storage: $filename")

        return filename
    }

    /** One name per message whatever the chat type (the chat-based migration renamed the old files). */
    fun getAudioMessageFileName(messageId: ObjectId): String {
        return "${messageId.toHexString()}.m4a"
    }

    /** A missing file (already expired or deleted) is fine. */
    fun deleteMessageAudio(messageId: ObjectId) {
        File("/app/audio_messages", getAudioMessageFileName(messageId)).delete()
    }
}