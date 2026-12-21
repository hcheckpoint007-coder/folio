package studio.folio.tablet

import android.app.UiAutomation
import android.content.Intent
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

/** F3 on the tablet: a revised edition found by DOI, and a citation moved to it on request. */
class VersionsFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    private fun pdf(pages: Int): ByteArray = PdfDocument().let { d ->
        repeat(pages) { d.finishPage(d.startPage(PdfDocument.PageInfo.Builder(300, 400, it + 1).create())) }
        ByteArrayOutputStream().also { d.writeTo(it); d.close() }.toByteArray()
    }
    private fun waitFor(scenario: ActivityScenario<DeskFixtureActivity>, what: String, condition: (DeskFixtureActivity) -> Boolean) {
        repeat(200) { instrumentation.waitForIdleSync(); var ok = false; scenario.onActivity { ok = condition(it) }; if (ok) return; SystemClock.sleep(50) }
        throw AssertionError("Not reached: $what")
    }
    private fun press(prefix: String) {
        repeat(60) {
            val node = automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(prefix).orEmpty()
                .firstOrNull { it.text?.toString()?.startsWith(prefix) == true && it.className?.contains("Button") == true }
            if (node != null) { assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK)); return }
            SystemClock.sleep(100)
        }
        throw AssertionError("No button $prefix")
    }

    @Test fun aRevisedEditionIsFoundByDoiAndACitationMovesToItOnRequest() {
        val quote = "Visits doubled in the hour after sunrise."
        ActivityScenario.launch<DeskFixtureActivity>(Intent(context, DeskFixtureActivity::class.java).putExtra("fixture", uid())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            waitFor(scenario, "the page") { it.pageReady }
            var original = Doc(kind = Kind.PDF); var excerptId = ""; var draftId = ""
            scenario.onActivity { a ->
                val first = a.store.putBlob(pdf(2).inputStream()); val second = a.store.putBlob(pdf(3).inputStream())
                val e = Excerpt(sourceId = "orig", hash = first, page = 1, label = "2", rects = emptyList(), quote = quote)
                original = a.store.save(Doc(id = "orig", title = "Morning visits", kind = Kind.PDF, pdfHash = first, pages = 2,
                    pageText = listOf("Methods", quote), source = Source(doi = "10.5555/example.wren", date = "2024"), excerpts = listOf(e))).doc
                a.store.save(Doc(id = "rev", title = "Morning visits (revised)", kind = Kind.PDF, pdfHash = second, pages = 3,
                    pageText = listOf("Preface", "Methods", quote), source = Source(doi = "https://doi.org/10.5555/Example.Wren", date = "2025")))
                a.store.save(Doc(id = "other", title = "Morning visits", kind = Kind.PDF, pdfHash = second, pages = 3,
                    pageText = listOf("", "", ""), source = Source(doi = "10.5555/another")))
                excerptId = e.id
                draftId = a.store.save(Doc(kind = Kind.DRAFT, title = "Draft", text = "> $quote\n\n[Wren, p. 2](folio://excerpt/${e.id})\n")).doc.id
                a.open(original)
            }
            waitFor(scenario, "the paper is open") { it.doc.id == "orig" }
            scenario.onActivity { it.paperVersions() }
            press("Move citation here")
            waitFor(scenario, "the draft cites the revised edition") { a -> a.store.get(draftId)!!.text.let { "p. 3](folio://excerpt/" in it && excerptId !in it } }
            scenario.onActivity { a ->
                val revised = a.store.get("rev")!!
                val moved = revised.excerpts.single()
                assertEquals(2, moved.page); assertTrue("no rectangle crosses files", moved.rects.isEmpty())
                assertTrue("the original keeps its passage", a.store.get("orig")!!.excerpts.any { it.id == excerptId })
                assertTrue("a matching title with another DOI is not a version", a.store.get("other")!!.excerpts.isEmpty())
            }
        }
    }
}
