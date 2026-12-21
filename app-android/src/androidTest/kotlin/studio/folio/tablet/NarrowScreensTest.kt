package studio.folio.tablet

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import folio.capture.Capture
import org.junit.Assert.*
import org.junit.Test

/** The screens added after the four milestones, on a 360 dp phone with text at 200 %. Measured from the laid-out views. */
class NarrowScreensTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private fun shell(command: String) = automation.executeShellCommand(command).use { f -> ParcelFileDescriptor.AutoCloseInputStream(f).readBytes().decodeToString().trim() }
    private fun waitFor(scenario: ActivityScenario<DeskFixtureActivity>, what: String, condition: (DeskFixtureActivity) -> Boolean) {
        repeat(400) { instrumentation.waitForIdleSync(); var ok = false; scenario.onActivity { ok = condition(it) }; if (ok) return; SystemClock.sleep(50) }
        throw AssertionError("Not reached: $what")
    }
    private fun all(v: View): Sequence<View> = sequenceOf(v) + if (v is ViewGroup) (0 until v.childCount).asSequence().flatMap { all(v.getChildAt(it)) } else emptySequence()
    private fun top() = WindowInspector.getGlobalWindowViews().last { it.isShown }

    /** Everything wrong with the front window, in words. */
    private fun problems(name: String): List<String> {
        val root = top(); val width = root.width; val least = 40 * root.resources.displayMetrics.density; val out = ArrayList<String>()
        for (v in all(root)) {
            if (!v.isShown || v.width == 0) continue
            val at = IntArray(2).also(v::getLocationInWindow); val label = (v as? TextView)?.text?.toString()?.take(40) ?: v.contentDescription?.toString()?.take(40) ?: continue
            if (label.isBlank()) continue
            // A strip that scrolls sideways is meant to go on past the edge.
            val strip = generateSequence(v.parent) { it.parent }.any { it is android.widget.HorizontalScrollView }
            if (!strip && (at[0] < 0 || at[0] + v.width > width)) out += "$name: \"$label\" runs from ${at[0]} to ${at[0] + v.width} on a $width wide window"
            if (v is TextView && v.isClickable && v.hasOnClickListeners()) {
                val l = v.layout
                if (l != null && (0 until l.lineCount).any { l.getEllipsisCount(it) > 0 || l.getLineMax(it) > v.width - v.compoundPaddingLeft - v.compoundPaddingRight + 1 } && !label.startsWith("\u21c4")) out += "$name: the label \"$label\" is cut off"
                if (l != null && l.height > v.height - v.compoundPaddingTop - v.compoundPaddingBottom + 1) out += "$name: the label \"$label\" is taller than its button"
                if (v.height < least) out += "$name: \"$label\" is only ${v.height} high"
            }
        }
        return out
    }

    @Test fun everyNewScreenFitsANarrowPhoneAtTwiceTheTextSize() {
        val size = shell("wm size"); val density = shell("wm density"); val scale = shell("settings get system font_scale")
        assertTrue("an untouched screen: $size", "Override" !in size)
        try {
            shell("wm size 720x1280"); shell("wm density 320"); shell("settings put system font_scale 2.0")
            ActivityScenario.launch<DeskFixtureActivity>(Intent(context, DeskFixtureActivity::class.java).putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
                waitFor(scenario, "a narrow page with large text") { it.pageReady && it.resources.configuration.screenWidthDp <= 360 && it.resources.configuration.fontScale == 2f }
                val bad = ArrayList<String>()
                fun look(name: String, sign: String, open: (DeskFixtureActivity) -> Unit) {
                    scenario.onActivity(open)
                    waitFor(scenario, "$name: $sign") { all(top()).any { v -> v.isShown && ((v as? TextView)?.text?.contains(sign) == true || v.contentDescription?.contains(sign) == true) } }
                    waitFor(scenario, "$name has arrived") { top().scaleX == 1f && top().alpha == 1f && !Motion.moving }
                    scenario.onActivity { bad += problems(name) }
                    // Back goes to the window with the focus. Sent any sooner it would reach the note behind this one.
                    waitFor(scenario, "$name has the focus") { top().hasWindowFocus() }
                    instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                    waitFor(scenario, "$name closed") { a -> a.pageList == null && top() === a.window.decorView }
                }
                var paper = Doc(kind = Kind.PDF); var other = Doc(kind = Kind.PDF)
                scenario.onActivity { a ->
                    fun pdf(n: Int) = android.graphics.pdf.PdfDocument().let { d -> repeat(n) { d.finishPage(d.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(300, 400, it + 1).create())) }
                        java.io.ByteArrayOutputStream().also { d.writeTo(it); d.close() }.toByteArray().inputStream() }
                    val long = "Morning visits at a garden feeder over a whole season of counting"
                    val e = Excerpt(id = "e1", sourceId = "p1", hash = a.store.putBlob(pdf(3)), page = 1, label = "2", rects = emptyList(), quote = "Visits doubled in the hour after sunrise.")
                    paper = a.store.save(Doc(id = "p1", title = long, kind = Kind.PDF, project = "Garden", pdfHash = e.hash, pages = 3, pageText = listOf("", e.quote, ""), source = Source(doi = "10.5555/a.b", author = "Wren, Ada and others", date = "2024"), excerpts = listOf(e))).doc
                    other = a.store.save(Doc(id = "p2", title = "$long (revised edition)", kind = Kind.PDF, project = "Garden", pdfHash = a.store.putBlob(pdf(4)), pages = 4, pageText = listOf("", "", e.quote, ""), source = Source(doi = "10.5555/a.b", date = "2025"))).doc
                    a.store.save(folio.research.linkVersions(a.store.get("p1")!!, a.store.save(Doc(id = "p3", title = "Linked preprint", kind = Kind.PDF, project = "Garden", pdfHash = a.store.putBlob(pdf(2)), pages = 2, pageText = listOf("", ""))).doc).let { (one, three) -> a.store.save(three, a.store.get("p3")!!); one }, a.store.get("p1")!!)
                    a.store.save(Doc(id = "d1", title = "Draft about feeders", kind = Kind.DRAFT, project = "Garden", text = "- [ ] Recount the March visits before Friday\n\n[Wren, p. 2](folio://excerpt/e1)\n"))
                    a.store.save(Capture.note(Capture.parts(Capture.Incoming("A shared passage about spacing\nhttps://example.org/a-rather-long-address/with/many/parts", "A shared article with a long title"))))
                }
                look("Home", "Projects") { it.home() }
                look("Research", "Visits doubled in the hour") { it.research("When did visits double at the garden feeder?") }
                look("Inbox", "File") { it.captureInbox() }
                look("Scanned page search", "Reading: off") { it.scannedPageSearch() }
                look("Save passage", "Save in") { it.receiveShared(Shared.Text(Capture.Incoming("A passage\nhttps://example.org/x", "Title"))) }
                look("Save paper", "Save in") { it.receiveShared(Shared.Pdf(android.net.Uri.parse("content://${context.packageName}.selection/none.pdf"))) }
                look("Save image", "Save in") { it.receiveShared(Shared.Image(android.net.Uri.parse("content://${context.packageName}.selection/none.png"))) }
                scenario.onActivity { it.open(it.store.get("p1")!!) }
                waitFor(scenario, "the paper") { it.doc.id == "p1" && it.pageReady }
                look("Versions", "Unlink") { it.paperVersions() }
                look("Review queue", "Recount the March") { it.reviewQueuePanel() }
                look("Templates", "Comparison") { it.researchTemplates() }
                look("Resume", "Garden") { it.resumeProject() }
                look("Continuous view", "of 3") { it.continuousView() }
                // The strip that switches between a note and its paper.
                scenario.onActivity { it.open(it.store.get("d1")!!, withPaper = it.store.get("p1")) }
                waitFor(scenario, "the pair") { it.doc.id == "d1" && it.otherView() != null && it.editor != null }
                scenario.onActivity { bad += problems("Pane switch").filter { "\u21c4" in it } }
                println("NARROW ${bad.size} problems\n" + bad.joinToString("\n"))
                assertTrue(bad.joinToString("\n"), bad.isEmpty())
            }
        } finally {
            shell("wm size reset"); shell("wm density reset"); if (scale.toFloatOrNull() != null) shell("settings put system font_scale $scale") else shell("settings delete system font_scale")
        }
        assertEquals("the screen is as it was", density, shell("wm density"))
    }
}
