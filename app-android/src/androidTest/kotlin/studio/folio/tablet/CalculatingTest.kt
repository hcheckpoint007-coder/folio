package studio.folio.tablet

import android.widget.EditText
import folio.*
import folio.Rect
import folio.compute.*
import org.junit.Assert.*
import org.junit.Test

/** A line written with the pen is read, confirmed, given its values, tried with others, and left as it was. */
internal class CalculatingTest : WindowWalk() {
    private val shapes = mapOf('T' to "00 60/30 38", '=' to "02 62/06 66", 'L' to "00 08 68", 'X' to "00 68/60 08", 'N' to "08 00 68 60", 'F' to "60 00 08/04 54")
    /** Capitals as a person prints them: not quite straight, and a little different each time. */
    private fun Walk.print(text: String, x: Float, y: Float, unit: Float = 5f) {
        val lines = text.mapIndexedNotNull { i, c -> shapes[c]?.let { s -> s.split('/').map { l -> l.split(' ').map { (it[0] - '0') to (it[1] - '0') }.zipWithNext().flatMap { (a, b) -> (0..6).map { n -> val t = n / 6f
            (x + i * 9.5f * unit + (a.first + (b.first - a.first) * t) * unit + kotlin.math.sin(i + n * .9f) * .7f) to (y + (a.second + (b.second - a.second) * t) * unit + kotlin.math.cos(i * 2 + n * .7f) * .7f) } } } } }.flatten()
        pen(lines)
    }
    private fun Walk.type(about: String, value: String) { until("a field for $about") { views().any { it is EditText && (it.tag as? String)?.startsWith(about) == true } }; on { (views().last { it is EditText && (it.tag as? String)?.startsWith(about) == true } as EditText).setText(value) }; ins.waitForIdleSync() }
    private fun Walk.press(start: String) { until("a control “$start…”") { views().any { it.contentDescription?.startsWith(start) == true } }; on { views().last { it.contentDescription?.startsWith(start) == true }.performClick() }; ins.waitForIdleSync() }
    private fun Walk.says(result: String) = until("$result beside the line") { sheet.results.any { it.text == result } }
    private fun Walk.begin(doc: Doc) { var ready = false; on { work({ store.save(doc).doc }) { open(it); ready = true } }; until("the note") { ready && sheet.isLaidOut && this.doc.title == doc.title } }

