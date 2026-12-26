package lyrics.app

import android.content.Intent
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The dialogs there is only something to read in: they open whole, scroll, and one button closes them. */
@UnstableApi
class DialogsTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val auto = inst.uiAutomation

    private fun arg(n: String) = InstrumentationRegistry.getArguments().getString(n)?.replace('_', ' ')
    private fun sh(c: String) = auto.executeShellCommand(c).let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { s -> s.readBytes() } }
    private fun shot(n: String) { Thread.sleep(500); File(ctx.filesDir, "dialog-$n.png").outputStream().use { auto.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) } }
    private fun all(n: AccessibilityNodeInfo? = auto.rootInActiveWindow): Sequence<AccessibilityNodeInfo> =
        if (n == null) emptySequence() else sequenceOf(n) + (0 until n.childCount).asSequence().flatMap { all(n.getChild(it)) }
    private fun at(text: String) = all().firstOrNull { it.text?.toString() == text || it.contentDescription?.toString() == text }
    private fun wait(text: String, secs: Int = 8): AccessibilityNodeInfo {
        val end = System.nanoTime() + secs * 1_000_000_000L
        while (System.nanoTime() < end) { runCatching { at(text) }.getOrNull()?.let { return it }; Thread.sleep(80) }
        shot("late"); throw AssertionError("not on screen: $text; there is " + all().mapNotNull { it.text?.toString()?.take(40) }.toList())
    }
    private fun tap(n: AccessibilityNodeInfo) { val r = android.graphics.Rect(); n.getBoundsInScreen(r); sh("input tap ${r.centerX()} ${r.centerY()}") }
    private fun gone(text: String) {
        val end = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < end) { if (runCatching { at(text) }.getOrNull() == null) return; Thread.sleep(80) }
        shot("late"); assertNull("still there: $text", at(text))
    }

    @Test fun eachOpensAndCloses() {
        val sideways = InstrumentationRegistry.getArguments().getString("sideways") == "1"
        val tag = InstrumentationRegistry.getArguments().getString("tag") ?: ""
        if (sideways) auto.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90)
        val songs = Host(mapOf("1" to wav()))
        inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(2500)
        try {
            val notes = "Playlists, downloads and more.\n\n## New\n\n" + (1..30).joinToString("\n") { "- **Thing $it** does something with `code` and a [link](https://x)." }
            inst.runOnMainSync { Updater.prompt = Releases.Release("v9.9.9", "Mild Lyrics 9.9.9", notes) }
            wait("Mild Lyrics 9.9.9 is out"); assertNotNull(at("Update")); shot("update$tag")
            tap(wait("Later")); gone("Mild Lyrics 9.9.9 is out")

            val now = Updater.version(ctx)
            inst.runOnMainSync { Updater.news = listOf(Releases.Release("v$now", "Mild Lyrics $now", notes)) }
            wait("What's new in Mild Lyrics $now")
            assertNull("nothing to cancel", at("Cancel"))
            assertNotNull("seen without scrolling", at("Don't show changes after updates")); shot("news$tag")
            tap(wait("Close")); gone("What's new in Mild Lyrics $now")

            val q = ConnectHost.current!!.let { h -> h.javaClass.getDeclaredField("queue").apply { isAccessible = true }.get(h) as Queue }
            inst.runOnMainSync {
                q.autoplay = false
                q.playList(listOf(q.trackForRow(arg("title") ?: "A Song With Quite A Long Name (Extended Version)", arg("artist") ?: "Somebody & Someone Else", "An Album", 30.0, "", "", songs.link("1"))), 0, false, here = true)
            }
            Thread.sleep(2500)
            sh("input keyevent KEYCODE_I")
            wait("Lyrics"); wait("Close"); if (arg("title") != null) Thread.sleep(6000); shot("info$tag")
            tap(wait("Close"))

            Thread.sleep(600)
            tap(wait("Settings")); Thread.sleep(1200)
            val m = ctx.resources.displayMetrics
            fun find(text: String): AccessibilityNodeInfo {
                // (looked at again once the list has come to rest: a tap on a row still sliding opened the next one)
                for (i in 0 until 14) { if (at(text)?.isVisibleToUser == true) { Thread.sleep(700); return wait(text) }
                    sh("input swipe ${m.widthPixels / 2} ${m.heightPixels * 7 / 10} ${m.widthPixels / 2} ${m.heightPixels * 3 / 10} 200"); Thread.sleep(500) }
                return wait(text)
            }
            tap(find("About")); Thread.sleep(900)
            for ((row, file, says) in listOf(Triple("Licence", "licence", "GNU AFFERO GENERAL PUBLIC LICENSE"), Triple("Third-party notices", "notices", "Ported code"))) {
                tap(find(row)); wait("Close"); shot("$file$tag")
                assertTrue("$row, whole", all().any { (it.text?.length ?: 0) > 5000 && it.text.contains(says) })
                tap(wait("Close")); gone("Close")
            }
        } finally {
            songs.close()
            if (sideways) auto.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        }
    }
}
