package studio.folio.tablet

import android.content.Intent
import android.os.SystemClock
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Test

/** A draft looks formatted while it is written, and stays the same text, character for character. */
class DraftEditorTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private fun withDraft(text: String, body: (ActivityScenario<DeskFixtureActivity>) -> Unit) =
        ActivityScenario.launch<DeskFixtureActivity>(Intent(ins.targetContext, DeskFixtureActivity::class.java).putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { run ->
            until(run, "the app") { it.status != null }
            run.onActivity { a -> a.store.save(Doc(id = "d", title = "D", kind = Kind.DRAFT, text = text)); a.open(a.store.get("d")!!) }
            until(run, "the draft") { it.doc.id == "d" && it.editor?.isLaidOut == true }
            body(run)
        }
    private fun until(run: ActivityScenario<DeskFixtureActivity>, what: String, ok: (DeskFixtureActivity) -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000; var done = false
        while (!done && SystemClock.uptimeMillis() < end) { run.onActivity { done = ok(it) }; if (!done) SystemClock.sleep(40) }
        assertTrue("Timed out waiting for $what", done)
    }
    /** What a person sees: the text without the characters that take no room. */
    private fun seen(a: DeskFixtureActivity): String { val t = a.editor!!.text; val out = StringBuilder(); var i = 0
        while (i < t.length) { val s = t.getSpans(i, i + 1, ReplacementSpan::class.java).firstOrNull { t.getSpanStart(it) <= i && t.getSpanEnd(it) > i }
            if (s == null) { out.append(t[i]); i++ } else { out.append(if (s is CheckMark) (if (s.done) "☑ " else "☐ ") else if (s.javaClass.simpleName == "Bullet") "• " else ""); i = t.getSpanEnd(s) } }
        return out.toString() }

    private val text = "# Title\n\nSome **bold** and *slanted* words [Wren, p. 2](folio://excerpt/e1).\n- one\n- [ ] task\n- [x] done\n> said\n```\n# not a **title**\n```\n2 * 3 * 4 and snake_case\nlast"

    @Test fun signsHideExceptOnTheLineBeingWrittenAndTheTextNeverChanges() = withDraft(text) { run ->
        run.onActivity { a ->
            val e = a.editor!!; e.setSelection(e.text.length)
            assertEquals("Title\n\nSome bold and slanted words Wren, p. 2.\n• one\n☐ task\n☑ done\nsaid\n```\n# not a **title**\n```\n2 * 3 * 4 and snake_case\nlast", seen(a))
            e.setSelection(text.indexOf("bold"))
            assertTrue("The signs of this line can be edited", "Some **bold** and *slanted* words [Wren, p. 2](folio://excerpt/e1)." in seen(a) && seen(a).startsWith("Title\n"))
            e.setSelection(2); assertTrue(seen(a).startsWith("# Title\n") && "Some bold" in seen(a))
            for (i in 0..text.length) e.setSelection(i)
            assertEquals(text, e.text.toString()); assertEquals("Looking changes nothing", text, a.doc.text)
        }
    }

    @Test fun typingFormatsAtOnceAndIsSavedAsPlainMarkdown() = withDraft("start") { run ->
        run.onActivity { a -> val e = a.editor!!; e.setSelection(5); for (c in "\n## Next\n**now**\nend") e.append(c.toString())
            assertEquals("start\nNext\nnow\nend", seen(a))
            assertTrue(e.text.getSpans(0, e.text.length, StyleSpan::class.java).size >= 2) }
        until(run, "the save") { it.store.get("d")!!.text == "start\n## Next\n**now**\nend" }
        run.onActivity { a -> a.undo() }
        until(run, "undo") { it.editor!!.text.toString() != "start\n## Next\n**now**\nend" }
    }

    @Test fun aTapTicksATaskAndAnotherTapClearsIt() = withDraft("Plan\n\n- [ ] Recount the visits\n\nend") { run ->
        run.onActivity { it.editor!!.setSelection(0) }
        fun tap() = run.onActivity { a ->
            val e = a.editor!!; val box = e.text.getSpans(0, e.text.length, CheckMark::class.java).single(); val at = e.text.getSpanStart(box); val l = e.layout; val row = l.getLineForOffset(at)
            val x = l.getPrimaryHorizontal(at) + e.totalPaddingLeft + a.dp(10); val y = (l.getLineTop(row) + l.getLineBottom(row)) / 2f + e.totalPaddingTop - e.scrollY; val t = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(t, t + 30, action, x, y, 0).let { m -> e.dispatchTouchEvent(m); m.recycle() }
        }
        tap(); until(run, "a tick") { it.editor!!.text.contains("- [x] Recount") && it.store.get("d")!!.text.contains("- [x] Recount") }
        tap(); until(run, "no tick") { it.editor!!.text.contains("- [ ] Recount") }
        run.onActivity { assertEquals("The cursor stayed where it was", 0, it.editor!!.selectionStart) }
    }

    @Test fun aLongDraftStaysQuickAndAVeryLongOneStaysPlain() {
        val long = (1..1200).joinToString("\n") { "Line $it has **bold** words and a [link](folio://doc/x) in it." }
        withDraft(long) { run -> run.onActivity { a ->
            val e = a.editor!!; e.setSelection(e.text.length / 2); val start = System.nanoTime(); repeat(40) { e.text.insert(e.selectionStart, "a") }
            val each = (System.nanoTime() - start) / 40e6
            // The same typing in Android's own field, without any formatting, on the same machine.
            val plain = android.widget.EditText(a).apply { layoutParams = android.view.ViewGroup.LayoutParams(e.width, e.height); setText(long); measure(android.view.View.MeasureSpec.makeMeasureSpec(e.width, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(e.height, android.view.View.MeasureSpec.EXACTLY)); layout(0, 0, e.width, e.height); setSelection(text.length / 2) }
            val from = System.nanoTime(); repeat(40) { plain.text.insert(plain.selectionStart, "a") }; val bare = (System.nanoTime() - from) / 40e6
            println("DRAFT ${long.length} characters, $each ms a letter, $bare ms without formatting"); assertTrue("$each ms, $bare ms without formatting", each < bare + 12)
        } }
        withDraft("**x** ".repeat(STYLED_MOST / 5)) { run -> run.onActivity { a -> assertEquals(0, a.editor!!.text.getSpans(0, 5000, ReplacementSpan::class.java).size) } }
    }
}