    private val e = Excerpt(id = "cost", sourceId = "garden", hash = "", page = 0, label = "1", rects = listOf(Rect(.1f, .1f, .8f, .14f)), quote = "Over 40 days each visit to the feeder cost 12.50 USD on average.")
    private fun Walk.paper() { var ready = false; on { work({
        val pdf = android.graphics.pdf.PdfDocument().let { d -> d.finishPage(d.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(300, 400, 1).create())); java.io.ByteArrayOutputStream().also { d.writeTo(it); d.close() }.toByteArray().inputStream() }
        val hash = store.putBlob(pdf); store.save(Doc(id = "garden", title = "Feeder costs", kind = Kind.PDF, project = "Garden", pdfHash = hash, pageText = listOf(e.quote), source = Source(author = "Wren", date = "2023"), excerpts = listOf(e.copy(hash = hash)))) }) { ready = true } }; until("the paper") { ready } }

    @Test fun aWrittenLineBecomesASumWithItsValuesAndCanBeTried() = walk {
        paper(); begin(Doc(title = "Costs", project = "Garden")); print("T = L X N", 110f, 220f); until("the writing") { doc.strokes.size == 8 }
        val ink = on { doc.strokes }; val head = on { doc }
        on { selection(doc.strokes) }; tap("More selection actions"); tap("Calculate…"); sees("What does this say?"); until("the reading") { views().any { it is EditText && it.text.toString() == "T = L × N" } }; sees("It needs a value for L and N."); snap("k1-say")
        assertSame("reading changes nothing", head, on { doc }); tap("Use this"); sees("L needs a value"); says("?")
        tap("Take L from a paper"); sees("feeder cost 12.50 USD"); snap("k2-sources"); press("Use 12.50 USD from"); sees("L is 12.50 USD."); tap("Write it on the page")
        sees("N needs a value"); tap("Write a value for N"); type("Value of N", "40"); sees("N is 40."); tap("Write it on the page"); sees("500 USD"); says("= 500 USD"); snap("k3-result")
        // The pen's ink is what it was; the values stand under it as type, one of them with its source.
        val done = on { doc }; assertEquals(ink.map { it.samples }, done.strokes.take(8).map { it.samples }); assertEquals(10, done.strokes.size); assertEquals("folio://excerpt/cost", done.strokes.single { it.transcript == "L = 12.50 USD" }.link)
        val boxes = done.strokes.drop(8).map { it.bounds() } + ink.extent(); for (i in boxes.indices) for (j in 0 until i) assertFalse("lines do not cover each other", android.graphics.RectF.intersects(boxes[i], boxes[j]))
        // A trial is only a trial.
        val head2 = on { store.headId(doc.id) }; type("Try another number for N", "30"); sees("375 USD"); sees("Only tried. Your page says 500 USD."); assertEquals(setOf("= 375 USD", "→ 30"), on { sheet.trials.map { it.text } }.toSet()); snap("k4-tried")
        assertSame(done, on { doc }); assertEquals(head2, on { store.headId(doc.id) }); tap("Put everything back"); until("500 again") { sheet.trials.isEmpty() && texts().any { it == "500 USD" } }; assertSame(done, on { doc })
        // Written down on purpose, in one step, and taken back in one.
        type("Try another number for L", "10"); sees("400 USD"); tap("Write the new value on the page"); says("= 400 USD"); assertNull("a value of one's own has no source", on { doc.strokes.single { it.transcript.startsWith("L = ") }.link }); assertEquals(10, on { doc.strokes.size })
        press("Undo this change"); says("= 500 USD"); assertEquals(done.strokes, on { doc.strokes }); assertEquals(done.tags, on { doc.tags })
        // Kept with the note, and open to doubt as soon as the ink is not what was confirmed.
        val id = on { doc.id }; begin(Doc(title = "Another", project = "Garden")); until("nothing here") { sheet.results.isEmpty() }; var back = false; on { work({ store.get(id)!! }) { open(it); back = true } }; until("back") { back && doc.id == id }; says("= 500 USD")
        on { edit(doc.copy(strokes = doc.strokes.filterNot { it.transcript == "N = 40" })) }; says("?"); tap("Undo"); says("= 500 USD"); on { edit(doc.copy(strokes = doc.strokes.filterNot { it.id == ink.last().id })) }; says("?")
    }

    @Test fun theSampleShowsItsResultAndItsLastLineCanBeConfirmed() = walk {
        var ready = false; on { work({ store.season() }) { open(it); ready = true } }; until("the sample") { ready && doc.id == "season-notes" && sheet.isLaidOut }; says("= 22.5 kg"); snap("k5-sample")
        for ((group, words) in listOf("season-bag" to "bag = 25 kg", "season-left" to "left = bag − need")) {
            on { selection(doc.strokes.filter { it.group == group }) }; tap("More selection actions"); tap("Calculate…"); until(words) { views().any { it is EditText && it.text.toString() == words } }; tap("Use this"); until("confirmed") { Working(doc).lines.any { it.text == words } } }
        says("= 2.5 kg"); sees("25 kg − 22.5 kg"); type("Try another number for days", "96"); sees("1 kg"); snap("k6-left"); tap("Close evidence"); until("the trial is gone") { sheet.trials.isEmpty() }; says("= 2.5 kg")
    }

    @Test fun aTriedValueIsWrittenWithItsWholeUnitAndADoubledNameIsNotGuessed() = walk {
        fun line(id: String, y: Float, words: String) = setInType(words, 100f, y, 18f, 0, y.toLong(), 0xff202622.toInt(), null).copy(id = id)
        val words = listOf("r" to "Cost = Price × Number", "p" to "Price = 12 USD per box", "n" to "Number = 40 boxes", "m" to "Number = 40 boxes")
        begin(words.foldIndexed(Doc(title = "Boxes", strokes = words.mapIndexed { i, (id, w) -> line(id, 200f + i * 40, w) })) { i, d, (id, w) -> if (i < 3) d.confirmLine(setOf(id), w, "2026-12-19") else d }); says("= 480 USD")
        on { openSum("r") }; type("Try another number for Price", "14"); sees("560 USD"); tap("Write the new value on the page"); says("= 560 USD"); assertTrue(on { doc.strokes.any { it.transcript == "Price = 14 USD per box" } })
        // The same name twice: which one to change is not for Folio to choose.
        on { edit(doc.confirmLine(setOf("m"), "Number = 40 boxes", "2026-12-19")) }; says("= 560 USD"); val before = on { doc }; type("Try another number for Number", "50"); sees("700 USD"); tap("Write the new value on the page"); assertSame("nothing was written", before, on { doc })
    }

    @Test fun aLongerValueGoesWhereThereIsRoomAndTwoTapsWriteOnce() = walk {
        fun line(id: String, x: Float, y: Float, words: String) = setInType(words, x, y, 18f, 0, y.toLong(), 0xff202622.toInt(), null).copy(id = id)
        begin(Doc(title = "Tight", strokes = listOf(line("r", 100f, 200f, "Cost = Price × 2"), line("p", 100f, 240f, "Price = 5 USD"), line("x", 225f, 240f, "beside it"))).confirmLine(setOf("r"), "Cost = Price × 2", "2026-12-19").confirmLine(setOf("p"), "Price = 5 USD", "2026-12-19")); says("= 10 USD"); on { openSum("r") }; type("Try another number for Price", "12500.75"); sees("25,001.50 USD")
        on { val b = views().filterIsInstance<android.widget.TextView>().first { it.text.toString() == "Write the new value on the page" }; b.performClick(); b.performClick() }; says("= 25,001.50 USD"); val all = on { doc.strokes }; assertEquals(3, all.size)
        for (i in all.indices) for (j in 0 until i) assertFalse("${all[i].transcript} over ${all[j].transcript}", android.graphics.RectF.intersects(all[i].bounds(), all[j].bounds())); on { undo() }; says("= 10 USD")
    }

    @Test fun whatHasNoPlainMeaningIsNotUsed() = walk {
        begin(Doc(title = "Refusals")); print("T = L X N", 110f, 220f); until("the writing") { doc.strokes.size == 8 }; on { selection(doc.strokes) }; tap("More selection actions"); tap("Calculate…"); until("a reading") { views().any { it is EditText && it.text.isNotBlank() } }
        for ((line, why) in listOf("T = sqrt(2)" to "does not work with sqrt", "T = 12,50" to "decimal point", "2T + 1 = 7" to "does not solve", "T = 5 KG" to "Did you mean kg")) { type("What the writing says", line); sees(why); assertFalse(line, on { views().last { (it as? android.widget.TextView)?.text?.toString() == "Use this" }.isEnabled }) }
        assertTrue(on { doc.tags }.isEmpty()); tap("Close evidence"); assertEquals(8, on { doc.strokes.size })
        // Half a line is not taken for a whole one without saying so.
        on { selection(doc.strokes.take(5)) }; tap("More selection actions"); tap("Calculate…"); type("What the writing says", "T = L"); sees("There is more writing on this line")
    }
}
