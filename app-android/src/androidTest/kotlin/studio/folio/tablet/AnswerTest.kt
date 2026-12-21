package studio.folio.tablet

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import folio.*
import folio.answer.By
import folio.answer.Part
import folio.assistant.Outside
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Asking beside the page: what a person can read, change, keep and take back. A stand-in answers; nothing contacts a provider. */
internal class AnswerTest : WindowWalk() {
    private class Desk(@Volatile var reply: (String) -> String) : AiProviderClient {
        val asked = CopyOnWriteArrayList<Pair<String, String?>>(); val pictures = CopyOnWriteArrayList<Boolean>(); @Volatile var fails: AiIssue? = null; @Volatile var stopAt = Int.MAX_VALUE; @Volatile var slow = 1L; @Volatile var over = false
        /** The last words wait for this, so that what happens while an answer comes in does not depend on how busy the computer is. */
        @Volatile var open = false
        override fun discover() = listOf(AiChoice(AiProvider.ROUTER, "openrouter/free", true, "Stand-in model", 4000, false, folio.answer.Price("0", "0")), AiChoice(AiProvider.ROUTER, "anthropic/claude-x", false, "Paid model", 4000, false, folio.answer.Price("0.000002", "0.00001")), AiChoice(AiProvider.ROUTER, "someone/unpriced", false, "Unpriced model", 4000))
        override fun stream(choice: AiChoice, question: String, text: String?, png: ByteArray?, emit: (String) -> Unit) { over = false
            asked += question to text; pictures += png != null; var n = 0
            val parts = reply(question).chunked(29)
            for (part in parts) { while (open && !over && n >= parts.size - 2) Thread.sleep(10); if (over) throw AiFailure(AiIssue.CANCELLED); if (n++ >= stopAt) throw AiFailure(fails ?: AiIssue.INCOMPLETE); emit(part); Thread.sleep(slow) }
            fails?.let { if (stopAt == Int.MAX_VALUE) throw AiFailure(it) }
        }
        override fun cancel() { over = true }
        @Volatile var listed = emptyList<folio.answer.Page>(); override val pages get() = listed
    }
    private val reply = """
        ## What the two studies say
        Retrieval practice helped after one day. The gap was **14 percentage points** at 24 hours [E1].

        | Group | 24 hours | 7 days |
        |---|---:|---:|
        | Retrieval practice | 72% | 51% |
        | Rereading | 58% | 50% |

        ${'$'}${'$'} d = \frac{72 - 58}{\sqrt{n}} + \sum_{i=1}^{n} x_i^2 ${'$'}${'$'}

        ```chart
        type: line
        title: Share recalled
        y: %
        labels: 24 hours, 7 days
        Retrieval practice: 72, 51
        Rereading: 58, 50
        ```

        ```diagram
        Practice -> Recall: for a day
        Rereading -> Recall
        Recall -> Exam result
        ```

        - It does not show an effect for **everyone**.
        - Longer intervals were not tested.

        Calc: 72% - 58% = 14 percentage points

        Caution: One study is not enough to rely on.
    """.trimIndent()
    private val vault get() = AiVault(ins.targetContext)
    @Before fun free() = assumeTrue("Uses only an emulator without accounts", vault.read("ROUTER.key") == null)
    @After fun tidy() { runCatching { vault.remove("ROUTER.key") } }

