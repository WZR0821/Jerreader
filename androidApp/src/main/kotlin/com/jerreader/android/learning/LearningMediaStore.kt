package com.jerreader.android.learning

import java.io.File
import java.util.UUID

/**
 * 2.7.0 comic crops (spec 2.4): `filesDir/learning_media/<UUID>.jpg`. Records
 * keep only the file name; a crop is deleted when no record names it any more.
 */
class LearningMediaStore(private val directory: File) {
    /** The file a record's [name] points to; null for a name that is not a plain file name. */
    fun file(name: String?): File? {
        if (name.isNullOrBlank() || name.contains('/') || name.contains('\\') || name.startsWith(".")) return null
        return File(directory, name)
    }

    fun exists(name: String?): Boolean = file(name)?.isFile == true

    /** Writes [bytes] as a new crop and returns its file name. */
    fun write(bytes: ByteArray): String {
        directory.mkdirs()
        val name = "${UUID.randomUUID()}.jpg"
        File(directory, name).writeBytes(bytes)
        return name
    }

    /** Stores [bytes] under an existing [name] (restore); false if the name is not valid. */
    fun writeNamed(name: String, bytes: ByteArray): Boolean {
        val target = file(name) ?: return false
        directory.mkdirs()
        target.writeBytes(bytes)
        return true
    }

    fun delete(name: String?) {
        file(name)?.delete()
    }

    fun read(name: String?): ByteArray? = file(name)?.takeIf { it.isFile }?.readBytes()
}
