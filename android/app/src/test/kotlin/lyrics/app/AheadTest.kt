package lyrics.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import lyrics.clock.Reading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AheadTest {
    private var queue = listOf("a", "b", "c")
    private val have = HashSet<String>()
    private var keys = emptySet<String>()
    private val asks = ArrayList<String>()
    private var answers = true
    private val ahead = Ahead({ queue.map { Reading(it, "Paused", 0.0, 0.0) } }, { it !in have }, { keys = it }) {
        assertTrue("told before it is asked", it.tid in keys)
        asks += it.tid!!
        if (answers) have += it.tid!! else error("no answer")
    }

    @Test fun oneAtATimeSoonestFirstAndEachOnce() = runBlocking {
        while (ahead.step()) {}
        assertEquals(listOf("a", "b", "c"), asks)
        assertEquals(setOf("a", "b", "c"), keys)
        // The next song started: only what is new to the list is asked about.
        queue = listOf("b", "c", "d")
        while (ahead.step()) {}
        assertEquals(listOf("a", "b", "c", "d"), asks)
        assertEquals(setOf("b", "c", "d"), keys)
    }

    @Test fun aSongWithoutAnAnswerIsAskedAgainButNotForEver() = runBlocking {
        queue = listOf("a"); answers = false
        repeat(20) { ahead.step() }
        assertEquals(Ahead.TRIES, asks.size)
        // Out of the list and back in: a new chance.
        queue = emptyList(); assertFalse(ahead.step())
        queue = listOf("a"); answers = true
        assertTrue(ahead.step())
        assertTrue("a" in have)
    }

    @Test fun aSkipIsToldWhileASlowOneIsStillAsked() = runBlocking {
        val slow = CompletableDeferred<Unit>()
        val a = Ahead({ queue.map { Reading(it, "Paused", 0.0, 0.0) } }, { true }, { keys = it }) { slow.await() }
        val job = launch { a.run() }
        withTimeout(5000) { while (keys != setOf("a", "b", "c")) delay(20) }
        queue = listOf("c")
        withTimeout(5000) { while (keys != setOf("c")) delay(20) }
        assertFalse(slow.isCompleted)
        job.cancel()
    }
}
