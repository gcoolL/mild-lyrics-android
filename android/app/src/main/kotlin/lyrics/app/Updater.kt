package lyrics.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import lyrics.app.Releases.Release
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * New releases from GitHub, as the desktop's updater finds them (`updater.py`,
 * `check_updates`/`on_update_found`/`update_now` in lyrics_gui.py), installed
 * the Android way: the APK is downloaded, checked to be this app signed with
 * this app's key and newer than it, and handed to [PackageInstaller].
 *
 * Settings, the desktop's: `update_check` (looked for when the app opens, at
 * most once in [EVERY_MS]), `auto_update` (installed without asking; Android
 * still asks the first time, until this app is the one that installed itself,
 * and waits until nothing is playing and the app is out of sight, since an
 * update closes it), `show_changelog` (what changed, once, after an update).
 * Without `auto_update` a found update is offered in a dialog ([prompt]).
 */
object Updater {
    private const val TAG = "MildUpdate"
    private const val UA = "mild-lyrics-updater"
    private const val EVERY_MS = 20L * 3600_000
    private const val WAIT_MS = 60_000L

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object Latest : State
        data class Offline(val why: String) : State
        data class Found(val rel: Release) : State
        data class Downloading(val rel: Release, val frac: Float) : State
        data class Waiting(val rel: Release) : State
        data class Installing(val rel: Release) : State
        data class Failed(val why: String) : State
    }

    var state by mutableStateOf<State>(State.Idle)
        private set
    /** An update to offer, when found by the launch check without `auto_update`. */
    var prompt by mutableStateOf<Release?>(null)
    /** What changed since the version that ran before this one, to show once. */
    var news by mutableStateOf<List<Release>?>(null)

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var visible = false
    /** Android's own confirmation, when it came while the app was out of sight. */
    private var confirm: Intent? = null
    /** An install waiting on "Install unknown apps" being allowed. */
    private var allowing: Release? = null

    /** The text the "Update now" row shows, the desktop's `update_state`. */
    fun said(): String = when (val s = state) {
        State.Idle, State.Checking -> if (s == State.Checking) "checking…" else ""
        State.Latest -> "up to date"
        is State.Offline -> "offline"
        is State.Found -> "get ${s.rel.shown}"
        is State.Downloading -> "downloading ${(s.frac * 100).toInt()}%"
        is State.Waiting -> "${s.rel.shown} when nothing plays"
        is State.Installing -> "installing…"
        is State.Failed -> "failed"
    }

    fun own(ctx: Context): PackageInfo = ctx.packageManager.getPackageInfo(ctx.packageName, signingFlag())
    fun version(ctx: Context): String = runCatching { own(ctx).versionName }.getOrNull().orEmpty()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("mild-updates", Context.MODE_PRIVATE)

    // ------------------------------------------------------------- the app's side

    /** The activity has started: the changes since last time, and the launch check. */
    fun started(ctx: Context, set: lyrics.viewer.Settings) {
        app = ctx.applicationContext
        if (Sends.held) return             // after the yes: what changed is looked up as well
        val p = prefs(ctx)
        val now = version(ctx)
        val was = p.getString("last_version", "").orEmpty()
        if (was != now) {
            p.edit().putString("last_version", now).apply()
            File(ctx.cacheDir, "update").deleteRecursively()
            if (was.isNotEmpty() && Releases.newer(now, was) && set.showChangelog)
                Thread({
                    runCatching { Releases.changesBetween(get("${Releases.API}/repos/${Releases.REPO}/releases?per_page=30"), was, now) }
                        .onSuccess { got -> if (got.isNotEmpty()) main.post { news = got } }
                        .onFailure { Log.w(TAG, "no changelog: $it") }
                }, "mild-changes").start()
        }
        if ((set.updateCheck || set.autoUpdate) && System.currentTimeMillis() - p.getLong("checked_at", 0) > EVERY_MS)
            check(ctx, set, byHand = false)
    }

    fun shown(ctx: Context, on: Boolean) {
        app = ctx.applicationContext
        visible = on
        if (!on) return
        confirm?.let { confirm = null; runCatching { ctx.startActivity(it) } }
        allowing?.let { rel ->
            if (canInstall(ctx)) { allowing = null; install(ctx, rel, quiet = false) }
        }
    }

    /** The settings row, the desktop's `update_now`: install what was found, or look first and then install. */
    fun updateNow(ctx: Context, set: lyrics.viewer.Settings) {
        Sends.updating = true
        when (val s = state) {
            is State.Checking, is State.Downloading, is State.Installing -> return
            is State.Found -> install(ctx, s.rel, quiet = false)
            is State.Waiting -> install(ctx, s.rel, quiet = false)
            else -> { toast(ctx, "Checking for updates…"); check(ctx, set, byHand = true) }
        }
    }

    fun check(ctx: Context, set: lyrics.viewer.Settings, byHand: Boolean) {
        if (state == State.Checking) return
        state = State.Checking
        val c = ctx.applicationContext
        Thread({
            val rel = runCatching { Releases.latest(get("${Releases.API}/repos/${Releases.REPO}/releases/latest")) }
            main.post { found(c, set, rel, byHand) }
        }, "mild-update-check").start()
    }

    private fun found(ctx: Context, set: lyrics.viewer.Settings, got: Result<Release?>, byHand: Boolean) {
        val err = got.exceptionOrNull()
        if (err != null) {
            state = State.Offline(err.message ?: err.javaClass.simpleName)
            if (byHand) toast(ctx, "Couldn't check for updates: ${short(err)}")
            return
        }
        prefs(ctx).edit().putLong("checked_at", System.currentTimeMillis()).apply()
        val rel = got.getOrNull()
        val now = version(ctx)
        if (rel == null || !Releases.newer(rel.tag, now)) {
            state = State.Latest
            if (byHand) toast(ctx, "Mild Lyrics $now is the latest")
            return
        }
        if (rel.apk.isEmpty()) {
            state = State.Failed("${rel.shown} has no APK yet")
            if (byHand) toast(ctx, "Mild Lyrics ${rel.shown} is out, but has no APK yet")
            return
        }
        state = State.Found(rel)
        when {
            byHand -> install(ctx, rel, quiet = false)
            set.autoUpdate -> install(ctx, rel, quiet = true)
            else -> prompt = rel
        }
    }

    // ------------------------------------------------------------------ install

    fun canInstall(ctx: Context) = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    /** Download [rel], check it, and install it. [quiet]: `auto_update`, without asking where Android lets it. */
    fun install(ctx: Context, rel: Release, quiet: Boolean) {
        val c = ctx.applicationContext
        prompt = null
        if (state is State.Downloading || state is State.Installing) return
        if (!canInstall(c)) {
            state = State.Found(rel)
            if (quiet) return              // asked for when the reader updates by hand
            allowing = rel
            toast(c, "Allow Mild Lyrics to install apps, then come back")
            runCatching {
                c.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                       Uri.parse("package:${c.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return
        }
        state = State.Downloading(rel, 0f)
        Thread({
            val file = runCatching { download(c, rel) }
            main.post {
                file.fold({ f ->
                    val wrong = wrong(c, f)
                    if (wrong != null) {
                        f.delete()
                        fail(c, wrong)
                    } else if (quiet) whenIdle(c, rel, f)
                    else commit(c, rel, f, quiet = false)
                }, { fail(c, "the download failed (${short(it)})") })
            }
        }, "mild-update-get").start()
    }

    private fun fail(ctx: Context, why: String) {
        Log.w(TAG, why)
        state = State.Failed(why)
        toast(ctx, "Not updated: $why")
    }

    /** What went wrong, short enough for a message on screen; the log has the rest. */
    private fun short(e: Throwable): String {
        Log.w(TAG, e)
        return when (e) {
            is java.net.UnknownHostException, is java.net.ConnectException -> "no connection"
            is java.net.SocketTimeoutException -> "no answer"
            else -> (e.message ?: e.javaClass.simpleName).take(60)
        }
    }

    private fun download(ctx: Context, rel: Release): File {
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        val out = File(dir, "mild-lyrics-${rel.shown.replace(Regex("[^0-9A-Za-z._-]"), "_")}.apk")
        if (out.isFile && rel.size > 0 && out.length() == rel.size) return out
        val part = File(dir, out.name + ".part")
        val conn = (URL(rel.apk).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", UA)
            connectTimeout = 15_000; readTimeout = 30_000
            instanceFollowRedirects = true
        }
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: rel.size
            var got = 0L
            var shown = -1
            conn.inputStream.use { inp ->
                part.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        got += n
                        val pct = if (total > 0) (got * 100 / total).toInt() else 0
                        if (pct != shown) { shown = pct; main.post { state = State.Downloading(rel, pct / 100f) } }
                    }
                }
            }
            if (total > 0 && got != total) error("cut off at $got of $total bytes")
        } finally { conn.disconnect() }
        if (!part.renameTo(out)) error("could not keep the download")
        return out
    }

    /** Why [apk] must not be installed over this app, or null when it may. */
    fun wrong(ctx: Context, apk: File): String? {
        val pm = ctx.packageManager
        val them = pm.getPackageArchiveInfo(apk.path, signingFlag()) ?: return "the download is not an APK"
        val me = own(ctx)
        if (them.packageName != me.packageName) return "the download is another app (${them.packageName})"
        if (versionCode(them) <= versionCode(me)) return "the download is not newer than this app"
        val mine = signers(me)
        val theirs = signers(them)
        if (mine.isEmpty() || theirs.isEmpty() || mine != theirs)
            return "the download is signed with another key than this app"
        return null
    }

    @Suppress("DEPRECATION")
    private fun signingFlag() =
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun versionCode(p: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()

    /** The signing certificates, as SHA-256 hex, for comparing. */
    @Suppress("DEPRECATION")
    private fun signers(p: PackageInfo): Set<String> {
        val certs = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else p.signatures
        return certs.orEmpty().map { c ->
            MessageDigest.getInstance("SHA-256").digest(c.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    /** `auto_update`: an update closes the app, so not while it is in sight or anything plays. */
    private fun whenIdle(ctx: Context, rel: Release, apk: File) {
        val audio = ctx.getSystemService(AudioManager::class.java)
        if (!visible && audio?.isMusicActive != true) { commit(ctx, rel, apk, quiet = true); return }
        state = State.Waiting(rel)
        main.postDelayed({ if (state == State.Waiting(rel)) whenIdle(ctx, rel, apk) }, WAIT_MS)
    }

    private fun commit(ctx: Context, rel: Release, apk: File, quiet: Boolean) {
        state = State.Installing(rel)
        Thread({
            val done = runCatching {
                val pi = ctx.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(ctx.packageName)
                    setSize(apk.length())
                    if (Build.VERSION.SDK_INT >= 31 && quiet)
                        setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                val id = pi.createSession(params)
                pi.openSession(id).use { s ->
                    s.openWrite("base.apk", 0, apk.length()).use { o ->
                        apk.inputStream().use { it.copyTo(o) }
                        s.fsync(o)
                    }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    val back = PendingIntent.getBroadcast(ctx, id,
                        Intent(ctx, UpdateReceiver::class.java).putExtra("tag", rel.tag), flags)
                    s.commit(back.intentSender)
                }
            }
            done.exceptionOrNull()?.let { e -> main.post { fail(ctx, short(e)) } }
        }, "mild-update-install").start()
    }

    /** What PackageInstaller said about the session. */
    internal fun answered(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val ask = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                           else intent.getParcelableExtra(Intent.EXTRA_INTENT)) ?: return
                ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // Android lets an app open its confirmation only while it is in sight.
                if (visible) runCatching { ctx.startActivity(ask) }.onFailure { confirm = ask } else confirm = ask
            }
            PackageInstaller.STATUS_SUCCESS -> state = State.Idle   // the process ends with the update
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                val tag = intent.getStringExtra("tag").orEmpty()
                state = (state as? State.Installing)?.let { State.Found(it.rel) } ?: State.Idle
                Log.i(TAG, "install of $tag cancelled")
            }
            else -> fail(ctx, msg.ifEmpty { "Android refused the update ($status)" })
        }
    }

    private fun get(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "application/vnd.github+json")
            connectTimeout = 15_000; readTimeout = 15_000
        }
        try {
            val code = conn.responseCode
            // No release yet answers 404: nothing newer, not a failure.
            if (code == 404) return "{}"
            if (code !in 200..299) error("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally { conn.disconnect() }
    }

    private fun toast(ctx: Context, text: String) =
        main.post { Toast.makeText(ctx.applicationContext, text, Toast.LENGTH_LONG).show() }
}

/** PackageInstaller's answers come back here. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Updater.answered(context, intent)
}