    private fun Walk.texts(): List<String> = on { seen() }
    private fun Walk.says(t: String) = until(t) { seen().any { t in it } }
    private fun android.app.Activity.all(): List<View> { fun go(v: View): List<View> = if (v.visibility != View.VISIBLE) emptyList() else listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { go(g.getChildAt(it)) } } ?: emptyList())
        return go(window.decorView) }
    private fun DeskFixtureActivity.seen(): List<String> = all().mapNotNull { (it as? TextView)?.text?.toString() ?: it.contentDescription?.toString() }
    private fun Walk.field(tag: String, t: String) = on { (all().first { it is EditText && it.getTag(R.id.answer_section) == tag } as EditText).setText(t) }
    private fun Walk.desk(d: Desk) { vault.write("ROUTER.key", "sk-or-v1-" + "0f".repeat(32)); on { directAI.close(); Outside.allowed = true; prefs.edit().putBoolean("ai.noSpend", false).commit(); directAI = AiConnections(this, AiIdentity(this), true).apply { clients = { _, _ -> d } } }
        val done = java.util.concurrent.CountDownLatch(1); on { directAI.prepare { directAI.check(AiProvider.ROUTER) { done.countDown() } } }; assertTrue(done.await(8, java.util.concurrent.TimeUnit.SECONDS)) }
    private fun Walk.note(): Doc { on { create(Doc(title = "Attention and memory", strokes = Hand.write("does retrieval practice help", 70f, 220f, 4f, "ask").map { it.copy(transcript = "does retrieval practice help", group = "ask") })) }; until("the note") { doc.title == "Attention and memory" }; return on { doc } }
    private fun Walk.ask() { on { askSelection(doc.strokes) }; until("the question") { all().any { it.getTag(R.id.answer_section) == "question" } } }
    private fun Walk.section(start: String) { on { all().last { it.hasOnClickListeners() && it.contentDescription?.startsWith(start) == true }.performClick() }; SystemClock.sleep(80) }

    @Test fun askReadEditKeepAndUndoBesideThePage() = walk {
        val d = Desk { reply }; desk(d); val start = note(); ask(); snap("l1-ask")
        says("Ask · free"); assertTrue("The words that were read already are there", texts().any { it == "does retrieval practice help" }); assertFalse("Nothing was sent by opening", d.asked.isNotEmpty())
        tap("See exactly what is sent"); says("[E1] does retrieval practice help"); snap("l2-sent"); tap("Hide what is sent")
        tap("Ask · free"); says("The answer is here, in 9 sections."); snap("l3-answer")
        assertEquals(1, d.asked.size); assertEquals("Words that are known go as words", listOf(false), d.pictures.toList()); assertEquals(start.strokes, on { doc.strokes })
        assertTrue("No code is shown as typed", texts().none { "**" in it || "|---" in it || "\\frac" in it || "```" in it }); assertTrue(texts().any { it.startsWith("Formula: d = (72 − 58)/√n") }); assertTrue(texts().any { it.startsWith("Line chart, Share recalled") }); says("✓ Folio gets the same: 14 percentage points"); says("From the model’s general knowledge")
        on { evidence!!.scrollTo(900) }; SystemClock.sleep(150); snap("l4-figures"); on { evidence!!.scrollTo(1900) }; SystemClock.sleep(150); snap("l5-more"); on { evidence!!.scrollTo(0) }
        section("Retrieval practice helped"); says("Rework"); snap("l6-tools"); tap("Edit"); field("edit", "It helped for a day. I would not rely on it for an exam a week later."); snap("l7-edit"); tap("Save"); says("Your wording")
        section("It helped for a day"); tap("Keep"); section("Retrieval practice, 24 hours") ; tap("Keep"); says("Keep 2 sections"); snap("l8-chosen"); tap("Keep 2 sections"); says("What is added"); until("room on the page") { all().any { it is android.widget.RadioButton && it.text.startsWith("On this page") && it.isEnabled } }; snap("l9-place")
        tap("Add"); says("Added to the page"); snap("l10-kept"); val put = on { doc }; assertTrue(put.strokes.size > start.strokes.size); assertEquals(start.strokes, put.strokes.take(start.strokes.size)); assertTrue(put.strokes.any { it.transcript.startsWith("It helped for a day") }); assertEquals(1, put.tags.count { it.startsWith("folio-answer:") })
        on { undo() }; until("as it was") { doc.strokes == start.strokes && doc.tags == start.tags }; on { undo(true) }; until("again") { doc.strokes.size == put.strokes.size }
        // The app is closed and opened again: the page has what was kept, and the same request opens from the tablet.
        until("saved") { store.get(put.id)?.strokes?.size == put.strokes.size }; run.recreate(); until("the page after opening it again") { status != null && shelf?.isLaidOut == true && doc.id == put.id && doc.strokes.size == put.strokes.size }; desk(d); on { askSelection(doc.strokes.filter { it.group == "ask" }) }; until("the question") { all().any { it.getTag(R.id.answer_section) == "question" } }; says("Earlier answers"); tap("Ask · free"); says("Nothing was sent."); assertEquals("No second request", 1, d.asked.size); says("Your wording"); snap("l11-again")
        assertEquals(2, on { purse.entries() }.size); assertTrue(on { purse.entries() }.any { it.again }); assertEquals(0L, on { purse.spent() })
    }

    @Test fun aSectionCanBeAskedAboutAndTheOldWordingStaysUntilThePersonDecides() = walk {
        val d = Desk { q -> if ("more simply" in q) "It helped for one day [E1]." else reply }; desk(d); note(); ask(); tap("Ask · free"); says("The answer is here")
        section("Retrieval practice helped"); tap("Rework"); SystemClock.sleep(200); pickInDialog("Simpler"); says("Sends this section"); assertEquals(1, d.asked.size); tap("Simpler · free"); says("Keep mine"); snap("l12-both")
        assertEquals(2, d.asked.size); assertTrue("Only that section goes", "Longer intervals" !in d.asked[1].second!!); says("Retrieval practice helped after one day"); tap("Keep mine"); until("gone") { seen().none { it == "Keep mine" } }
        section("Retrieval practice helped"); tap("Rework"); SystemClock.sleep(200); pickInDialog("Simpler"); tap("Simpler · free"); says("Use this"); tap("Use this"); until("taken") { seen().none { it.startsWith("Retrieval practice helped after one day") } }
        section("It helped for one day"); tap("More"); SystemClock.sleep(200); pickInDialog("Earlier wordings"); SystemClock.sleep(200); pickInDialog("First answer"); says("Retrieval practice helped after one day")
    }

    @Test fun aBrokenAnswerKeepsWhatCameAndGoesOn() = walk {
        val d = Desk { q -> if ("broke off" in q) "And this is the rest of it." else reply }; desk(d); note(); ask(); d.stopAt = 9; d.fails = AiIssue.NETWORK; tap("Ask · free"); says("The answer stopped here"); says("Connection failed"); snap("l13-broken")
        assertTrue(texts().any { "Retrieval practice helped" in it }); d.stopAt = Int.MAX_VALUE; d.fails = null; tap("Go on · free"); says("And this is the rest of it."); assertTrue("The part before went along, once", "Retrieval practice helped" in d.asked[1].second!!); until("whole") { seen().none { "stopped here" in it } }
        // Stop, then leave for another note while it still answers: nothing arrives there.
        on { evidence!!.close() }; d.slow = 30; d.open = true; ask(); field("question", "Another question altogether"); SystemClock.sleep(900); tap("Ask · free"); says("Stop"); tap("Stop"); says("Stopped."); on { evidence!!.close() }
        ask(); field("question", "And one more"); SystemClock.sleep(900); tap("Ask · free"); says("Stop"); on { create(Doc(title = "Elsewhere")) }; until("the other note") { doc.title == "Elsewhere" }; SystemClock.sleep(900); assertTrue(texts().none { "Retrieval practice helped" in it }); assertTrue(on { doc.strokes.isEmpty() && doc.text.isEmpty() })
    }

    /** Never spend additional money, on by default: paid models are not offered, a web search (charged even with a free model) is refused, and nothing is sent. */
    @Test fun neverSpendingHoldsBackPaidModelsAndWebSearch() = walk {
        val d = Desk { reply }; desk(d); on { prefs.edit().putBoolean("ai.noSpend", true).commit() }
        assertEquals(listOf("openrouter/free"), on { directAI.choices().map { it.model } })
        var said: String? = null; val free = on { directAI.choices().single() }
        on { directAI.ask(free, "q", "t", null, { true }, {}, web = true) { said = it } }
        until("refused") { said != null }; assertTrue(said!!, "web search is charged" in said!!.lowercase()); assertTrue("nothing was sent", d.asked.isEmpty())
        note(); ask(); says("Ask · free"); assertFalse("no web search offered", on { all().any { (it as? TextView)?.text?.startsWith("Search the web too") == true } })
    }

    @Test fun whatItCanCostIsSaidAndLimited() = walk {
        val d = Desk { reply }; desk(d); note(); ask(); says("Ask · free"); pickModel("Paid model"); says("Ask · up to $"); snap("l14-cost"); on { purse.setLimits(1000, 5_000_000_000) }; on { all().first { (it as? TextView)?.text?.startsWith("Ask · up to") == true }.performClick() }
        says("Your limit for one request is"); assertTrue("Nothing was sent", d.asked.isEmpty()); pickModel("Unpriced model"); says("does not say beforehand"); on { all().first { (it as? TextView)?.text?.startsWith("Ask · cost not known") == true }.performClick() }; SystemClock.sleep(200); assertTrue(d.asked.isEmpty())
        tap("Allow unknown cost for OpenRouter"); until("allowed") { all().any { (it as? TextView)?.text?.startsWith("Ask · cost not known") == true && it.isEnabled } }
        on { purse.setLimits(250_000_000, 5_000_000_000) }; pickModel("Paid model"); on { all().first { (it as? TextView)?.text?.startsWith("Ask · up to") == true }.performClick() }; says("The answer is here"); val e = on { purse.entries() }.single(); assertEquals(folio.answer.Spent.State.DONE, e.state); assertTrue(e.reserved in 1..250_000_000); assertFalse("retrieval" in e.toString())
    }

    /** No account, no request: exact passages, changed and kept in a draft at the cursor, once. */
    @Test fun withoutAnyModelPassagesBecomeSectionsToKeep() = walk {
        on { Outside.allowed = false }; val paper = fixture(); val sent = android.net.TrafficStats.getUidTxBytes(android.os.Process.myUid()); note(); ask(); says("Connect an account"); snap("l15-offline"); tap("Look in my papers and notes"); says("in your papers"); snap("l16-passages")
        assertTrue(texts().any { "72%" in it && "58%" in it }); says("for you to judge"); on { all().first { (it as? TextView)?.text?.startsWith("E1  ") == true }.performClick() }; until("the page of the source") { evidence!!.step is EvidencePanel.Step.Original }; snap("l17-source"); on { evidence!!.back() }; says("in your papers")
        section("“After 24 hours"); tap("Keep"); tap("Keep 1 section"); pickPlace("In a new draft"); snap("l18-draft"); tap("Add"); says("Saved as the draft"); val made = on { store.list() }.first { it.kind == Kind.DRAFT && "does retrieval practice help" in it.title }
        assertTrue(made.text, "> After 24 hours" in made.text && "folio://" in made.text && "AI ·" !in made.text); assertFalse("generated" in made.tags); assertEquals(paper.id, on { store.get(paper.id) }!!.id)
        assertEquals("Nothing left the tablet", sent, android.net.TrafficStats.getUidTxBytes(android.os.Process.myUid()))
    }

    @Test fun aPrivateNoteIsAnsweredHereAndNeverSent() = walk {
        val d = Desk { reply }; desk(d); on { create(Doc(title = "Diary", localOnly = true, strokes = Hand.write("secret", 70f, 220f, 4f, "ask").map { it.copy(transcript = "secret", group = "ask") })) }; until("the note") { doc.title == "Diary" }; on { askSelection(doc.strokes) }; says("never sent to an AI"); assertTrue(texts().none { it.startsWith("Ask ·") }); assertTrue(d.asked.isEmpty())
    }
    @Test fun anAnswerGoesIntoADraftAtTheCursorInOneStep() = walk {
        val d = Desk { reply }; desk(d); on { create(Doc(title = "My draft", kind = Kind.DRAFT, text = "First paragraph about practice.\n\nSecond paragraph.\n")) }; until("the draft") { doc.title == "My draft" && editor != null }; on { editor!!.setSelection(6); askSelection(text = "First paragraph about practice.", end = 31) }; until("the question") { all().any { it.getTag(R.id.answer_section) == "question" } }; tap("Ask · free"); says("The answer is here")
        section("Retrieval practice helped"); tap("Keep"); tap("Keep 1 section"); says("After the paragraph with your cursor"); snap("l19-cursor"); tap("Add"); until("in the draft") { "14 percentage points" in doc.text }; snap("l20-in-draft"); val t = on { doc.text }; assertTrue(t, t.startsWith("First paragraph about practice.\n\nRetrieval practice helped") && t.trimEnd().endsWith("Second paragraph.") && "*AI · OpenRouter · Stand-in model*" in t); on { undo() }; until("as it was") { doc.text == "First paragraph about practice.\n\nSecond paragraph.\n" }
    }

    /** The page belongs to the pen while an answer comes in: every stroke lands, and neither the view nor what is being read moves. */
    @Test fun writingGoesOnWhileAnAnswerComesIn() = walk {
        val d = Desk { reply + "\n\n" + reply.replace("## What", "## Again what") }; desk(d); val start = note(); ask(); d.slow = 45; d.open = true; tap("Ask · free"); says("What the two studies say"); until("the page is at rest") { !Motion.moving }; val before = on { Triple(sheet.screenPoint(100f, 400f).let { it.x to it.y }, page, evidence!!.scrolled) }
        pen((0 until 24).map { i -> val x = 70f + i % 8 * 34f; val y = 290f + i / 8 * 26f; listOf(x to y, x + 9f to y + 14f, x + 18f to y + 3f) }, 5)
        assertTrue("It was still coming in", on { evidence!!.lens.busyNow }); until("every stroke") { doc.strokes.size == start.strokes.size + 24 }; d.open = false
        assertEquals(before, on { Triple(sheet.screenPoint(100f, 400f).let { it.x to it.y }, page, evidence!!.scrolled) }); says("The answer is here, in 18 sections."); assertEquals(start.strokes, on { doc.strokes.take(start.strokes.size) }); assertEquals(start.strokes.size + 24, on { doc.strokes.size })
    }
    /** One section that does not come changes nothing about the answer it belongs to. */
    @Test fun aWordingThatFailsLeavesTheAnswerAsItWas() = walk {
        val d = Desk { reply }; desk(d); note(); ask(); tap("Ask · free"); says("The answer is here"); val before = on { evidence!!.lens.answer!! }
        d.fails = AiIssue.OFFLINE; d.stopAt = 2; section("Retrieval practice helped"); tap("Rework"); SystemClock.sleep(200); pickInDialog("Simpler"); tap("Simpler · free"); until("the end") { !evidence!!.lens.busyNow }; SystemClock.sleep(200)
        assertEquals(before, on { evidence!!.lens.answer }); assertEquals(before.finish, on { shelfOfAnswers.get(before.id)!!.finish }); assertTrue("The rest is not asked for", texts().none { it.startsWith("Go on ·") }); d.fails = null; d.stopAt = Int.MAX_VALUE
        section("Retrieval practice helped"); tap("Keep"); says("Keep 1 section")
    }
    /** What was made from a private note does not go into one that syncs, not even through an answer. */
    @Test fun anAnswerIsAsPrivateAsWhatItWasMadeFrom() = walk {
        val d = Desk { reply }; desk(d); val secret = Doc(title = "Diary", localOnly = true, text = "secret"); on { store.save(secret) }; val n = note(); ask(); val drafts = on { store.list() }.count { it.kind == Kind.DRAFT }
        on { evidence!!.lens.open(folio.answer.Answer("answer-00000009", "What helped?", doc = n.id, from = listOf(secret.id), route = "Stand-in").reading("Retrieval helped a lot.", true)) }; section("Retrieval helped"); tap("Keep"); tap("Keep 1 section"); pickPlace("In a new draft"); tap("Add"); SystemClock.sleep(600)
        assertEquals(drafts, on { store.list() }.count { it.kind == Kind.DRAFT }); assertEquals(n.strokes, on { doc.strokes }); assertTrue(d.asked.isEmpty())
    }
    private fun Walk.slide(name: String, share: Float) { on { (all().first { it is android.widget.SeekBar && it.contentDescription?.startsWith(name) == true } as android.widget.SeekBar).let { b -> evidence!!.scrollTo(maxOf(0, evidence!!.scrolled + IntArray(2).also(b::getLocationInWindow)[1] - 700)); b } }; SystemClock.sleep(250)
        val (x, y, w) = on { val b = all().first { it is android.widget.SeekBar && it.contentDescription?.startsWith(name) == true } as android.widget.SeekBar; val p = IntArray(2).also(b::getLocationOnScreen); Triple(p[0] + b.paddingLeft + (b.width - b.paddingLeft - b.paddingRight) * b.progress / b.max.toFloat(), p[1] + b.height / 2f, p[0] + b.paddingLeft + (b.width - b.paddingLeft - b.paddingRight) * share) }
        val t = SystemClock.uptimeMillis(); fun send(a: Int, at: Float, n: Long) { val e = android.view.MotionEvent.obtain(t, t + n, a, at, y, 0); e.source = android.view.InputDevice.SOURCE_TOUCHSCREEN; ins.uiAutomation.injectInputEvent(e, true); e.recycle() }
        send(android.view.MotionEvent.ACTION_DOWN, x, 0); for (i in 1..12) { send(android.view.MotionEvent.ACTION_MOVE, x + (w - x) * i / 12, i * 16L); SystemClock.sleep(16) }; send(android.view.MotionEvent.ACTION_UP, w, 210); SystemClock.sleep(150) }
    /** A handwritten formula is drawn here and tried out with a slider. Nobody is asked, and the first values stay beside the kept ones. */
    @Test fun aHandwrittenFormulaIsDrawnAndTriedOut() = walk {
        val d = Desk { reply }; desk(d); on { create(Doc(title = "Parabolas", strokes = Hand.write("y = ax2 + bx + c", 70f, 220f, 4f, "f").map { it.copy(transcript = "y = ax² + bx + c", group = "f") })) }; until("the note") { doc.title == "Parabolas" }; val ink = on { doc.strokes }; ask(); says("Draw y = "); snap("l30-offer"); on { all().first { (it as? TextView)?.text?.startsWith("Draw y = ") == true }.performClick() }; says("It opens upward"); snap("l31-graph")
        assertTrue("No model was asked", d.asked.isEmpty()); slide("b", .25f); until("the other values") { seen().any { it.startsWith("Now: ") } }; assertTrue(texts().any { it == "Keep these values" }); snap("l32-tried"); val was = on { evidence!!.lens.answer!!.sections.single().versions.size }; tap("Keep these values"); says("Your values"); assertEquals(was + 1, on { evidence!!.lens.answer!!.sections.single().versions.size }); snap("l33-kept")
        // Exact values, and words instead of a picture when one cannot be.
        on { (all().first { it is EditText && it.tag == "a" } as EditText).apply { setText("0"); onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE) } }; says("It is a straight line"); on { (all().first { it is EditText && it.tag == "a" } as EditText).apply { setText("many"); onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE) } }; says("is not a number Folio can use"); tap("Reset"); says("It opens upward"); tap("Show the numbers"); says("Hide the numbers"); assertEquals(ink, on { doc.strokes }); assertTrue(d.asked.isEmpty())
    }
    @Test fun countsAndAttentionAreWorkedOutNotBelieved() = walk {
        val d = Desk { "## Two ways to count\n\n```rates\nof: tasks solved\nA: easy 9/10, difficult 54/90\nB: easy 72/90, difficult 5/10\n```\n\n```attention\nsize: 4\nscores: 0, 2, 1\nwords: the, cat, sat\n```\n\n```graph\ny = x^3\n```" }; desk(d); note(); ask(); tap("Ask · free"); says("The answer is here"); says("Both are right"); says("It gets 66.5% of the attention"); assertTrue(texts().any { "parabolas" in it }); snap("l34-rates"); on { evidence!!.scrollTo(1500) }; SystemClock.sleep(150); snap("l35-attention")
    }
    /** Two places read the same. Only the selected one changes, by the changes that were left ticked, and in one step. */
    @Test fun aParagraphIsRewordedWordByWord() = walk {
        val d = Desk { "It helped some students, and it may last." }; desk(d); val one = "It helps all students, and it lasts."; on { create(Doc(title = "My draft", kind = Kind.DRAFT, text = "$one\n\n$one\n")) }; until("the draft") { doc.title == "My draft" && editor != null }; on { askSelection(text = one, end = one.length * 2 + 2) }; until("the question") { all().any { it.getTag(R.id.answer_section) == "question" } }
        tap("More"); pickInDialog("Say it more exactly, word by word"); says("Your words"); assertTrue(d.asked.isEmpty()); tap("Suggest fewer claims · free"); says("suggested by"); assertEquals(1, d.asked.size); assertTrue(one in d.asked[0].second!! || one in d.asked[0].first); snap("l36-reword"); on { (all().first { it is android.widget.CheckBox && "lasts" in it.text } as android.widget.CheckBox).performClick() }; says("and it lasts."); tap("Apply ${on { all().count { it is android.widget.CheckBox && it.isChecked } }} ${if (on { all().count { it is android.widget.CheckBox && it.isChecked } } == 1) "change" else "changes"}")
        until("the new words") { "some students" in doc.text }; val t = on { doc.text }; assertEquals("$one\n\nIt helped some students, and it lasts.\n", t); on { undo() }; assertEquals("$one\n\n$one\n", on { doc.text })
    }
    /** What is expected is kept first. Its result stays out of what Folio finds until it is opened, and only the person says what that changed. */
    @Test fun anExpectationComesBeforeItsResult() = walk {
        val paper = fixture(); note(); ask(); tap("Look in my papers and notes"); says("in your papers"); assertTrue(texts().any { "72%" in it }); on { evidence!!.back() }; until("the question") { all().any { it.getTag(R.id.answer_section) == "question" } }; tap("More"); pickInDialog("Write down what I expect first"); says("What I expect"); on { (all().first { it is EditText } as EditText).setText("I expect the gap to be at least 20 points.") }
        tap("Choose the result"); pickInDialog("Sample A 2026, all of it"); says("all of it"); snap("l37-expect"); tap("Keep this and the result closed"); until("the note about it") { doc.title.startsWith("I expect: ") }; says("You expected, on "); snap("l38-closed"); assertTrue(texts().none { "72%" in it })
        val hidden = on { store.list() }.let { docs -> folio.research.inquire("retrieval practice 24 hours", docs, true).found }; assertTrue(hidden.toString(), hidden.none { it.doc.id == paper.id }); tap("Open the result"); says("The result, opened on "); assertTrue(on { "Opened on" in doc.text }); says("Did it change your mind?"); tap("Yes, it did"); says("You said it changed your mind"); snap("l39-open"); on { undo() }; assertFalse(on { "It changed my mind" in doc.text }); assertEquals(paper.id, on { store.get(paper.id) }!!.id)
    }
    /** From a handwritten question to a source that may be used, its formula with numbers to try, and a draft that says where all of it came from. The source is a made-up teaching text. */
    @Test fun attentionIsExplainedFromASourceAndTriedOut() = walk {
        val lines = listOf("Teaching text, written for this test.", "Attention weights are softmax(QKᵀ/√dₖ).", "If the numbers in a query and a key have mean 0 and variance 1 and do not depend on each other,", "their dot product has variance dₖ, so dividing by the square root of dₖ brings it back to 1.")
        val hash = on { store.putBlob(page(listOf("Teaching text, written for this test.", "Attention weights are divided by the square root of d.")).toByteArray(Charsets.ISO_8859_1).inputStream()) }; on { store.save(Doc(title = "Why attention is divided", kind = Kind.PDF, pages = 1, pdfHash = hash, pageText = listOf(lines.joinToString("\n")), source = Doc().source.copy(author = "Teaching text", date = "2026"))) }
        val words = "Why does self-attention divide by the square root of dₖ?"; on { create(Doc(title = "Attention", strokes = Hand.write("why divide by root dk", 70f, 220f, 4f, "a").map { it.copy(transcript = words, group = "a") })) }; until("the note") { doc.title == "Attention" }; val ink = on { doc.strokes }; ask(); tap("Look in my papers and notes"); says("in your papers"); assertTrue(texts().toString(), texts().any { "variance dₖ" in it }); snap("l40-source")
        on { all().first { (it as? TextView)?.text?.startsWith("Try softmax") == true }.performClick() }; says("It gets 88.1% of the attention without the division and 73.1% after dividing by √4 = 2"); says("only the divisor changes"); on { evidence!!.scrollTo(2000) }; SystemClock.sleep(150); snap("l41-figure")
        on { (all().first { it is EditText && it.tag == "size" } as EditText).apply { setText("0"); onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE) } }; says("dₖ is a whole number from 1"); on { (all().first { it is EditText && it.tag == "size" } as EditText).apply { setText("16"); onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE) } }; says("62.2% after dividing by √16 = 4")
        val ids = on { evidence!!.lens.answer!!.shown }; val quote = ids.first { x -> x.now.blocks[0].part == Part.QUOTE }.words; section("“" + quote.take(18)); tap("Keep"); section("softmax(QKᵀ/√dₖ) with"); tap("Keep"); tap("Keep 2 sections"); pickPlace("In a new draft"); tap("Add"); says("Saved as the draft"); val made = on { store.list() }.first { it.kind == Kind.DRAFT && "0.731059" in it.text }
        assertTrue(made.text, "folio://" in made.text && "softmax(QKᵀ/√dₖ) with dₖ = 4" in made.text && "only the divisor changes" in made.text); assertEquals("The handwriting is as it was", ink, on { doc.strokes })
    }
    @Test fun itReadsWellAtNight() = walk { val d = Desk { reply }; desk(d); on { settings.night = true; render() }; note(); ask(); tap("Ask · free"); says("The answer is here"); snap("l21-night"); on { evidence!!.scrollTo(900) }; SystemClock.sleep(150); snap("l22-night-figures") }

    /** Pages come from the service's own list, open only when touched, and the search is a tick of its own. */
    @Test fun theWebIsSearchedOnlyWhenTickedAndItsPagesAreNamed() = walk {
        val d = Desk { "It helps after a day [nature.com](https://www.nature.com/a1). Elsewhere [this](https://evil.example/x) disagrees." }; d.listed = listOf(folio.answer.Page("https://www.nature.com/a1", "Sleep and memory", "It helps after a day.")); desk(d); val went = CopyOnWriteArrayList<String>(); on { directAI.browse = { went += it; true } }
        note(); ask(); says("Ask · free"); on { (all().first { it is android.widget.CheckBox && it.text.startsWith("Search the web too") } as android.widget.CheckBox).performClick() }; says("Ask · up to $0.05"); assertTrue(d.asked.isEmpty()); tap("Ask · up to $0.05"); says("The answer is here"); snap("l23-web")
        assertTrue("Search the web." in d.asked[0].first); assertTrue(texts().any { "E2" in it && "not among the pages found" in it }); assertTrue("Nothing opened by itself", went.isEmpty()); on { all().first { (it as? TextView)?.text?.startsWith("E2  Sleep and memory · nature.com") == true }.performClick() }; assertEquals(listOf("https://www.nature.com/a1"), went.toList())
        section("It helps after a day"); tap("Keep"); tap("Keep 1 section"); pickPlace("In a new draft"); tap("Add"); says("Saved as the draft"); val t = on { store.list() }.first { it.kind == Kind.DRAFT }.text; assertTrue(t, "[Sleep and memory · nature.com](https://www.nature.com/a1), found " in t && "evil.example" !in t)
    }
    @Test fun aPassageCanBeLeftOutAndBroughtBack() = walk {
        on { Outside.allowed = false }; fixture(); note(); ask(); tap("Look in my papers and notes"); says("in your papers"); section("“After 24 hours"); tap("More"); SystemClock.sleep(200); pickInDialog("Leave this passage out"); says("Left out for"); until("gone") { seen().none { it.startsWith("“After 24 hours") } }
        on { evidence!!.close() }; ask(); tap("Look in my papers and notes"); says("left out"); snap("l24-left"); tap("One passage is left out"); SystemClock.sleep(200); pickInDialog("Sample A"); says("in your papers")
    }

    private fun Walk.pickInDialog(start: String) { val end = SystemClock.uptimeMillis() + 5000
        while (SystemClock.uptimeMillis() < end) { fun go(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? = if (n == null) null else if (n.text?.startsWith(start) == true) n else (0 until n.childCount).firstNotNullOfOrNull { go(n.getChild(it)) }
            var n = go(ins.uiAutomation.rootInActiveWindow); while (n != null && !n.isClickable) n = n.parent; if (n != null && n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) { SystemClock.sleep(150); return }; SystemClock.sleep(60) }
        fail("No “$start” in the dialog") }
    private fun Walk.pickModel(name: String) { on { all().first { it.contentDescription?.startsWith("Model:") == true }.performClick() }; pickInDialog("OpenRouter · $name"); says(name) }
    private fun Walk.pickPlace(name: String) { says(name); on { all().first { it is android.widget.RadioButton && it.text.startsWith(name) }.performClick() }; SystemClock.sleep(100) }
    private fun Walk.fixture(): Doc { val bytes = this@AnswerTest.page(listOf("After 24 hours, 40 participants recalled 72% of items with", "retrieval practice and 58% with rereading.")); val hash = on { store.putBlob(bytes.toByteArray(Charsets.ISO_8859_1).inputStream()) }
        val d = Doc(title = "Recall after a day", kind = Kind.PDF, pages = 1, pdfHash = hash, pageText = listOf("After 24 hours, 40 participants recalled 72% of items with retrieval practice and 58% with rereading."), source = Doc().source.copy(author = "Sample A", date = "2026")); on { store.save(d) }; return d }
}
