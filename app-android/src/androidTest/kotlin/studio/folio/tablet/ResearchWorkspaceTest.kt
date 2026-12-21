package studio.folio.tablet

import android.app.UiAutomation
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Test

/** F5 on the tablet: a template from the menu, and the review queue with resolve and undo. */
class ResearchWorkspaceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    private fun waitFor(scenario: ActivityScenario<DeskFixtureActivity>, what: String, condition: (DeskFixtureActivity) -> Boolean) {
        repeat(200) { instrumentation.waitForIdleSync(); var ok = false; scenario.onActivity { ok = condition(it) }; if (ok) return; SystemClock.sleep(50) }
        throw AssertionError("Not reached: $what")
    }
    private fun press(text: String) {
        fun all(n: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = if (n == null) emptySequence() else sequenceOf(n) + (0 until n.childCount).asSequence().flatMap { all(n.getChild(it)) }
        repeat(60) {
            val node = all(automation.rootInActiveWindow).firstOrNull { it.text?.toString() == text }
            var target = node; while (target != null && !target.isClickable) target = target.parent
            if (target != null) { assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK)); return }
            SystemClock.sleep(100)
        }
        throw AssertionError("Nothing to press: $text")
    }

    @Test fun aTemplateMakesANewDraftAndTheQueueResolvesAndUndoes() {
        ActivityScenario.launch<DeskFixtureActivity>(Intent(context, DeskFixtureActivity::class.java).putExtra("fixture", uid())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            waitFor(scenario, "the page") { it.pageReady }
            var before = 0
            scenario.onActivity { a -> before = a.store.list().size; a.researchTemplates() }
            press("Draft outline")
            waitFor(scenario, "the outline opens") { it.doc.title == "Outline" && it.doc.kind == Kind.DRAFT }
            scenario.onActivity { a -> assertEquals(before + 1, a.store.list().size); assertTrue("## Objection" in a.doc.text) }
            var project = ""
            scenario.onActivity { a ->
                project = a.doc.project
                a.store.save(Doc(id = "qs", title = "Questions", project = project, text = "- [ ] Recount the March visits\n"))
                a.reviewQueuePanel()
            }
            press("Resolved")
            waitFor(scenario, "resolved") { a -> a.prefs.getStringSet("review.resolved", emptySet())!!.any { it.contains(":qs:") } }
            press("Undo")
            waitFor(scenario, "back in the queue") { a -> a.prefs.getStringSet("review.resolved", emptySet())!!.none { it.contains(":qs:") } }
        }
    }

    @Test fun resumeReturnsToTheDraftWithItsPaperBesideAtTheSamePage() {
        ActivityScenario.launch<DeskFixtureActivity>(Intent(context, DeskFixtureActivity::class.java).putExtra("fixture", uid())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            waitFor(scenario, "the page") { it.pageReady }
            var draft = Doc(); var paper = Doc(kind = Kind.PDF)
            scenario.onActivity { a ->
                val bytes = android.graphics.pdf.PdfDocument().let { d ->
                    repeat(3) { d.finishPage(d.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(300, 400, it + 1).create())) }
                    java.io.ByteArrayOutputStream().also { d.writeTo(it); d.close() }.toByteArray()
                }
                paper = a.store.save(Doc(title = "Field paper", kind = Kind.PDF, project = "Garden", pdfHash = a.store.putBlob(bytes.inputStream()),
                    pages = 3, pageText = listOf("", "", ""))).doc
                draft = a.store.save(Doc(title = "Garden draft", kind = Kind.DRAFT, project = "Garden", text = "Start")).doc
                a.open(draft, withPaper = paper, at = 1)
            }
            waitFor(scenario, "draft with paper beside") { it.doc.id == draft.id && it.split?.id == paper.id }
            scenario.onActivity { a -> a.open(a.store.save(Doc(title = "Elsewhere", project = "Other")).doc) }
            waitFor(scenario, "elsewhere") { it.doc.title == "Elsewhere" }
            scenario.onActivity { it.resumeProject() }
            press("Garden \u00b7 Garden draft")
            waitFor(scenario, "resumed") { it.doc.id == draft.id && it.split?.id == paper.id && it.splitNumber == 1 }
        }
    }

    private fun shell(command: String) = automation.executeShellCommand(command).use { f ->
        android.os.ParcelFileDescriptor.AutoCloseInputStream(f).readBytes() }

    @Test fun onAPhoneOneTapSwitchesBetweenANoteAndItsPaperAndBothKeepTheirPlace() {
        try {
            shell("wm size 600x1200")
            SystemClock.sleep(1500)
            ActivityScenario.launch<DeskFixtureActivity>(Intent(context, DeskFixtureActivity::class.java).putExtra("fixture", uid())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
                waitFor(scenario, "a narrow page") { it.pageReady && it.resources.configuration.screenWidthDp < 650 }
                var draft = Doc(); var paper = Doc(kind = Kind.PDF)
                scenario.onActivity { a ->
                    val bytes = android.graphics.pdf.PdfDocument().let { d ->
                        repeat(4) { d.finishPage(d.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(300, 400, it + 1).create())) }
                        java.io.ByteArrayOutputStream().also { d.writeTo(it); d.close() }.toByteArray()
                    }
                    paper = a.store.save(Doc(title = "Field paper", kind = Kind.PDF, project = "Garden", pdfHash = a.store.putBlob(bytes.inputStream()),
                        pages = 4, pageText = List(4) { "" })).doc
                    draft = a.store.save(Doc(title = "Garden draft", kind = Kind.DRAFT, project = "Garden", text = "One two three four")).doc
                    a.open(draft, withPaper = paper, at = 1)
                }
                waitFor(scenario, "the draft") { it.doc.id == draft.id && it.editor != null }
                scenario.onActivity { it.editor!!.setSelection(7) }
                fun switchTo(title: String) = scenario.onActivity { a -> val other = a.otherView(); assertEquals(title, other?.first) }.also { press("\u21c4  $title") }
                switchTo("Field paper")
                waitFor(scenario, "the paper at its page") { it.doc.id == paper.id && it.page == 1 }
                scenario.onActivity { a -> a.open(paper, target = 2) }
                waitFor(scenario, "a later page") { it.doc.id == paper.id && it.page == 2 }
                switchTo("Garden draft")
                waitFor(scenario, "the draft at its caret") { it.doc.id == draft.id && it.editor?.selectionEnd == 7 && it.split?.id == paper.id }
                switchTo("Field paper")
                waitFor(scenario, "the paper where it was left") { it.doc.id == paper.id && it.page == 2 }
            }
        } finally { shell("wm size reset"); SystemClock.sleep(1000) }
    }
}
