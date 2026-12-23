package folio

import folio.correct.*
import folio.resume.*
import folio.tasks.Checklist
import java.io.File
import kotlinx.serialization.json.*
import kotlin.test.*

/** Worked examples the iPhone and iPad app must reproduce exactly (app-ios/FolioTests/shared.json). FOLIO_WRITE_SHARED=1 writes them again after a wanted change. */
class SharedExamplesTest {
    private val line = "Print 15 copies at ₹8 each"
    @Test fun theExamplesSayWhatThisCodeDoes() {
        val total = Totals.find(line)!!; val note = "$line\nRoom 15\n${total.line}"; val q = Quantities.of(line); val copies = Anchor("n", q[0].key, "15"); val price = Anchor("n", q[1].key, "8")
        val uses = listOf(Use("sum", copies, "n", total.line, total.field, How.PRODUCT, "Total", factor = "8", currency = "₹"), Use("cost", price, "n", total.line, total.field, How.PRODUCT, "Total", factor = "15", currency = "₹", price = true),
            Use("card", copies, "c", "A: 15", "A: 15", How.REVIEW, "Practice card"), Use("two", copies, "c", "15 now, 15 later", "15 now, 15 later", How.COPY, "Row", at = 1), Use("on", Anchor("n", "use:sum", "120"), "c", "Budget ₹120", "Budget ₹120", How.REVIEW, "Slide"))
        val j = Json { encodeDefaults = true }; fun Use.json() = j.encodeToJsonElement(Use.serializer(), this)
        val made = buildJsonObject {
            putJsonArray("quantities") { for (t in listOf(note, "Room 15\nRoom 16\n  Room   15 ", "2.5 and 25, 1,200 or 4K, x2", "ఇల్లు 3 గదులు\nCafé 12,50,000", "Buy 12.5kg rice and 3 pans\n1,500kg at 10.30am\n12,5 kg", "Pay €12,50 or €1.200, not 1.200 or Rs 1,250.75",
                "Room\u00A015 at ₹\u00A01.200\nRoom 15 at ₹ 1.200\nRoom\u2003 15", "कमरा १५ और १२.५ किलो\nकमरा 15 और 12.5 किलो\n१२,५० या १,२५०")) addJsonObject { put("text", t); putJsonArray("found") { Quantities.of(t).forEach { x -> addJsonArray { add(x.line); add(x.start); add(x.end); add(x.value); add(x.key) } } } } }
            putJsonArray("totals") { for (t in listOf(line, "3 tickets at $12.50 each", "1200 bricks at Rs 9 each", "Room 15", "2 kg at ₹1,250 per bag", "15 copies at €12,50 each", "4 desks at $1,250.75 each", "1,500 copies at ₹8 each", "2.125 kg at ₹8 per kg", "15\u00A0copies\u00A0at\u00A0₹\u00A08\u00A0each", "१५ copies at ₹८ each")) addJsonObject { put("text", t); put("line", Totals.find(t)?.line) } }
            putJsonArray("corrections") { for ((a, v, keep) in listOf(Triple(copies, "12", setOf("sum", "two")), Triple(price, "9", setOf("cost")), Triple(copies, "12.5", setOf("sum", "card", "two", "on")))) addJsonObject {
                val texts = mapOf("n" to Quantities.retext(note, a.key, v)!!, "c" to "A: 15\n15 now, 15 later\nBudget ₹120"); val p = Ripple.plan(a, v, uses); val r = Ripple.apply(texts, p, keep, uses) as Ripple.Applied
                put("anchor", j.encodeToJsonElement(Anchor.serializer(), a)); put("value", v); putJsonArray("keep") { keep.forEach { add(it) } }; put("uses", JsonArray(uses.map { it.json() })); putJsonObject("texts") { texts.forEach { put(it.key, it.value) } }
                putJsonArray("changes") { p.changes.forEach { c -> addJsonArray { add(c.use.id); add(c.newLine); add(c.reason) } } }; putJsonObject("after") { r.texts.forEach { put(it.key, it.value) } }; put("usesAfter", JsonArray(r.uses.map { it.json() })) } }
            putJsonArray("checklists") { for (t in listOf("Mira will send the draft Friday. Could Dev review it? Do not book flights. Update — Mira will send it Monday instead. [x] Room reserved. [ ] Attach the budget.", "# Printing\n$line\n${total.line}\n2x + 3 = 11\nPay rent.\n- call Ana tomorrow",
                "Introduction to algebra\nMira to send the draft\nWe will meet on Friday.\nThere will be rain on Friday.\nMira will send the plans Friday.\nThe author uses wood instead of steel.\nMira will send it Monday instead.\nUpdate: the room is free.",
                "deposit = 200 by friday\nrent = 500\nx >= 3 by friday\nx >= 3\n2x + 3 = 11 + 4x - 2x + 3x - 7x + 100 - 40 + 12\ny = 2x + 1\nv = 3 · 6\nx = 5 mm by friday\nx = 2 (today)\n(x + 1)(x − 1) = 0.\nf(x) = x² + 1\na = b on friday\nX = 4\nPay x = 500 tomorrow",
                "x = today\nx = 4 5 on friday\nx = 1/x by friday\nx = 2/4\nx^4 = 16 by friday\nx^3 = 8\nx = 3 = y by friday\nx = .5\nx = 1.2.3 by friday\nx ≤ 7\nx < 3 > 1 = by friday\n((x) = 2 by friday\nx = ५"))
                addJsonObject { put("text", t); putJsonArray("rows") { Checklist.from(t).forEach { r -> addJsonArray { add(r.action); add(r.owner); add(r.due); add(r.status.name); add(r.change) } } }; put("written", Checklist.write(Checklist.from(t))) } }
            putJsonArray("catchUps") { for ((a, b) in listOf("Seaview hotel: ₹4,000 per night for 3 nights\n- [ ] Review the total" to "Seaview hotel: ₹4,600 per night for 3 nights\n- [ ] Review the total", "Bring water" to "Bring water\nAnd maps", line to "Print 12 copies at ₹8 each", "one\ntwo" to "one", "Hotel quote $50 today" to "Hotel quote €50 today",
                "Total for 3 nights: ₹12,000" to "Total for 3 nights: ₹13,800", "₹4,000 per night\nStaying 3 nights" to "₹4,600 per night\nStaying 3 nights", "Paid ₹500\nPaid ₹500" to "Paid ₹500", "Desk price $1,250.75 today" to "Desk price $1,250.5 today",
                "Flat price ₹2 lakh now" to "Flat price ₹1.5 crore now", "Desk price $5m today" to "Desk price $6m today", "Hotel price €1.200 today" to "Hotel price €1.300 today", "Run 5k tonight" to "Run 6k tonight", "₹500 a day for two days" to "₹450 a day for two days")) addJsonObject { put("before", a); put("now", b)
                put("changed", CatchUps.of(Checkpoint("x", "r"), Doc(id = "x", kind = Kind.DRAFT, text = a), Doc(id = "x", kind = Kind.DRAFT, text = b)).changed?.text) } }
        }.let { Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), it) + "\n" }
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "app-ios/FolioTests/shared.json") }.first { it.parentFile.isDirectory }
        if (System.getenv("FOLIO_WRITE_SHARED") == "1") file.writeText(made)
        assertEquals(file.readText(), made, "What the iPhone and iPad app is tested against no longer says what this code does.")
    }
}
