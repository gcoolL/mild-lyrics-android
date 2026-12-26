package lyrics.document

import java.io.File
import java.io.IOException

private val writing = Any()

/**
 * Write a file whole or not at all: beside itself first, then moved over. A stop halfway through a
 * plain write leaves half a file, and what was in it is lost. Throws where it could not be written.
 */
fun File.writeWhole(bytes: ByteArray) = synchronized(writing) {
    val tmp = File("$path.tmp")
    try {
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(this)) throw IOException("could not write $name")
    } catch (e: Throwable) {
        tmp.delete()
        throw e
    }
}

fun File.writeWhole(text: String) = writeWhole(text.toByteArray())
