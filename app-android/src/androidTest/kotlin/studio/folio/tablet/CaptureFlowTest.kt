package studio.folio.tablet

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.Kind
import folio.uid
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** F1: user-initiated shares into a disposable profile. Nothing is fetched; no provider is involved. */
class CaptureFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    private fun share(fixture: String, build: Intent.() -> Unit) = Intent(context, DeskFixtureActivity::class.java)
        .setAction(Intent.ACTION_SEND).putExtra("fixture", fixture).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply(build)

    private fun waitFor(scenario: ActivityScenario<DeskFixtureActivity>, what: String, condition: (DeskFixtureActivity) -> Boolean) {
        repeat(200) {
            instrumentation.waitForIdleSync()
            var ok = false
            scenario.onActivity { ok = condition(it) }
            if (ok) return
            SystemClock.sleep(50)
        }
        throw AssertionError("Not reached: $what")
    }

    private fun button(label: String): AccessibilityNodeInfo? {
        repeat(60) {
            val found = automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label).orEmpty()
                .firstOrNull { it.text?.toString().equals(label, ignoreCase = true) && it.className?.contains("Button") == true }
            if (found != null) return found
            SystemClock.sleep(100)
        }
        return null
    }
    private fun press(label: String) = assertTrue("$label pressed", button(label)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)

    private fun inbox(a: MainActivity) = a.store.list(true).filter { it.project == "Inbox" && !it.deleted && it.text.startsWith("Captured") || it.kind == Kind.PDF && it.title.startsWith("Shared") }

    @Test fun aPassageWithItsPageIsPreviewedSavedOnceAndCanBeSavedAgainOnPurpose() {
        val fixture = uid()
        val intent = share(fixture) {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Retrieval beats rereading.\nIt lasts.\nhttps://example.org/study")
            putExtra(Intent.EXTRA_SUBJECT, "A study")
        }
        ActivityScenario.launch<DeskFixtureActivity>(intent).use { scenario ->
            press("Save")
            waitFor(scenario, "the passage is saved") { inbox(it).size == 1 }
            scenario.onActivity { a ->
                val note = inbox(a).single()
                assertEquals("A study", note.title)
                assertEquals("https://example.org/study", note.source.url)
                assertTrue(note.text, note.text.contains("Source: https://example.org/study\n\n> Retrieval beats rereading.\n> It lasts.\n"))
                assertEquals(Kind.NOTE, note.kind); assertFalse(note.localOnly)
            }
            // Coming back after the activity is recreated does not save it a second time.
            scenario.recreate()
            SystemClock.sleep(800)
            assertNull("no second preview after recreation", button("Save"))
            scenario.onActivity { assertEquals(1, inbox(it).size) }
            // The same item shared again is an intentional duplicate.
            scenario.onActivity { it.receiveShared(sharedItem(intent)!!) }
            press("Save")
            waitFor(scenario, "the second copy") { inbox(it).size == 2 }
        }
    }

    @Test fun cancellingAndMalformedSharesLeaveNothingBehind() {
        val fixture = uid()
        ActivityScenario.launch<DeskFixtureActivity>(share(fixture) { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, "A passage to drop") }).use { scenario ->
            press("Cancel")
            SystemClock.sleep(500)
            scenario.onActivity { assertEquals(0, inbox(it).size) }
            for (bad in listOf(
                share(fixture) { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, "   ") },
                share(fixture) { type = "image/png"; putExtra(Intent.EXTRA_STREAM, Uri.fromFile(File("/sdcard/x.png"))) },
                share(fixture) { type = "application/zip"; putExtra(Intent.EXTRA_STREAM, Uri.parse("content://x/y")) },
            )) assertNull("refused before anything is read: ${bad.type}", sharedItem(bad))
            scenario.onActivity { assertEquals(0, inbox(it).size) }
        }
    }

    @Test fun aSharedPdfIsPreviewedBeforeItIsSavedAndCancellingAddsNothing() {
        val folder = File(context.cacheDir, "selected").apply { mkdirs() }
        val pdf = File(folder, "Field report.pdf")
        android.graphics.pdf.PdfDocument().let { d -> repeat(3) { d.finishPage(d.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(300, 400, it + 1).create())) }; pdf.outputStream().use(d::writeTo); d.close() }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".selection", pdf)
        fun sent(fixture: String) = share(fixture) { type = "application/pdf"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val fixture = uid()
        ActivityScenario.launch<DeskFixtureActivity>(sent(fixture)).use { scenario ->
            assertNotNull("the preview", button("Save"))
            scenario.onActivity { a -> assertTrue("nothing is saved yet", a.store.list(true).none { it.kind == Kind.PDF }) }
            press("Cancel")
            instrumentation.waitForIdleSync()
            scenario.onActivity { a -> assertTrue(a.store.list(true).none { it.kind == Kind.PDF }); a.receiveShared(sharedItem(sent(fixture))!!) }
            press("Save")
            waitFor(scenario, "the paper opens") { it.doc.kind == Kind.PDF }
            scenario.onActivity { a -> assertEquals("Field report", a.doc.title); assertEquals("Inbox", a.doc.project); assertEquals(3, a.doc.pages) }
        }
        pdf.delete()
    }

    @Test fun aSharedImageBecomesAOnePagePaperAndAnUnreadableOneAddsNothing() {
        val fixture = uid()
        val folder = File(context.cacheDir, "selected").apply { mkdirs() }
        val png = File(folder, "capture-${uid()}.png")
        Bitmap.createBitmap(3000, 2000, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(40, 90, 80)) }
            .also { b -> png.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val authority = context.packageName + ".selection"
        val uri = FileProvider.getUriForFile(context, authority, png)
        ActivityScenario.launch<DeskFixtureActivity>(share(fixture) {
            type = "image/png"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }).use { scenario ->
            press("Save")
            waitFor(scenario, "the image is saved") { a -> a.store.list(true).any { it.kind == Kind.PDF && it.project == "Inbox" } }
            scenario.onActivity { a ->
                val paper = a.store.list(true).single { it.kind == Kind.PDF && it.project == "Inbox" }
                assertEquals(1, paper.pages); assertTrue(a.store.blob(paper.pdfHash!!).length() > 1000)
                assertFalse("the title is the file name, never its path", paper.title.contains("/"))
            }
            // It is removed right after the paper is saved, so it may still be there in the instant the paper shows up. It must go.
            waitFor(scenario, "the temporary copy is gone") { a -> File(a.cacheDir, "capture").listFiles().orEmpty().isEmpty() }
            // A share whose file has gone (an expired or broken grant) is reported and adds nothing.
            val gone = FileProvider.getUriForFile(context, authority, File(folder, "missing-${uid()}.png"))
            scenario.onActivity { it.receiveShared(sharedItem(share(fixture) { type = "image/png"; putExtra(Intent.EXTRA_STREAM, gone) })!!) }
            press("Save")
            SystemClock.sleep(1500)
            scenario.onActivity { a -> assertEquals(1, a.store.list(true).count { it.kind == Kind.PDF && it.project == "Inbox" }) }
        }
        png.delete()
    }

    private fun setField(hint: String, value: String) {
        repeat(60) {
            fun all(n: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = if (n == null) emptySequence()
                else sequenceOf(n) + (0 until n.childCount).asSequence().flatMap { all(n.getChild(it)) }
            val node = all(automation.rootInActiveWindow).firstOrNull { it.className?.contains("EditText") == true && it.contentDescription?.toString() == hint }
            if (node != null) {
                val args = android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
                assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)); return
            }
            SystemClock.sleep(100)
        }
        throw AssertionError("No field $hint")
    }
    private fun pressFirst(label: String) {
        repeat(60) {
            val node = automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label).orEmpty()
                .firstOrNull { it.text?.toString() == label && it.className?.contains("Button") == true }
            if (node != null) { assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK)); return }
            SystemClock.sleep(100)
        }
        throw AssertionError("No button $label")
    }

    @Test fun theInboxFilesRemovesAndUndoesByTheDayItemsArrived() {
        val fixture = uid()
        ActivityScenario.launch<DeskFixtureActivity>(Intent(context, DeskFixtureActivity::class.java).putExtra("fixture", fixture)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            waitFor(scenario, "the page") { it.pageReady }
            var keep = ""; var drop = ""
            scenario.onActivity { a ->
                keep = a.store.save(folio.capture.Capture.note(folio.capture.Capture.parts(folio.capture.Capture.Incoming("Keep this passage")))).doc.id
                SystemClock.sleep(30)
                drop = a.store.save(folio.capture.Capture.note(folio.capture.Capture.parts(folio.capture.Capture.Incoming("Drop this passage")))).doc.id
                a.captureInbox()
            }
            assertNotNull("grouped under the day they arrived", run { var n: AccessibilityNodeInfo? = null
                repeat(40) { n = automation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Today")?.firstOrNull(); if (n != null) return@run n; SystemClock.sleep(100) }; n })
            // File the newest item (it is listed first), then undo it.
            pressFirst("File\u2026")
            setField("Project to file into", "Field study")
            pressFirst("File")
            waitFor(scenario, "filed") { it.store.get(drop)?.project == "Field study" }
            pressFirst("Undo")
            waitFor(scenario, "back in Inbox") { it.store.get(drop)?.project == "Inbox" }
            // Remove sends it to Trash; Undo brings it back.
            pressFirst("Remove")
            waitFor(scenario, "in Trash") { it.store.get(drop)?.deleted == true }
            pressFirst("Undo")
            waitFor(scenario, "restored") { it.store.get(drop)?.deleted == false }
            scenario.onActivity { a -> assertEquals("Inbox", a.store.get(keep)?.project) }
        }
    }
}
