package studio.folio.tablet

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import folio.research.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * The opening walk on the running app: a pen draws the lasso and writes the question through the window.
 */
internal class EvidenceFlowTest : WindowWalk() {
    @Test fun aClaimIsLinkedComparedTestedAndLeftUntouched() = walk {
        var ready = false
        on { work({ store.study() }) { open(it); ready = true } }
        until("the study") { ready && doc.id == "study-notes" && sheet.isLaidOut }
        snap("1-writing")
        val ink = on { doc.strokes }
        val started = SystemClock.elapsedRealtime()

        // 1. Circle “14 points”, choose the table, check the values, link.
        lasso(boxOf("study-gap"))
        snap("2-selected")
        link(); sees("Found in your papers")
        on { views().filterIsInstance<EditText>().first().setText("14 points") }
        sees("The difference is 14 percentage points"); snap("3-offers")
        on { views().first { it.contentDescription?.startsWith("72%  ·  58%") == true }.performClick() }
        sees("Difference: 14 percentage points"); sees("about 24.14%"); snap("4-values")
        link(); sees("Retrieval practice and rereading")
        until("the ink link") { doc.strokes.filter { it.id.startsWith("study-gap") }.all { it.link == "folio://excerpt/study-cited" } }
        assertEquals("the handwriting itself is unchanged", ink.map { Triple(it.id, it.samples, it.color) }, on { doc.strokes.map { Triple(it.id, it.samples, it.color) } })

        // 2. Write the question with the pen, link it, and compare.
        val before = on { doc.strokes.size }
        // The place at the edge of the page lies under the sheet. The page is moved until it can be written on.
        on { chooseMode(Mode.WRITE); val at = android.graphics.RectF(505f, 270f, 768f, 320f); sheet.bring(at, at, 0) }; until("the page is at rest") { !Motion.moving }
        pen(Hand.write("Still true after a week?", 520f, 290f, 1.3f, "x").map { s -> s.samples.map { it.x to it.y } })
        until("the question is saved") { doc.strokes.size >= before + 20 }
        val asked = on { doc.strokes.drop(before) }
        snap("5-question")
        lasso(asked.extent())
        link(); sees("Already confirmed")
        on { views().filterIsInstance<EditText>().first().setText("Still true after a week?") }
        on { views().last { it.contentDescription?.startsWith("72%  ·  58%") == true }.performClick() }
        sees("51%"); sees("Check and add"); snap("6-compare")
        tap("Check and add"); sees("Difference: 1 percentage point"); tap("Add to the comparison")
        sees("At seven days the difference is 1 percentage point. Nothing longer is linked."); sees("at least a week")
        tap("Check this rule here"); sees("Passes: 14 points, at least 10"); snap("7-compared")

        // 3. Leave a paper out, then put it back.
        val kept = on { store.list().associateBy { it.id } to store.headId("study-notes") }
        val heads = on { store.list().associate { it.id to store.headId(it.id) } }
        tap("Test this idea"); tap("Leave out Sample A 2026")
        sees("Not available"); sees("Its only linked source is left out"); snap("8-left-out")
        until("the page says so") { sheet.callouts.size == 2 && sheet.callouts.all { it.lost } }
        tap("Restore"); until("everything is back") { sheet.callouts.isEmpty() }

        // 4. Hold the value at 62, at 68, and a hair under.
        fun suppose(v: String) { on { views().filterIsInstance<EditText>().last().setText(v) }; ins.waitForIdleSync() }
        suppose("62"); until("4 points beside the mark") { sheet.callouts.map { it.text }.toSet() == setOf("4 points", "Your rule no longer passes") }
        sees("Your rule changes at 68%."); snap("9-what-if")
        suppose("67.99"); until("just under") { sheet.callouts.any { "no longer passes" in it.text } }
        suppose("68"); until("at the edge") { sheet.callouts.none { "rule" in it.text } }
        suppose("68.01"); until("just over") { sheet.callouts.none { "rule" in it.text } }
        tap("Done"); until("nothing is left of it") { sheet.callouts.isEmpty() }
        val took = SystemClock.elapsedRealtime() - started
        assertEquals("a trial writes nothing", heads, on { store.list().associate { it.id to store.headId(it.id) } })
        assertEquals(kept.first, on { store.list().associateBy { it.id } })
        assertTrue(on { store.search("no longer passes") }.isEmpty())
        android.util.Log.i("FolioEvidence", "walk took $took ms with photographs=$photos")

        // The same correction can be taken here, and back.
        val old = on { store.get("study-draft")!!.text }
        on { work({ store.studyCorrection() }) { evidence!!.load() } }
        sees("Sample A 2027 changes a number you used"); sees("Accept the change"); SystemClock.sleep(500); snap("11-correction")
        tap("Accept the change"); sees("Changed in “What lasts”")
        until("the new words") { "by 4 percentage points for at least a week in everyone. [Sample A 2027, p. 3]" in store.get("study-draft")!!.text }
        assertTrue("the mark keeps what was written then", on { doc.strokes.filter { it.id.startsWith("study-gap") }.all { it.link == "folio://excerpt/study-cited" } })
        sees("Written from the earlier edition"); sees("Does not pass: 4 points, at least 10"); snap("12-accepted")
        tap("Undo this change"); until("the old words") { store.get("study-draft")!!.text == old }; sees("Sample A 2027 changes a number you used")

        // Asking in Folio: an account is the next step, and what would be sent can be read before there is one.
        assertFalse("a new install contacts no AI service", folio.assistant.Outside.allowed)
        tap("Ask Folio about this")
        // A dialog is a window of its own, so it is read the way a screen reader does.
        fun nodes(n: android.view.accessibility.AccessibilityNodeInfo? = ins.uiAutomation.rootInActiveWindow): List<android.view.accessibility.AccessibilityNodeInfo> = if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { nodes(n.getChild(it)) }
        fun shown() = nodes().joinToString("\n") { "${it.text ?: ""}" }
        repeat(60) { if ("See what is sent" !in shown()) SystemClock.sleep(50) }
        assertTrue(shown(), "Connect an account" in shown() && "another app" !in shown())
        nodes().first { it.text?.toString() == "See what is sent" }.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
        repeat(60) { if ("[E1]" !in shown()) SystemClock.sleep(50) }
        val words = shown(); snap("13-ask-here")
        assertTrue(words, "[E1] After 24 hours, 40 participants recalled 72% of items with retrieval practice and 58% with rereading." in words && "[E2] At seven days" in words)
        for (private in listOf("folio://", "study-cited", "Does retrieval last", "What lasts")) assertFalse(private, private in words)
        ins.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); SystemClock.sleep(300)
        tap("Close evidence"); until("the panel is gone") { evidence == null }
        snap("10-after")
    }

    /** Every stroke of a written line begins where the pen touched, the first one after a change of tool most of all. */
    @Test fun theFirstStrokeAfterChangingToolsStartsWhereThePenTouched() = walk {
        var ready = false
        on { work({ store.study() }) { open(it); ready = true } }
        until("the study") { ready && doc.id == "study-notes" && sheet.isLaidOut }
        val report = mutableListOf<String>()
        for (round in 0 until 8) {
            on { chooseMode(Mode.LASSO) }
            on { chooseMode(Mode.WRITE) }
            val before = on { doc.strokes.size }
            val sent = Hand.write("Still 5", 520f + round / 4 * 88f, 130f + round % 4 * 60f, 1.2f, "x", seed = round).map { s -> s.samples.map { it.x to it.y } }
            pen(sent)
            until("the line is saved") { doc.strokes.size >= before + sent.size }
            on { doc.strokes.drop(before) }.zip(sent).forEachIndexed { i, (got, want) ->
                val first = got.samples.first(); val last = got.samples.last()
                val head = kotlin.math.hypot(first.x - want.first().first, first.y - want.first().second)
                val tail = kotlin.math.hypot(last.x - want.last().first, last.y - want.last().second)
                // Every place the pen went is on the saved line, not only its ends.
                val off = want.maxOf { (x, y) -> got.samples.zipWithNext().minOfOrNull { (a, b) ->
                    val dx = b.x - a.x; val dy = b.y - a.y; val n = dx * dx + dy * dy
                    val t = if (n == 0f) 0f else (((x - a.x) * dx + (y - a.y) * dy) / n).coerceIn(0f, 1f)
                    kotlin.math.hypot(x - a.x - t * dx, y - a.y - t * dy)
                } ?: kotlin.math.hypot(x - first.x, y - first.y) }
                if (head > 2f || tail > 2f || off > 2f) report += "round $round stroke $i: start off by $head, end by $tail, path by $off, ${got.samples.size} of ${want.size} samples"
            }
        }
        snap("strokes")
        assertTrue(report.joinToString("\n"), report.isEmpty())
    }

    /** From the panel to the sentence it is about: the draft opens at those words, and changing them there is an ordinary edit. */
    @Test fun aFlaggedPhraseOpensInTheDraftAndIsChangedThereAsOneEdit() = walk {
        var ready = false
        on { work({ store.study(); val a = store.get("study-paper-a")!!; store.save(a.copy(excerpts = a.excerpts.map { it.with(proposals(a.pageText[1]).first().finding) }), a); store.get("study-notes")!! }) { open(it); ready = true } }
        until("the study") { ready && doc.id == "study-notes" && sheet.isLaidOut }
        on { openEvidence("study-cited") }
        sees("72% and 58% differ by 14 percentage points"); val before = on { store.get("study-draft")!!.text }
        tap("Show “14%” in the draft")
        until("the draft at the phrase") { textMode && doc.id == "study-draft" && editor?.let { it.text.substring(it.selectionStart, it.selectionEnd) } == "14%" }
        sees("72% and 58% differ by 14 percentage points"); snap("14-in-draft")
        tap("Change to “14 percentage points”")
        until("the open draft") { "memory by 14 percentage points for at least a week" in editor!!.text.toString() }
        until("the panel agrees") { texts().none { "differ by 14 percentage points" in it } && texts().any { "The linked result was measured at 24 hours" in it } }
        on { undo() }; until("one undo") { editor!!.text.toString() == before && doc.text == before }
        tap("Close evidence"); until("closed") { evidence == null && textMode && editor!!.text.toString() == before }
    }

    /** Another subject, at night, by hand: a box drawn on the page, names typed, a mistake corrected, and everything undone. */
    @Test fun aDifferentStudyIsLinkedByHandAndEveryChangeCanBeTakenBack() = walk {
        val words = listOf("Seedlings were counted again after four weeks.", "Shaded beds 64.5%", "Open beds 71%")
        val pdf = page(words)
        val quote = "Open beds gained about 7 points"
        var ready = false
        on {
            settings.night = true
            work({
                val hash = store.putBlob(pdf.byteInputStream())
                // Two decoys: a private paper with the same numbers, and a paper in another project.
                store.save(Doc(id = "secret", title = "PRIVATE MARKER", kind = Kind.PDF, pdfHash = hash, project = "Garden", localOnly = true, pageText = listOf(words.joinToString("\n"))))
                store.save(Doc(id = "other", title = "Elsewhere", kind = Kind.PDF, pdfHash = hash, project = "Other", pageText = listOf(words.joinToString("\n"))))
                store.save(Doc(id = "beds", title = "Seedlings", kind = Kind.PDF, pdfHash = hash, project = "Garden", source = Source(author = "Field log", date = "2025")))
                store.save(Doc(id = "garden", title = "Garden", project = "Garden", strokes = Hand.write("gained 7 points", 90f, 160f, 1.6f, "ink"))).doc
            }) { open(it); ready = true }
        }
        until("the note") { ready && doc.id == "garden" && sheet.isLaidOut }
        lasso(boxOf("ink")); link(); sees("No compared values found")
        assertFalse(on { texts().any { "PRIVATE" in it || "Elsewhere" in it } })
        on { views().filterIsInstance<EditText>().first().setText("gained 7 points") }
        tap("Choose a passage yourself"); sees("Draw a box around the numbers.")
        until("the page picture") { views().any { it.contentDescription?.startsWith("Page 1 of Seedlings") == true && it.height > 300 } }
        SystemClock.sleep(400)
        val (x, y, w) = on { val v = views().first { it.contentDescription?.startsWith("Page 1 of Seedlings") == true }; val at = IntArray(2); v.getLocationOnScreen(at); Triple(at[0].toFloat(), at[1].toFloat(), v.width.toFloat()) }
        val start = SystemClock.uptimeMillis()
        for (i in 0..10) {
            val e = MotionEvent.obtain(start, start + i * 8L, when (i) { 0 -> MotionEvent.ACTION_DOWN; 10 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE },
                x + w * (.09f + .05f * i), y + w * 768 / 576 * (.168f + .0075f * i), 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN; ins.uiAutomation.injectInputEvent(e, true); e.recycle()
        }
        sees("Difference: -6.5 percentage points"); snap("n1-by-hand")
        sees("Your note says") ; link(); sees("Open beds and Shaded beds"); sees("6.5 points")
        until("the link") { doc.strokes.all { it.link != null } }
        val stored = on { store.get("beds")!!.excerpts.single().comment }
        assertEquals("Values · Shaded beds = 64.5% · Open beds = 71%", stored.lines().single().substringBefore(" · measured"))
        assertFalse(quote in stored)

        // A draft that says something else; the change is one step and can be taken back.
        val id = on { store.get("beds")!!.excerpts.single().id }
        on { work({ store.save(Doc(id = "report", title = "Report", kind = Kind.DRAFT, project = "Garden", text = "Shade cost us 7 points [log](folio://excerpt/$id).")) }) { evidence!!.load() } }
        sees("The linked passage gives 64.5% and 71%, 6.5 percentage points."); tap("Keep “7 points” as written"); sees("Kept as written: “7 points”")
        assertEquals("kept with the draft, not in the paper", listOf(1, 0), on { listOf(store.get("report")!!.tags.size, store.get("beds")!!.tags.size) }); assertFalse("7 points" in on { store.get("beds")!!.excerpts.single().comment })
        tap("Test this idea"); snap("n2-night")
        tap("Done"); tap("Close evidence"); on { undo() }
        until("the link is undone") { doc.strokes.all { it.link == null } }
        on { settings.night = false }
    }
}
