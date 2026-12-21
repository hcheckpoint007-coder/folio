package studio.folio.tablet

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Learn Folio, every lesson walked to its end with the tap alternatives a person without a pen would use. It runs in a practice library of its own:
 * the person's library is neither opened nor written, nothing is connected, and every first example is labelled as prepared.
 */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class LearnFolioTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val files get() = ins.targetContext.filesDir
    private val photos = InstrumentationRegistry.getArguments().getString("gallery") != null

    /** A practice notebook that starts empty. Only the practice profile is removed; nothing else on the device is touched. */
    @Before fun fresh() {
        File(files, "practice").takeIf { it.isDirectory && it.name == "practice" }?.deleteRecursively()
        ins.targetContext.getSharedPreferences("folio-practice", 0).edit().clear().commit()
    }

    private inner class Run(val s: ActivityScenario<PracticeActivity>) {
        fun <T> on(fn: PracticeActivity.() -> T): T { var out: T? = null; s.onActivity { out = it.fn() }; @Suppress("UNCHECKED_CAST") return out as T }
        fun views(): List<View> = on { fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
            (all(window.decorView) + sheets.filter { it.isShowing }.flatMap { all(it.window!!.decorView) }).filter { it.isShown } }
        fun texts() = views().filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotBlank() }
        fun until(what: String, test: () -> Boolean) {
            repeat(160) { ins.waitForIdleSync(); if (test()) return; SystemClock.sleep(50) }
            snap("learn-failed"); fail("Waited for $what. On screen: " + texts().joinToString(" | ").take(900))
        }
        fun sees(t: String) = until("“$t”") { texts().any { t in it } }
        fun tap(t: String) {
            until("a control “$t”") { views().any { (it as? TextView)?.text?.toString() == t } }
            on { val v = views().last { (it as? TextView)?.text?.toString() == t }; var at: View? = v; while (at != null && !at.hasOnClickListeners()) at = at.parent as? View; requireNotNull(at) { "“$t” cannot be tapped" }.performClick() }
            ins.waitForIdleSync()
        }
        fun type(t: String) { on { views().filterIsInstance<EditText>().last().setText(t) }; ins.waitForIdleSync() }
        fun closeSheets() { on { sheets.filter { it.isShowing }.forEach { it.dismiss() } }; ins.waitForIdleSync() }
        fun step(n: Int, of: Int) = sees("Step $n of $of")
        fun done() = sees("Lesson done.")
        fun snap(name: String) { if (!photos) return; on { val v = window.decorView; val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b))
            File(filesDir, "gallery").apply { mkdirs() }.resolve("e-$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } } }
    }
    private fun lesson(n: Int, block: Run.() -> Unit) {
        val i = Intent(ins.targetContext, PracticeActivity::class.java).putExtra(PracticeActivity.LESSON, n).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<PracticeActivity>(i).use { s -> Run(s).apply { until("the lesson") { texts().any { if (n < 0) "Eight short lessons" in it else "Lesson ${n + 1} of 8" in it } }; block() } }
    }

    @Test fun theEightLessonsCanEachBeFinishedWithoutAPen() {
        val library = File(files, "library"); val before = library.walkTopDown().map { it.path to it.lastModified() }.toList()
        lesson(0) { step(1, 5); tap("Write it for me"); step(2, 5); tap("Choose another pen for me"); step(3, 5); tap("Erase the last mark for me"); step(4, 5); tap("Undo for me"); step(5, 5); tap("Next"); done(); snap("learn-1") }
        lesson(1) { sees("Prepared example"); tap("Select it for me"); step(2, 3); tap("Solve it for me"); sees("(x + 1)²"); closeSheets(); step(3, 3); tap("Graph it for me")
            until("a dial") { views().any { it is SeekBar } }; on { views().filterIsInstance<SeekBar>().first().performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null) }; closeSheets(); done(); snap("learn-2") }
        lesson(2) { tap("Find in my notes"); sees("Your notes say: “The feeder receives three visits per minute.”")
            on { edit(doc.copy(text = doc.text.replace("three visits", "four visits"))) }; step(2, 3); tap("Find in my notes"); sees("four visits per minute")
            step(3, 3); tap("Find in my notes"); sees("Folio does not guess."); done(); snap("learn-3") }
        lesson(3) { sees("Prepared example"); tap("Check it for me"); sees("Line 2 does not follow from line 1."); closeSheets(); step(2, 3); tap("Give me a hint"); sees("multiply the 2 by every term")
            tap("The 10 should have been halved"); sees("Not quite."); tap("The 2 was not multiplied by the 3"); step(3, 3); type("2x + 3 = 10"); tap("Check"); sees("does not follow yet")
            type("2x + 6 = 10"); tap("Check"); done(); snap("learn-4") }
        lesson(4) { tap("Open the morning record"); step(2, 4); tap("Open the afternoon record"); step(3, 4); tap("No: they cover different hours and give different rates"); step(4, 4); tap("Next"); done() }
        lesson(5) { step(1, 4); tap("Insert once"); step(2, 4); assertEquals(1, on { Regex("folio://doc/practice-morning").findAll(doc.text).count() })
            tap("Undo for me"); step(3, 4); tap("Redo for me"); step(4, 4); assertEquals("inserted once, never twice", 1, on { Regex("folio://doc/practice-morning").findAll(store.get("practice-summary")!!.text).count() }); tap("Open the source"); done(); snap("learn-6") }
        lesson(6) { type("17"); tap("Check"); sees("Not 17."); type("18"); tap("Check"); step(2, 3); type("20"); tap("Check"); step(3, 3); tap("Next"); done() }
        lesson(7) { sees("prepared example"); tap("Next"); tap("My Gemini subscription"); sees("Not quite."); tap("My OpenRouter account, separately"); step(3, 3); tap("Continue offline"); done(); snap("learn-8") }
        assertEquals("the person's library is neither created nor changed", before, library.walkTopDown().map { it.path to it.lastModified() }.toList())
    }

    /** The AI switch is one for the whole app. Practice neither turns it off for the library nor on. */
    @Test fun practiceNeverTouchesTheLibrarysAiSwitch() {
        val was = folio.assistant.Outside.allowed
        try {
            folio.assistant.Outside.allowed = true
            lesson(2) { assertTrue("opening practice leaves the library's choice", folio.assistant.Outside.allowed) }
            folio.assistant.Outside.allowed = false
            lesson(2) { on { allowOutside { } }; sees("Practice never contacts AI services"); assertFalse(folio.assistant.Outside.allowed) }
        } finally { folio.assistant.Outside.allowed = was }
    }

    /** What an outside review found: Resume later threw away work, and Back found the old answer and skipped ahead. */
    @Test fun resumingKeepsTheWorkAndBackWaitsForANewAnswer() {
        lesson(5) { step(1, 4); type("My own words about the morning."); tap("Insert once"); step(2, 4); tap("Resume later"); until("closed") { s.state == androidx.lifecycle.Lifecycle.State.DESTROYED } }
        lesson(-1) { tap("6. Keep what matters"); step(2, 4); assertTrue("the inserted words are still there", on { store.get("practice-summary")!!.text.contains("My own words about the morning.") }) }
        lesson(6) { type("18"); tap("Check"); step(2, 3); tap("Back"); step(1, 3); SystemClock.sleep(800); assertTrue("Back waits for a new answer", texts().any { "Step 1 of 3" in it }) }
    }

    @Test fun deletingPracticeRemovesItsLibraryIndexAndProgress() {
        lesson(2) { tap("Find in my notes"); step(2, 3) }
        assertTrue(File(files, "practice").isDirectory)
        lesson(-1) { tap("Delete practice notebook"); tap("Delete"); until("closed") { s.state == androidx.lifecycle.Lifecycle.State.DESTROYED } }
        val derivedAll = { File(ins.targetContext.noBackupFilesDir, "derived").listFiles { f -> f.name == "practice" || f.name.startsWith("practice-") }.orEmpty().toList() }
        val derived = object { fun exists() = derivedAll().isNotEmpty() }
        val end = SystemClock.uptimeMillis() + 5000; while ((File(files, "practice").exists() || derived.exists()) && SystemClock.uptimeMillis() < end) SystemClock.sleep(50)
        assertFalse(File(files, "practice").exists()); assertFalse(derived.exists())
        assertEquals(-1, ins.targetContext.getSharedPreferences("folio-practice", 0).getInt("lesson", -1))
    }

    @Test fun practiceIsNeverConnectedAndKeepsItsPlace() {
        lesson(2) {
            assertTrue("no AI choice exists in practice", on { directAI.choices().isEmpty() })
            assertTrue("its own library", File(files, "practice").isDirectory)
            tap("Find in my notes"); step(2, 3)
            on { recreate() }; until("the card again") { texts().any { "Lesson 3 of 8" in it } }; step(2, 3)
            tap("Resume later"); until("closed") { s.state == androidx.lifecycle.Lifecycle.State.DESTROYED }
        }
        lesson(-1) { for (i in 1..8) sees("$i. "); sees("Delete practice notebook") }
    }
}
