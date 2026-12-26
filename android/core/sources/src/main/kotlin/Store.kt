package lyrics.sources

import lyrics.document.writeWhole
import java.io.File

/**
 * Somewhere to keep something that is expensive to fetch and slow to change.
 *
 * An interface so the index a provider caches can be a real directory on a
 * phone and a map in a test, without the provider knowing which.
 */
interface Store {
    fun read(key: String): String?
    fun write(key: String, text: String)
    /** How long ago [key] was written, or null where it was not. */
    fun age(key: String): Double?
}

/** Nothing is kept. Every ask goes to the network. */
object NoStore : Store {
    override fun read(key: String): String? = null
    override fun write(key: String, text: String) {}
    override fun age(key: String): Double? = null
}

class MemoryStore : Store {
    private val held = mutableMapOf<String, Pair<String, Long>>()
    override fun read(key: String) = held[key]?.first
    override fun write(key: String, text: String) {
        held[key] = text to System.currentTimeMillis()
    }
    override fun age(key: String) =
        held[key]?.let { (System.currentTimeMillis() - it.second) / 1000.0 }
}

class FileStore(private val dir: File) : Store {
    private fun at(key: String) = File(dir, key.replace(Regex("[^A-Za-z0-9._-]"), "_"))
    override fun read(key: String) = at(key).takeIf { it.isFile }?.readText()
    override fun write(key: String, text: String) {
        runCatching { dir.mkdirs(); at(key).writeWhole(text) }
    }
    override fun age(key: String) = at(key).takeIf { it.isFile }
        ?.let { (System.currentTimeMillis() - it.lastModified()) / 1000.0 }
}
