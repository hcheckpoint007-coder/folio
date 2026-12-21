package studio.folio.tablet

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.core.content.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import folio.assistant.Studio
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The studio's features with a local stand-in for the model. Nothing here contacts a service. */
class AiStudioTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private class Model(var reply: (String, String?) -> String) : AiProviderClient {
        class Sent(val question: String, val text: String?, val png: ByteArray?)
        val sent = java.util.Collections.synchronizedList(ArrayList<Sent>())
        override fun discover() = listOf(AiChoice(AiProvider.ROUTER, "fixture/vision", true, "Fixture", 1000, price = folio.answer.Price("0", "0")))
        override fun stream(choice: AiChoice, question: String, text: String?, png: ByteArray?, emit: (String) -> Unit) { sent += Sent(question, text, png); emit(reply(question, text)) }
        override fun cancel() {}
    }
    private fun windows(): List<View> = runCatching {
        val g = Class.forName("android.view.WindowManagerGlobal"); val i = g.getMethod("getInstance").invoke(null)
        @Suppress("UNCHECKED_CAST") (g.getDeclaredField("mViews").apply { isAccessible = true }.get(i) as List<View>).toList()
    }.getOrDefault(emptyList())
    private fun all(v: View): List<View> = if (v.visibility != View.VISIBLE) emptyList() else listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun top() = all(windows().last())
    private fun texts() = top().filterIsInstance<TextView>().map { it.text.toString() }

    private fun withModel(model: Model, body: (ActivityScenario<DeskFixtureActivity>) -> Unit) {
        val vault = AiVault(ins.targetContext); assumeTrue(vault.read("ROUTER.key") == null)
        vault.write("ROUTER.key", "sk-or-v1-" + "0f".repeat(32))
        try {
            ActivityScenario.launch<DeskFixtureActivity>(Intent(ins.targetContext, DeskFixtureActivity::class.java).putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { run ->
                until(run, "the editor") { it.status != null && it.shelf?.isLaidOut == true }
                run.onActivity { a -> folio.assistant.Outside.allowed = true; a.prefs.edit().putBoolean("ai.noSpend", false).commit(); a.directAI.close(); a.directAI = AiConnections(a, AiIdentity(a), true).apply { clients = { _, _ -> model } }; a.directAI.prepare {} }
                run.onActivity { a -> a.prefs.edit { remove("ai.recall") } }
                until(run, "the model") { it.directAI.choices().isNotEmpty().also { ok -> if (!ok) a(it) } }
                body(run)
            }
        } finally { vault.remove("ROUTER.key") }
    }
    private fun a(host: DeskFixtureActivity) { host.directAI.prepare { if (it != null) host.directAI.check(it) {} } }
    private fun until(run: ActivityScenario<DeskFixtureActivity>, what: String, check: (DeskFixtureActivity) -> Boolean) {
        val end = SystemClock.uptimeMillis() + 12_000; var ok = false; var seen = ""
        while (!ok && SystemClock.uptimeMillis() < end) { run.onActivity { ok = check(it); if (!ok) seen = runCatching { texts().toString() }.getOrDefault("") }; if (!ok) SystemClock.sleep(80) }
        assertTrue("Timed out waiting for $what. Visible: ${seen.take(700)}", ok)
    }
    private fun ActivityScenario<DeskFixtureActivity>.tap(text: String) {
        fun found() = top().filter { it is TextView && it.isClickable && it !is EditText }.let { all -> all.firstOrNull { (it as TextView).text.toString() == text } ?: all.firstOrNull { (it as TextView).text.toString().startsWith(text) } }
        until(this, "“$text”") { found() != null }; onActivity { found()!!.performClick() }
    }
    private fun word(id: String, y: Float, order: Long) = Stroke(id = id, order = order, samples = (0..30).map { Sample(120f + it * 8f, y + (it % 3) * 6f, it * 8L) })

    @Test fun theStudioListsEveryFeatureAndAPrivateNoteIsNeverOffered() = withModel(Model { _, _ -> "" }) { run ->
        run.onActivity { it.edit(it.doc.copy(title = "Birds", text = "Visits doubled.", strokes = listOf(word("a", 200f, 1)))); it.aiStudio() }
        for (name in listOf("Ask Folio", "Check my work on the page", "Turn handwriting into text", "Tidy up", "Title and tags", "Flashcards", "Test me", "Teach it back", "Listen as a conversation", "Review due cards",
            "Research this", "Find contradictions", "Compare papers", "Search the web", "Mind map", "Voice note", "AI account")) until(run, name) { texts().any { it.startsWith("$name\n") } }
        run.onActivity { a -> a.edit(a.doc.copy(localOnly = true)) }
        run.tap("Flashcards"); SystemClock.sleep(500)
        run.onActivity { assertFalse("Nothing opens for a private note", texts().any { it.startsWith("Send shares") }) }
    }

    @Test fun mistakesAreMarkedOnTheLineTheModelNamed() {
        val model = Model { _, _ -> "L2 FIX: the sign changes here\nL9 FIX: no such line" }
        withModel(model) { run ->
            run.onActivity { it.edit(it.doc.copy(strokes = listOf(word("a", 200f, 1), word("b", 420f, 2), word("c", 640f, 3)))); it.checkOnPage() }
            run.tap("Send"); run.tap("Show on the page")
            until(run, "one mark on the second line") { it.sheet.marks.size == 1 }
            run.onActivity { a ->
                // What the mark means must be readable: nothing of the page's own controls may lie over it.
                val bar = all(a.window.decorView).first { it.contentDescription == "What the check found" }
                fun place(v: View) = android.graphics.Rect().also { r -> val p = IntArray(2); v.getLocationInWindow(p); r.set(p[0], p[1], p[0] + v.width, p[1] + v.height) }
                assertTrue(all(bar).filterIsInstance<TextView>().any { "the sign changes here" in it.text })
                val over = all(a.window.decorView).filter { it !== bar && it.parent !== bar && it.isClickable && it !is InkPage && it.isShown }.filter { v -> android.graphics.Rect.intersects(place(v), place(bar)) && !generateSequence(v.parent) { it.parent }.any { it === bar } && place(v).height() < a.dp(120) }
                assertTrue("Covered by ${over.map { it.contentDescription ?: it.javaClass.simpleName }}", over.isEmpty())
            }
            run.onActivity { a -> val r = a.sheet.marks.single().first; assertTrue("$r", r.top * a.pageHeight in 405f..420f && r.bottom * a.pageHeight in 432f..450f); assertEquals(3, a.doc.strokes.size) }
            assertTrue("The picture went with numbered lines", model.sent.single().png!!.size > 1000 && model.sent.single().text == null)
            run.onActivity { a -> a.edit(a.doc.copy(title = "Changed")) }
            until(run, "marks gone with the change") { it.sheet.marks.isEmpty() }
        }
    }

    @Test fun anAnswerFromTheLibraryLinksToThePageItCameFromAndLeavesPrivateNotesOut() {
        val model = Model { _, _ -> "They doubled after sunrise [1]." }
        withModel(model) { run ->
            run.onActivity { a ->
                val pdf = android.graphics.pdf.PdfDocument().let { d -> repeat(3) { i -> d.finishPage(d.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(300, 400, i + 1).create())) }; java.io.ByteArrayOutputStream().also { d.writeTo(it); d.close() }.toByteArray().inputStream() }
                a.store.save(Doc(id = "paper", title = "Feeder study", kind = Kind.PDF, project = "Garden", pdfHash = a.store.putBlob(pdf), pages = 3, pageText = listOf("Methods", "Visits doubled in the hour after sunrise at every feeder.", "Thanks")))
                a.store.save(Doc(id = "secret", title = "Secret visits", kind = Kind.DRAFT, project = "Garden", text = "Visits after sunrise are my secret finding.", localOnly = true))
                val (passages, docs) = a.libraryPassages("When were visits after sunrise highest?", "Garden")
                assertEquals(listOf("paper" to 1), passages.map { it.doc to it.page }); assertEquals(listOf("paper"), docs.map { it.id })
                a.runAi(AiJob("From your notes", "When?", Studio.numbered(passages), docs) { out, answer -> out.mount(label("", 16).apply { this.text = linked(answer, passages) }); out.mount(button("[1] open") { openPassageOf(passages[0]) }) })
            }
            run.tap("Send"); run.tap("[1] open")
            until(run, "the page it came from") { it.doc.id == "paper" && it.page == 1 }
            assertTrue(model.sent.single().text!!.let { "Visits doubled" in it && "secret" !in it })
        }
    }

    @Test fun cardsComeBackWhenDueAndAMapIsDrawnAsInk() {
        withModel(Model { _, _ -> "Q: What doubled?\nA: Visits\nQ: When?\nA: After sunrise" }) { run ->
            run.onActivity { a ->
                a.store.save(Doc(id = "deck", title = "Cards", kind = Kind.DRAFT, tags = listOf(CARDS), text = "Q: What doubled?\nA: Visits\n\nQ: When?\nA: After sunrise"))
                assertEquals(2, a.dueCards().size); a.reviewDue()
            }
            run.tap("Show answer"); run.tap("Good"); run.tap("Show answer"); run.tap("Again"); run.tap("Show answer"); run.tap("Easy")
            until(run, "the end") { texts().any { it.startsWith("Done. 2 of 2") } }
            run.onActivity { a -> assertTrue("Both wait for another day", a.dueCards().isEmpty()) }
            val ink = mapInk(Studio.outline("Birds\n- Visits\n  - Sunrise\n- Feeders", "x"))
            assertEquals(listOf("Birds", "Visits", "Sunrise", "Feeders"), ink.map { it.transcript }.filter { it.isNotEmpty() })
            assertEquals("text, underline and three branches", 4 + 4 + 3, ink.size)
        }
    }

    @Test fun aQuizCountsTheRightAnswers() = withModel(Model { _, _ -> "" }) { run ->
        run.onActivity { it.playQuiz(listOf(Studio.Question("When?", listOf("Noon", "Sunrise"), 1, "It is cool."), Studio.Question("What?", listOf("Visits", "Rain"), 0, ""))) }
        run.tap("B.  Sunrise"); run.tap("Next"); run.tap("B.  Rain"); run.tap("See the result")
        until(run, "the score") { texts().any { it == "1 of 2 right" } && texts().any { it.startsWith("Make cards") } }
    }
}
