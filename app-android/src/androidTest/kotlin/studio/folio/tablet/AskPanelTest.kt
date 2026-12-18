package studio.folio.tablet

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The whole question flow with a local client. Nothing here contacts a provider. */
class AskPanelTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val chosen = Stroke(samples = listOf(Sample(120f, 140f), Sample(260f, 190f, 40)))
    private val other = Stroke(samples = listOf(Sample(420f, 540f), Sample(560f, 590f, 40)))

    /** Holds every request until the test releases it, and records exactly what was asked. */
    private class Desk : AiProviderClient {
        data class Sent(val model: String, val question: String, val text: String?, val image: Boolean)
        val sent = mutableListOf<Sent>()
        @Volatile var gate = CountDownLatch(1)
        @Volatile var answer: () -> List<String> = { listOf("Two ", "lines.") }
        @Volatile var cancelled = 0
        override fun discover() = listOf(
            AiChoice(AiProvider.CLAUDE, "fixture-vision", true, "Fixture Vision", 1000, false),
            AiChoice(AiProvider.CLAUDE, "fixture-text", false, "Fixture Text", 1000, false))
        override fun stream(choice: AiChoice, question: String, text: String?, png: ByteArray?, emit: (String) -> Unit) {
            synchronized(sent) { sent += Sent(choice.model, question, text, png != null) }
            check(gate.await(10, TimeUnit.SECONDS))
            answer().forEach(emit)
        }
        override fun cancel() { cancelled++;gate.countDown() }
    }

    private class Session(val run: ActivityScenario<DeskFixtureActivity>) {
        fun act(fn: DeskFixtureActivity.() -> Unit) { run.onActivity { it.fn() } }
        fun waitFor(what: String, check: DeskFixtureActivity.() -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 8000
            while (SystemClock.uptimeMillis() < deadline) {
                var ready = false
                act { ready = check() }
                if (ready) return
                SystemClock.sleep(40)
            }
            var seen = ""
            act { seen = words().toString() }
            fail("Timed out waiting for $what. Visible: $seen")
        }
        // Test profiles are offline, so stand in for the connections of the real one.
        fun DeskFixtureActivity.connect(desk: Desk?) {
            directAI.close()
            directAI = AiConnections(this, AiIdentity(this), true).apply {
                clients = { _, _ -> requireNotNull(desk) { "No request expected" } }
            }
        }
        fun DeskFixtureActivity.views(): List<View> {
            val found = mutableListOf<View>()
            fun walk(v: View) {
                if (v.visibility != View.VISIBLE) return
                found += v
                if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            selectionDialog?.window?.decorView?.let(::walk)
            return found
        }
        fun DeskFixtureActivity.words() = views().filterIsInstance<TextView>().filter { it !is EditText }.map { it.text.toString() }
        fun DeskFixtureActivity.shows(text: String) = words().any { if (text in exact) it == text else it.startsWith(text) }
        private val exact = setOf("Send", "Stop", "Retry", "Copy")
        fun tap(text: String) = act { views().first { it is TextView && it.text.toString() == text }.performClick() }
    }

    private fun launch(id: String = uid(), body: Session.() -> Unit) {
        val intent = Intent(ins.targetContext, DeskFixtureActivity::class.java)
            .putExtra("fixture", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<DeskFixtureActivity>(intent).use { run ->
            Session(run).apply {
                waitFor("editor") { status != null && shelf?.isLaidOut == true }
                act {
                    edit(doc.copy(strokes = listOf(chosen, other)))
                    sheet.selected = setOf(chosen.id)
                    selection(listOf(chosen))
                }
                body()
            }
        }
    }

    @Test fun withoutAProviderThereIsOneNextStepAndTheSelectionSurvives() {
        launch {
            act { askSelection(listOf(chosen)) }
            waitFor("setup") { shows("Set up AI") }
            act {
                for (hidden in listOf("Send", "Stop", "Retry", "Copy", "Insert")) assertFalse(hidden, shows(hidden))
                // The action strip is out of the way but the ink stays selected.
                assertEquals(View.GONE, selectionBar!!.visibility)
                assertEquals(setOf(chosen.id), sheet.selected)
            }
            tap("Set up AI")
            act {
                assertTrue(selectionDialog!!.isShowing)
                assertEquals(setOf(chosen.id), sheet.selected)
                selectionDialog!!.dismiss()
            }
            waitFor("the action strip") { selectionBar?.visibility == View.VISIBLE && selectionDialog == null }
            act { assertEquals(setOf(chosen.id), sheet.selected) }
        }
    }

    @Test fun sendStopRetryAndInsertFollowTheState() {
        val vault = AiVault(ins.targetContext)
        // Never disturb a real connection.
        assumeTrue(vault.read("CLAUDE") == null)
        val desk = Desk()
        vault.write("CLAUDE", "sk-ant-" + "fixture-" + uid())
        val profile = uid()
        try {
            launch(profile) {
                act { connect(desk); askSelection(listOf(chosen)) }
                // A saved key still needs an explicit check, which sends no note content.
                waitFor("check access") { shows("Check access") }
                act { assertFalse(shows("Send")); assertTrue(desk.sent.isEmpty()) }
                tap("Check access")
                waitFor("ready") { shows("Send") && shows("To ") }
                act {
                    assertFalse(shows("Stop"))
                    assertTrue(words().any { it.contains("this picture") && it.contains("Anthropic") })
                    assertTrue(desk.sent.isEmpty())
                    assertEquals(setOf(chosen.id), sheet.selected)
                }
                tap("Send")
                waitFor("request") { synchronized(desk.sent) { desk.sent.size == 1 } && shows("Stop") }
                act { assertFalse(shows("Send")); assertFalse(shows("Insert")) }
                tap("Stop")
                waitFor("retry") { shows("Retry") }
                act { assertFalse(shows("Stop")); assertTrue(desk.cancelled > 0); assertFalse(shows("Insert")) }

                desk.gate = CountDownLatch(0)
                desk.answer = { throw AiFailure(AiIssue.LIMIT) }
                tap("Retry")
                waitFor("limit") { shows(AiIssue.LIMIT.detail) && shows("Retry") }
                act { assertFalse(shows("Insert")); assertFalse(shows("Copy")) }

                desk.answer = { listOf("Two ", "lines.") }
                tap("Retry")
                waitFor("answer") { shows("Two lines.") && shows("Insert beside selection") && shows("Copy") }
                assertTrue(synchronized(desk.sent) { desk.sent.all { it.image && it.text == null && it.question == "Explain" } })
                lateinit var before: Doc
                act { before = doc }
                tap("Insert beside selection")
                waitFor("inserted") { doc.strokes.size > before.strokes.size }
                act {
                    assertEquals(before.strokes, doc.strokes.take(2))
                    undo()
                    assertEquals(before, doc)
                }
            }
            // After a restart the saved model list is ready without contacting the provider.
            launch(profile) {
                act { connect(null); askSelection(listOf(chosen)) }
                waitFor("ready after restart") { shows("Send") && shows("To ") }
            }
        } finally { vault.remove("CLAUDE") }
    }

    @Test fun anAnswerForAnOlderPageIsNeverShownOrInserted() {
        val vault = AiVault(ins.targetContext)
        assumeTrue(vault.read("CLAUDE") == null)
        val desk = Desk()
        vault.write("CLAUDE", "sk-ant-" + "fixture-" + uid())
        try {
            launch {
                act { connect(desk); askSelection(listOf(chosen)) }
                waitFor("check access") { shows("Check access") }
                tap("Check access")
                waitFor("ready") { shows("Send") && shows("To ") }
                tap("Send")
                waitFor("request") { synchronized(desk.sent) { desk.sent.size == 1 } }
                lateinit var changed: Doc
                act {
                    edit(doc.copy(strokes = listOf(other)))
                    changed = doc
                    desk.gate.countDown()
                }
                SystemClock.sleep(600)
                act {
                    assertFalse(shows("Two lines."))
                    assertFalse(shows("Insert"))
                    assertEquals(changed, doc)
                }
            }
        } finally { vault.remove("CLAUDE") }
    }

    @Test fun longAnswersSpreadIntoColumnsOrExplainWhyTheyCannot() {
        val source = Doc(strokes = listOf(chosen))
        val long = List(110) { "Line $it has a few words" }.joinToString("\n")
        val placed = source.marginAnswer(listOf(chosen), long, 1024f)
        val marks = placed.strokes.drop(1)
        assertEquals(111, marks.size)
        assertTrue(marks.map { it.samples.first().x }.distinct().size > 1)
        for (box in marks.map { it.bounds() }) {
            assertTrue(box.left >= 0 && box.top >= 0 && box.right <= PAGE_WIDTH && box.bottom <= 1024f)
            assertFalse(android.graphics.RectF.intersects(box, chosen.bounds()))
        }
        assertThrows(AnswerTooLong::class.java) {
            source.marginAnswer(listOf(chosen), List(260) { "Line $it" }.joinToString("\n"), 1024f)
        }
        val full = source.copy(strokes = (0..10).flatMap { row -> (0..7).map { column ->
            Stroke(samples = listOf(Sample(column * 96f + 8, row * 96f + 8), Sample(column * 96f + 70, row * 96f + 70, 40)))
        } })
        assertThrows(NoRoom::class.java) { full.marginAnswer(listOf(full.strokes[12]), "Short\nanswer", 1024f) }
    }
}
