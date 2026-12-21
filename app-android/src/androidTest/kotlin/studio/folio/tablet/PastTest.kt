package studio.folio.tablet

import folio.*
import folio.compute.*
import org.junit.Assert.*
import org.junit.Test

/** A sentence and a calculated line tell how they came to say what they say, and looking changes neither. */
internal class PastTest : WindowWalk() {
    private fun Walk.keep(id: String, change: (Doc) -> Doc) { var done = false; on { work({ val base = store.get(id)!!; store.save(change(base), base) }) { done = true } }; until("saved") { done }; android.os.SystemClock.sleep(15) }
    private fun Walk.load(id: String) { var done = false; on { work({ store.get(id)!! }) { open(it); done = true } }; until("opened") { done && doc.id == id } }

    @Test fun aSentenceTellsItsStory() = walk {
        val e = Excerpt(id = "q1", sourceId = "roe", hash = "", page = 1, label = "2", rects = listOf(Rect(.1f, .1f, .8f, .14f)), quote = "Recall after a day was higher when people had tested themselves."); var ready = false
        on { work({ val pdf = android.graphics.pdf.PdfDocument().let { d -> repeat(2) { d.finishPage(d.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(300, 400, it + 1).create())) }; java.io.ByteArrayOutputStream().also { d.writeTo(it); d.close() }.toByteArray().inputStream() }
            val hash = store.putBlob(pdf); store.save(Doc(id = "roe", title = "Testing", kind = Kind.PDF, project = "Memory", pdfHash = hash, pages = 2, pageText = listOf("", e.quote), source = Source(author = "Roe", date = "2024"), excerpts = listOf(e.copy(hash = hash))))
            store.save(Doc(id = "d", title = "Draft", kind = Kind.DRAFT, project = "Memory", text = "Testing oneself seems to help memory.\n")) }) { ready = true } }; until("the notes") { ready }
        keep("d") { it.copy(text = "Testing oneself seems to help memory for at least a day.\n") }; keep("d") { it.copy(text = "Testing oneself seems to help memory for at least a day [Roe 2024, p. 2](folio://excerpt/q1).\n") }; load("d"); until("the editor") { editor != null }
        val head = on { store.headId("d") }; val count = on { store.history("d").size }; on { editor!!.setSelection(5); sentencePast() }
        sees("How it came to this"); for (w in listOf("Written", "Reworded", "Source added")) until(w) { texts().any { it.startsWith(w) } }; sees("Without a source."); sees("Recall after a day was higher"); sees("Today: nothing Folio checks speaks against it."); snap("p1-sentence")
        tap("See the note as it was".let { s -> on { views().first { it.contentDescription?.startsWith(s) == true }.contentDescription.toString() } }); until("the first version") { android.view.inspector.WindowInspector.getGlobalWindowViews().size > 1 }; snap("p2-then")
        ins.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); assertEquals(head, on { store.headId("d") }); assertEquals(count, on { store.history("d").size })
    }

    @Test fun aCalculatedLineTellsWhatMovedIt() = walk {
        fun line(id: String, y: Float, words: String) = setInType(words, 100f, y, 18f, 0, y.toLong(), 0xff202622.toInt(), null).copy(id = id)
        var ready = false
        on { work({ store.save(Doc(id = "n", title = "Costs", strokes = listOf(line("r", 200f, "Cost = Price × Days"), line("p", 240f, "Price = 12.50 USD"), line("q", 280f, "Days = 40")))) }) { ready = true } }; until("the note") { ready }
        keep("n") { d -> listOf("r" to "Cost = Price × Days", "p" to "Price = 12.50 USD", "q" to "Days = 40").fold(d) { a, (i, t) -> a.confirmLine(setOf(i), t, "2026-12-19") } }; keep("n") { it.confirmLine(setOf("q"), "Days = 30", "2026-12-19") }; load("n"); until("the result") { sheet.results.any { it.text == "= 375 USD" } }
        // Without touching the page: the command a screen reader offers.
        assertTrue(on { sheet.createAccessibilityNodeInfo().contentDescription.toString() }.contains("Cost: 375 USD")); on { sheet.execute(PageAction.SUMS) }; sees("Calculations"); snap("p3-all"); tap("Cost, 375 USD"); sees("12.50 USD × 30"); tap("How this changed")
        sees("Days = 40 → 500 USD"); sees("Days = 30 → 375 USD"); sees("Today: nothing it rests on has changed."); snap("p4-line"); tap("Back"); sees("12.50 USD × 30")
    }
}
