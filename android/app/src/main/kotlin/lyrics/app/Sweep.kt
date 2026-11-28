package lyrics.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import lyrics.sources.DocCache
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Once a day, the caches are tidied: stored lyric answers past their age
 * (`DocCache.sweep`, which had no caller), and the artwork folder held to a
 * size by throwing out what was used longest ago.
 */
class SweepWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { DocCache(File(applicationContext.filesDir, "lyrics")).sweep() }
        runCatching { cap(File(applicationContext.cacheDir, "art"), ART_CAP) }
        return Result.success()
    }

    companion object {
        /** The artwork cache's ceiling -- covers are a few hundred KB each. */
        const val ART_CAP = 64L * 1024 * 1024

        fun schedule(context: Context) {
            val work = PeriodicWorkRequestBuilder<SweepWorker>(1, TimeUnit.DAYS).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("sweep", ExistingPeriodicWorkPolicy.KEEP, work)
        }

        /** Delete the least recently touched files until [dir] is under [bytes]. */
        fun cap(dir: File, bytes: Long) {
            val files = dir.walkTopDown().filter { it.isFile }.sortedBy { it.lastModified() }.toMutableList()
            var total = files.sumOf { it.length() }
            while (total > bytes && files.isNotEmpty()) {
                val f = files.removeAt(0)
                total -= f.length()
                f.delete()
            }
        }
    }
}
