package com.localmind.data.chat

import androidx.room.TypeConverter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A file the user sent along with a message. Messages in several branches may share one file. */
@Serializable
data class Attachment(
    val kind: Kind,
    /** Shown to the user. */
    val name: String,
    /** Name of the file in the attachments folder. Of a document, only its text is kept. */
    val file: String,
) {
    enum class Kind {
        IMAGE,
        AUDIO,
        DOCUMENT,

        /** Made by a model. Only the text that it is made from is kept. */
        FILE,
    }
}

internal class AttachmentConverter {
    @TypeConverter
    fun toText(attachments: List<Attachment>): String = Json.encodeToString(attachments)

    @TypeConverter
    fun fromText(text: String): List<Attachment> = Json.decodeFromString(text)
}
