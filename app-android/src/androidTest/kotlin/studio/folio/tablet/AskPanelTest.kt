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
    private class Desk(val provider: AiProvider = AiProvider.CLAUDE, val price: folio.answer.Price? = null) : AiProviderClient {
        data class Sent(val model: String, val question: String, val text: String?, val image: Boolean)
        val sent = mutableListOf<Sent>()
        @Volatile var gate = CountDownLatch(1)
        @Volatile var answer: () -> List<String> = { listOf("Two ", "lines.") }
        @Volatile var cancelled = 0
        override fun discover() = listOf(
            AiChoice(provider, "fixture-vision", true, "Fixture Vision", 1000, false, price),
            AiChoice(provider, "fixture-text", false, "Fixture Text", 1000, false, price))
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
            folio.assistant.Outside.allowed = true
            prefs.edit().putBoolean("ai.noSpend", false).commit()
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
            evidence?.content?.let { c -> var top: View = c; repeat(2) { top = top.parent as? View ?: top }; walk(top) }
            return found
        }
        fun DeskFixtureActivity.words() = views().filterIsInstance<TextView>().filter { it !is EditText }.map { it.text.toString() }
        fun DeskFixtureActivity.shows(text: String) = words().any { if (text in exact) it == text else it.startsWith(text) }
        private val exact = setOf("Stop", "Copy")
        fun tap(text: String) = act { views().first { it is TextView && it.text.startsWith(text) || it !is TextView && it.hasOnClickListeners() && it.contentDescription?.startsWith(text) == true }.performClick() }
        /** The one button that sends, with what it can cost on it. */
        fun DeskFixtureActivity.ready() = views().any { it is TextView && it.text.startsWith("Ask · ") && it.isEnabled }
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

    /** Permission is decided once, from a service that had really answered, and never from a setting tapped later. */
    @Test fun choosingAProviderOrSavingAKeyIsNeverTakenForPermission() {
        launch {
            act {
                val kept = prefs.all.filterKeys { it == "ai.outside" || it == "ai.default" || it.startsWith("ai.catalog.") }
                fun clear() = prefs.edit().apply { prefs.all.keys.filter { it == "ai.outside" || it == "ai.default" || it.startsWith("ai.catalog.") }.forEach(::remove) }.commit()
                try {
                    clear(); readOutside(); assertFalse("a new install", folio.assistant.Outside.allowed)
                    prefs.edit().putString("ai.default", "CLAUDE").commit(); readOutside(); assertFalse("a preferred provider is not permission", folio.assistant.Outside.allowed)
                    prefs.edit().putString("ai.catalog.CLAUDE", "[]").commit(); readOutside(); assertFalse("it was already decided", folio.assistant.Outside.allowed)
                    clear(); prefs.edit().putString("ai.catalog.ROUTER", "[]").commit(); readOutside(); assertFalse("an empty list is no sign of use", folio.assistant.Outside.allowed)
                    clear(); prefs.edit().putString("ai.catalog.ROUTER", "[{\"model\":\"openrouter/free\"}]").commit(); readOutside(); assertFalse("v8 B3: a carried-over install is asked again, never let through on past use", folio.assistant.Outside.allowed)
                    clear(); prefs.edit().putString("ai.outside", "true").commit(); readOutside(); assertFalse("a damaged value is no permission", folio.assistant.Outside.allowed)
                    clear(); prefs.edit().putString("ai.noSpend", "false").commit(); assertTrue("a damaged spending value means never spend", directAI.noSpend); prefs.edit().remove("ai.noSpend").commit()
                } finally {
                    clear(); prefs.edit().apply { kept.forEach { (k, v) -> if (v is Boolean) putBoolean(k, v) else putString(k, v as String) } }.commit(); folio.assistant.Outside.allowed = false
                }
            }
        }
    }

    @Test fun withoutAProviderThereIsOneNextStepAndTheSelectionSurvives() {
        launch {
            // Folio contacts no AI service until it is allowed to. Looking here needs no one; connecting asks first.
            act { folio.assistant.Outside.allowed = false; askSelection(listOf(chosen)) }
            waitFor("setup") { shows("Look in my papers and notes") && shows("Connect an account") && words().none { "another app" in it } }
            act { for (hidden in listOf("Ask · ", "Stop", "Keep", "Go on")) assertFalse(hidden, shows(hidden)); assertTrue("The page stays as it is", doc.strokes.contains(chosen)) }
            tap("Connect an account")
            act { assertFalse("asking is not allowing", folio.assistant.Outside.allowed); assertTrue(evidence!!.step is EvidencePanel.Step.Ask) }
        }
    }

    @Test fun sendStopRetryAndKeepFollowTheState() {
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
                // All five depths are to be seen at once, none cut off at the edge.
                // The note is written first, and the panel opens when that is done.
                waitFor("the panel") { views().any { it.tag?.toString()?.startsWith("way.") == true && it.parent != header?.ways } }
                act { val w = views().filter { it.tag?.toString()?.startsWith("way.") == true && it.parent != header?.ways }; val box = leaf; val p = IntArray(2); box.getLocationOnScreen(p); assertTrue("The choices: ${w.map { it.contentDescription }}", w.isNotEmpty() && w.none { it.contentDescription == "Research" || it.contentDescription == "Glance" }); for (v in w) { val q = IntArray(2); v.getLocationOnScreen(q); assertTrue("${v.contentDescription} ends at ${q[0] + v.width}, the panel at ${p[0] + box.width}", q[0] >= p[0] && q[0] + v.width <= p[0] + box.width) } }
                waitFor("check access") { shows("Check access") }
                act { assertFalse(shows("Ask · ")); assertTrue(desk.sent.isEmpty()) }
                tap("Check access")
                waitFor("the cost that is not known") { shows("Claude does not say beforehand") && !ready() }
                tap("Allow unknown cost for Claude")
                waitFor("ready") { ready() && shows("Claude · Fixture Vision") }
                act { assertFalse(shows("Stop")); assertTrue(words().any { "a picture of your handwriting" in it && "Anthropic" in it }); assertTrue(desk.sent.isEmpty()) }
                tap("Ask · ")
                waitFor("request") { synchronized(desk.sent) { desk.sent.size == 1 } && shows("Stop") }
                act { assertFalse(shows("Ask · ")); assertFalse(shows("Keep")) }
                tap("Stop")
                waitFor("ready again") { ready() && shows("Stopped.") }
                act { assertFalse(shows("Stop") && !shows("Stopped.")); assertTrue(desk.cancelled > 0) }

                desk.gate = CountDownLatch(0)
                desk.answer = { throw AiFailure(AiIssue.LIMIT) }
                tap("Ask · ")
                waitFor("limit") { shows(AiIssue.LIMIT.detail) && ready() }

                desk.answer = { listOf("Two ", "lines.") }
                tap("Ask · ")
                waitFor("answer") { shows("Two lines.") && shows("The answer is here") }
                assertTrue(synchronized(desk.sent) { desk.sent.all { it.image && it.question.startsWith("Explain") && chosen.id !in it.toString() } })
                lateinit var before: Doc
                act { before = doc; views().last { it.hasOnClickListeners() && it.contentDescription?.startsWith("Two lines.") == true }.performClick() }
                waitFor("tools") { shows("Keep") }; tap("Keep"); waitFor("chosen") { shows("Keep 1 section") }; tap("Keep 1 section")
                waitFor("room") { views().any { it is android.widget.RadioButton && it.text.startsWith("On this page") && it.isEnabled } }; tap("Add")
                waitFor("on the page") { doc.strokes.size > before.strokes.size }
                act {
                    assertEquals(before.strokes, doc.strokes.take(before.strokes.size))
                    assertTrue(doc.strokes.drop(before.strokes.size).any { it.transcript.startsWith("AI · ") })
                    val with = doc
                    undo(); assertEquals(before.strokes, doc.strokes); undo(true); assertEquals(with.strokes, doc.strokes)
                }
                waitFor("saved") { store.get(doc.id)?.strokes?.size == doc.strokes.size }
            }
        } finally { vault.remove("CLAUDE") }
    }

    /** Test can cost like a question, so it is held to the same limits and stands in the same record. */
    @Test fun aConnectionTestIsSetAsideAndWrittenDownLikeAnyRequest() {
        val vault = AiVault(ins.targetContext)
        assumeTrue(vault.read("CLAUDE") == null)
        val desk = Desk().apply { gate = CountDownLatch(0) }
        vault.write("CLAUDE", "sk-ant-" + "fixture-" + uid())
        try {
            launch {
                act { connect(desk); directAI.prepare { directAI.check(AiProvider.CLAUDE) { } } }
                waitFor("the models") { directAI.choices().isNotEmpty() }
                var said: String? = null; var ended = false
                fun test() { act { ended = false; directAI.test(directAI.choices().first()) { said = it; ended = true } }; waitFor("the end of the test") { ended } }
                test()
                assertTrue("$said", said.orEmpty().contains("cannot say beforehand"))
                assertTrue(synchronized(desk.sent) { desk.sent.isEmpty() })
                act { assertTrue(purse.entries().isEmpty()); purse.allow("Claude", true) }
                test()
                assertNull(said)
                assertEquals(listOf("Reply with OK" to null), synchronized(desk.sent) { desk.sent.map { it.question to it.text } })
                act { val e = purse.entries().single(); assertEquals("Claude", e.route); assertEquals("fixture-vision", e.model); assertEquals(folio.answer.Spent.State.DONE, e.state) }
            }
        } finally { vault.remove("CLAUDE") }
    }

    @Test fun theLimitsSayThatAnUnknownPriceIsNotCounted() {
        launch {
            fun words(v: View): List<String> = listOfNotNull((v as? TextView)?.text?.toString()) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { words(g.getChildAt(it)) } } ?: emptyList())
            act { aiLimits() }
            waitFor("the limits") { android.view.inspector.WindowInspector.getGlobalWindowViews().flatMap { words(it) }.any { it.startsWith("Requests with an unknown price are not counted") } }
        }
    }

    /** The browser is stood in for by a thread that follows the same address. No key is shown or typed, and nothing leaves the tablet. */
    @Test fun signingInWithTheBrowserConnectsWithoutAKeyAndLeadsStraightToAsking() {
        val vault = AiVault(ins.targetContext)
        assumeTrue(vault.read("ROUTER.key") == null && vault.read("CLAUDE") == null)
        val desk = Desk(AiProvider.ROUTER, folio.answer.Price("0", "0")).apply { gate = CountDownLatch(0) }
        val key = "sk-or-v1-" + "0f".repeat(32)
        val opened = mutableListOf<String>()
        fun visit(page: String, query: (Map<String, String>) -> String) = Thread {
            val q = page.substringAfter('?').split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val back = java.net.URI(q.getValue("callback_url"))
            java.net.Socket("127.0.0.1", back.port).use { s ->
                s.getOutputStream().write("GET ${back.path}?${query(q)} HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray()); s.getInputStream().readBytes()
            }
        }.start()
        try {
            launch {
                var decline = true
                act {
                    connect(desk)
                    directAI.signIns = { folio.assistant.RouterSignIn { 200 to "{\"key\":\"$key\"}" } }
                    directAI.browse = { page -> opened += page; visit(page) { if (decline) "error=access_denied" else "code=one&state=${it["state"]}" }; true }
                    askSelection(listOf(chosen)); directAI.routerSignIn()
                }
                SystemClock.sleep(500)
                assertNull("Declining leaves nothing behind", vault.read("ROUTER.key"))
                act { assertTrue(directAI.choices().isEmpty()); decline = false; directAI.routerSignIn() }
                waitFor("models after signing in") { directAI.choices().size == 2 }
                assertEquals(key, vault.read("ROUTER.key"))
                assertTrue(opened.size == 2 && opened.all { it.startsWith("https://openrouter.ai/auth?") && key !in it })
                assertTrue("No note content was sent", desk.sent.isEmpty())
                act { evidence!!.close() }
                waitFor("closed") { evidence == null }
                act { askSelection(listOf(chosen)) }
                waitFor("ready") { ready() && words().any { "OpenRouter and the model’s maker" in it } }
            }
        } finally { vault.remove("ROUTER.key") }
    }

    @Test fun aReadyQuestionIsShownInFullAndAFollowUpKnowsWhatWasSaidAndTheAnswerCanBecomeANote() {
        val vault = AiVault(ins.targetContext)
        assumeTrue(vault.read("CLAUDE") == null)
        val desk = Desk().apply { gate = CountDownLatch(0) }
        vault.write("CLAUDE", "sk-ant-" + "fixture-" + uid())
        try {
            launch {
                act { connect(desk); edit(doc.copy(title = "Birds", project = "Garden", text = "Visits doubled after sunrise.")); sheet.selected = emptySet(); askSelection(text = doc.text) }
                waitFor("check access") { shows("Check access") }
                tap("Check access")
                waitFor("cost") { shows("Allow unknown cost") }; tap("Allow unknown cost"); waitFor("ready") { ready() }
                tap("Challenge")
                waitFor("the whole question to read") { views().filterIsInstance<EditText>().any { it.text.startsWith("What speaks against this") } }
                tap("Ask · ")
                waitFor("answer") { shows("Two lines.") && shows("Ask a follow-up") }
                act { views().last { it.hasOnClickListeners() && it.contentDescription?.startsWith("Two lines.") == true }.performClick() }
                waitFor("tools") { shows("Keep") }; tap("Keep"); waitFor("chosen") { shows("Keep 1 section") }; tap("Keep 1 section")
                waitFor("places") { shows("In a new draft") && shows("What is added") }; tap("In a new draft"); tap("Add")
                var id = ""
                waitFor("the saved draft") { store.gallery(GalleryFilter(kind = Kind.DRAFT)).entries.singleOrNull()?.also { id = it.id } != null }
                act {
                    val saved = store.get(id)!!
                    assertEquals("Garden", saved.project)
                    assertTrue(saved.text, "Two lines." in saved.text && "*AI · Claude · Fixture Vision*" in saved.text && "generated" in saved.tags)
                }
                waitFor("back at the answer") { shows("Ask a follow-up") }; tap("Ask a follow-up")
                act { assertFalse(ready() && views().filterIsInstance<EditText>().any { it.text.isEmpty() } && desk.sent.size > 1); views().filterIsInstance<EditText>().first { it.text.isEmpty() }.setText("Why?") }
                waitFor("ready to follow up") { ready() && words().any { "what was said before" in it } }
                tap("Ask · ")
                waitFor("second answer") { synchronized(desk.sent) { desk.sent.size == 2 } && shows("Two lines.") }
                val sent = synchronized(desk.sent) { desk.sent.toList() }
                assertTrue(sent[0].text!!, "[E1] Visits doubled after sunrise." in sent[0].text!! && "Birds" !in sent[0].text!!)
                assertTrue(sent[1].question.startsWith("Why?"))
                assertTrue(sent[1].text!!, "[E1] Visits doubled after sunrise." in sent[1].text!! && "Answer: Two lines." in sent[1].text!!)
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
                waitFor("cost") { shows("Allow unknown cost") }; tap("Allow unknown cost"); waitFor("ready") { ready() }
                tap("Ask · ")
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
                    assertFalse(shows("Keep")); assertTrue(shows("What you asked about has changed"))
                    assertEquals(changed, doc)
                }
            }
        } finally { vault.remove("CLAUDE") }
    }

    /**
     * The last check before an answer is applied: between choosing where it goes and pressing Add, the selection or the AI permission changes in
     * another operation. Nothing is written, the reason is shown apart from the answer, and the answer stays to be asked again. A double tap on
     * a valid Add writes once, and one Undo takes it back.
     */
    /** One fresh session up to the choice of place, then [body]: the checks of the last moment before an answer is applied. */
    private fun lastMoment(body: Session.() -> Unit) {
        val vault = AiVault(ins.targetContext)
        assumeTrue(vault.read("CLAUDE") == null)
        val desk = Desk().apply { gate = CountDownLatch(0); answer = { listOf("Two ", "lines.") } }
        vault.write("CLAUDE", "sk-ant-" + "fixture-" + uid())
        try {
            launch {
                act { connect(desk); askSelection(listOf(chosen)) }
                waitFor("check access") { shows("Check access") }; tap("Check access")
                waitFor("cost") { shows("Allow unknown cost") }; tap("Allow unknown cost"); waitFor("ready") { ready() }
                tap("Ask · "); waitFor("answer") { shows("Two lines.") && shows("The answer is here") }
                act { views().last { it.hasOnClickListeners() && it.contentDescription?.startsWith("Two lines.") == true }.performClick() }
                waitFor("tools") { shows("Keep") }; tap("Keep"); waitFor("chosen") { shows("Keep 1 section") }; tap("Keep 1 section")
                waitFor("room") { views().any { it is android.widget.RadioButton && it.text.startsWith("On this page") && it.isEnabled } }
                waitFor("Add ready") { views().any { (it as? android.widget.TextView)?.text?.toString() == "Add" && it.isEnabled } }
                body()
            }
        } finally { vault.remove("CLAUDE") }
    }
    private fun DeskFixtureActivity.dialogWords(): List<String> { val out = ArrayList<String>(); fun walk(v: View) { if (v is android.widget.TextView) out += v.text.toString(); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        sheets.filter { it.isShowing }.forEach { walk(it.window!!.decorView) }; return out }

    /** What was asked about changes just before Add: nothing is written, and the reason opens on its own, apart from the answer. */
    @Test fun theLastCheckRefusesAChangedSelection() = lastMoment {
        lateinit var before: Doc
        act { edit(doc.copy(strokes = doc.strokes.map { if (it.id == chosen.id) it.copy(samples = it.samples.map { p -> p.copy(x = p.x + 30f) }) else it })); before = doc }
        waitFor("Add ready") { views().any { (it as? android.widget.TextView)?.text?.toString() == "Add" && it.isEnabled } }
        tap("Add"); waitFor("refused") { dialogWords().any { it == "Nothing was added" } && dialogWords().any { "What you asked about has changed" in it } }
        act { assertEquals("nothing written", before.strokes, doc.strokes); assertTrue("the answer stays", shows("Two lines.")) }
    }

    /** The AI permission changes just before Add (another operation): nothing is written. */
    @Test fun theLastCheckRefusesAChangedPermission() = lastMoment {
        lateinit var before: Doc
        act { before = doc; folio.policy.Generations.authorizationChanged() }
        tap("Add"); waitFor("refused, with its reason") { dialogWords().any { it == "Nothing was added" } }
        act { assertEquals("nothing written", before.strokes, doc.strokes); assertTrue("the answer stays", shows("Two lines.")) }
    }

    /** Nothing changes: a double tap on Add writes once, and one Undo takes it back. */
    @Test fun aDoubleTapOnAddWritesOnce() = lastMoment {
        lateinit var before: Doc
        act { before = doc; val add = views().last { (it as? android.widget.TextView)?.text?.toString() == "Add" }; add.performClick(); add.performClick() }
        waitFor("on the page") { doc.strokes.size > before.strokes.size }; SystemClock.sleep(300)
        act { val added = doc.strokes.drop(before.strokes.size); assertEquals("one answer, not two", 1, added.count { it.transcript.startsWith("AI · ") })
            undo(); assertEquals(before.strokes, doc.strokes) }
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
