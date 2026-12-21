package studio.folio.tablet

import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.TrafficStats
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.Doc
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Practice is its own world. These try to break that: delete it again and again, delete it while a search is still running, look for any file of another
 * library held open, count the bytes the app sends while every lesson runs, and turn, hide and reopen it mid-lesson. Only the practice profile and the
 * disposable test profile below are touched.
 */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class PracticeIsolationTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val files get() = ins.targetContext.filesDir
    /** Every practice index on disk, of any generation. */
    private fun derived() = File(ins.targetContext.noBackupFilesDir, "derived").listFiles { f -> f.name == "practice" || f.name.startsWith("practice-") }.orEmpty().toList()

    @Before fun fresh() {
        File(files, "practice").takeIf { it.isDirectory && it.name == "practice" }?.deleteRecursively(); derived().forEach { it.deleteRecursively() }
        File(files, "practice.deleted").delete()
        ins.targetContext.getSharedPreferences("folio-practice", 0).edit().clear().commit()
    }

    private class Run(val s: ActivityScenario<PracticeActivity>, val ins: android.app.Instrumentation) {
        fun <T> on(fn: PracticeActivity.() -> T): T { var out: T? = null; s.onActivity { out = it.fn() }; @Suppress("UNCHECKED_CAST") return out as T }
        fun views(): List<View> = on { fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
            (all(window.decorView) + sheets.filter { it.isShowing }.flatMap { all(it.window!!.decorView) }).filter { it.isShown } }
        fun texts() = views().filterIsInstance<TextView>().map { it.text.toString() }
        fun until(what: String, test: () -> Boolean) { repeat(200) { ins.waitForIdleSync(); if (test()) return; SystemClock.sleep(50) }; snap("isolation-failed"); fail("Waited for $what. On screen: " + texts().joinToString(" | ").take(700)) }
        fun snap(name: String) { runCatching { on { val v = window.decorView; val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b))
            File(filesDir, "gallery").apply { mkdirs() }.resolve("e-$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } } } }
        fun sees(t: String) = until("“$t”") { texts().any { t in it } }
        fun tap(t: String) { until("“$t”") { views().any { (it as? TextView)?.text?.toString() == t } }
            on { val v = views().last { (it as? TextView)?.text?.toString() == t }; var at: View? = v; while (at != null && !at.hasOnClickListeners()) at = at.parent as? View; at!!.performClick() }; ins.waitForIdleSync() }
    }
    private fun practice(lesson: Int, block: Run.() -> Unit) {
        val i = Intent(ins.targetContext, PracticeActivity::class.java).putExtra(PracticeActivity.LESSON, lesson).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<PracticeActivity>(i).use { s -> Run(s, ins).apply { until("practice") { texts().any { "Learn Folio" in it } }; block() } }
    }
    private fun gone() = !File(files, "practice").exists() && derived().isEmpty() && !File(files, "practice.deleted").exists()
    private fun deleteFromList(r: Run) { r.on { coach?.list() }; r.tap("Delete practice notebook"); r.tap("Delete"); r.until("closed") { r.s.state == Lifecycle.State.DESTROYED } }

    @Test fun deletedAgainAndAgainItNeverComesBack() {
        repeat(3) { round ->
            practice(2) { tap("Find in my notes"); sees("Your notes say"); deleteFromList(this) }
            val end = SystemClock.uptimeMillis() + 6000; while (!gone() && SystemClock.uptimeMillis() < end) SystemClock.sleep(50)
            assertTrue("round $round: removed", gone())
            SystemClock.sleep(2500)
            assertTrue("round $round: nothing written back later", gone())
        }
        // Opened again, it starts from nothing: the old note and progress are not there.
        practice(-1) { assertTrue(texts().none { "· done" in it }) }
    }

    @Test fun aSearchStillRunningWhenItIsDeletedWritesNothingBack() {
        practice(2) { tap("Find in my notes"); on { coach?.list() }; tap("Delete practice notebook"); tap("Delete"); until("closed") { s.state == Lifecycle.State.DESTROYED } }
        val end = SystemClock.uptimeMillis() + 6000; while (!gone() && SystemClock.uptimeMillis() < end) SystemClock.sleep(50)
        SystemClock.sleep(2500); assertTrue(gone())
    }

    /** Every file the app holds open while practice runs, by its path: none may belong to another library, and the store practice uses is its own. */
    @Test fun noOtherLibraryIsOpenAndNothingIsSent() {
        val uid = Process.myUid(); val before = TrafficStats.getUidTxBytes(uid)
        practice(2) {
            tap("Find in my notes"); sees("Your notes say")
            val open = File("/proc/self/fd").listFiles().orEmpty().mapNotNull { runCatching { it.canonicalPath }.getOrNull() }
            val data = ins.targetContext.dataDir.canonicalPath
            val foreign = open.filter { it.startsWith(data) && ("/files/" in it || "/derived/" in it) && "/practice" !in it && "/gallery" !in it }
            assertTrue("held open outside practice: $foreign", foreign.isEmpty())
            assertTrue("practice reads only its own library", on { store.search("visits", 20).all { it.doc.id.startsWith("practice-") } })
        }
        val after = TrafficStats.getUidTxBytes(uid)
        if (before != TrafficStats.UNSUPPORTED.toLong() && after != TrafficStats.UNSUPPORTED.toLong()) assertEquals("bytes sent by the app during practice", before, after)
    }

    /** Turned, sent to the background and brought back, and closed and reopened: the lesson is where it was, its card stands, and it still works. */
    @Test fun turnedHiddenAndReopenedItKeepsItsPlace() {
        practice(2) {
            tap("Find in my notes"); sees("Step 2 of 3")
            on { requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }; SystemClock.sleep(1500); sees("Step 2 of 3")
            on { requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }; SystemClock.sleep(1500); sees("Step 2 of 3")
            s.moveToState(Lifecycle.State.CREATED); SystemClock.sleep(500); s.moveToState(Lifecycle.State.RESUMED); sees("Step 2 of 3")
            s.recreate(); until("the card again") { texts().any { "Step 2 of 3" in it } }
            on { requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        }
        practice(2) { sees("Step 2 of 3") }
    }

    @Test fun aLateEraseNeverReachesANewerNotebookAndAStaleWriterStaysInItsOwn() {
        val c = ins.targetContext
        practice(2) { tap("Find in my notes"); sees("Your notes say") }
        val a = Practice.generation(c); val aRoot = Practice.root(c); assertTrue("generation A has notes", aRoot.walkTopDown().any { it.isFile })
        val token = Practice.markDeletion(c)!!
        practice(2) {
            assertNotEquals("B is a new generation", a, Practice.generation(c))
            // A's late writer: it can only reach A's own folder.
            File(aRoot, "late.json").apply { parentFile!!.mkdirs(); writeText("stale") }
            assertTrue(Practice.erase(c, token)); assertTrue("replayed", Practice.erase(c, token))
            assertFalse("A is gone", aRoot.exists()); assertTrue("B is untouched", Practice.root(c).walkTopDown().any { it.isFile })
            assertTrue(on { store.list() }.none { it.text.contains("stale") })
            sees("Learn Folio")
        }
    }

    @Test fun aRemovalThatFailsIsFinishedOnRetry() {
        val c = ins.targetContext
        practice(2) { tap("Find in my notes"); sees("Your notes say") }
        val aRoot = Practice.root(c); Practice.markDeletion(c)
        val locked = File(aRoot, "locked").apply { mkdirs(); File(this, "f").writeText("x"); setWritable(false) }
        assertFalse("one file could not be removed", Practice.erase(c, Practice.pending(c))); assertTrue("so the deletion stays pending", Practice.deletionPending(c))
        locked.setWritable(true)
        assertTrue(Practice.erase(c, Practice.pending(c))); assertTrue(gone())
    }
}
