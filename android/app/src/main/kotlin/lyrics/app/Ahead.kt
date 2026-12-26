package lyrics.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import lyrics.clock.Reading

/**
 * The coming songs' lyrics, asked for while one plays, so the words are there the moment each starts.
 *
 * On a loop of its own: as a part of the lyrics screen it stood still behind another app or with the
 * screen off, and every song was then looked up only once it had started, for a paired device as well.
 */
class Ahead(
    /** The coming songs, soonest first; none while there is nothing to look up. */
    private val next: () -> List<Reading>,
    /** Whether asking about a song would do anything now. */
    private val due: (String) -> Boolean,
    /** The songs that are looked up ahead, told before any is asked about. */
    private val told: (Set<String>) -> Unit,
    private val ask: suspend (Reading) -> Unit,
) {
    private val asked = HashMap<String, Int>()

    suspend fun run(): Unit = coroutineScope {
        // Beside the asking, which can take many seconds: after a skip a song no longer to come is let go of at once.
        launch { while (true) { look(); delay(1000) } }
        while (true) delay(if (step()) 700 else 2000)
    }

    /** The songs to come as they are now, told on. */
    fun look(): List<Reading> {
        val rows = next().filter { it.tid != null }.distinctBy { it.tid }
        val keys = rows.mapTo(HashSet()) { it.tid!! }
        told(keys)
        asked.keys.retainAll(keys)
        return rows
    }

    /** Asks about the first song that needs it, and says whether there was one. */
    suspend fun step(): Boolean {
        val rows = look()
        // More than once: a song with no length yet is put off at first, and a source may fail. Not for ever, though.
        val one = rows.firstOrNull { (asked[it.tid] ?: 0) < TRIES && due(it.tid!!) } ?: return false
        asked.merge(one.tid!!, 1, Int::plus)
        try { ask(one) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        return true
    }

    companion object { const val TRIES = 4 }
}
