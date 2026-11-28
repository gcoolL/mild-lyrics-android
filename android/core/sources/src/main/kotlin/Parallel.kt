package lyrics.sources

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Two errands at once, because both are a socket waiting on somebody else.
 *
 * Ported from `_parallel` in `aligner/lyric_sources.py`. A thunk that throws
 * comes back as null: one door being shut is not a reason for the other to
 * have been opened in vain.
 *
 * The desktop opens BiniLyrics' two doors together -- the ISRC lookup and the
 * name query -- because the name query is one request against a database and
 * there is no sense making its answer wait behind a lookup it does not need.
 * On a phone that matters more, not less: the ISRC door now costs two
 * catalogue searches for a Japanese title, and running the name query behind
 * them doubled how long Bini took to say anything.
 */
internal fun <T> parallel(jobs: List<() -> T?>, walk: Walk? = null): List<T?> {
    if (jobs.isEmpty()) return emptyList()
    if (jobs.size == 1) return listOf(runCatching { jobs[0]() }.getOrNull())
    val pool = Executors.newFixedThreadPool(jobs.size) { r ->
        Thread(r, "mild-parallel").apply { isDaemon = true }
    }
    return try {
        // Whoever is being asked on this thread is who a worker's failures
        // belong to -- carried over, since a pool thread does not inherit it.
        val who = walk?.who.orEmpty()
        pool.invokeAll(jobs.map { job -> Callable {
            val run = { runCatching { job() }.onFailure { e -> walk?.blame(why(e, TIMEOUT)) }.getOrNull() }
            if (walk != null && who.isNotEmpty()) walk.asks(who, run) else run()
        } })
            .map { runCatching { it.get() }.getOrNull() }
    } finally {
        pool.shutdown()
        pool.awaitTermination(0, TimeUnit.SECONDS)
    }
}
