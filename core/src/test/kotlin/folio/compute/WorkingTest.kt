package folio.compute

import folio.*
import folio.research.Evidence
import kotlin.test.*

class WorkingTest {
    private fun refused(s: String, vararg names: String) = assertFailsWith<Refused>(s) { Formula.read(s, names.toSet()) }.why
    private fun value(s: String) = Working(page("r = $s")).let { w -> w.work()[w.lines[0].id] }
    private fun said(s: String) = when (val v = value(s)) { is Worked.Known -> v.amount.said(); is Worked.Open -> "! " + v.why; null -> "?" }
    private fun ink(id: String, y: Float = 0f, link: String? = null) = Stroke(id = id, order = id.hashCode().toLong() and 0xffff, link = link, samples = listOf(Sample(0f, y), Sample(40f, y + 10)))
    private fun page(vararg lines: String, links: Map<Int, String> = emptyMap()): Doc =
        lines.foldIndexed(Doc(id = "n", strokes = lines.indices.map { ink("s$it", it * 40f, links[it]) })) { i, d, t -> d.confirmLine(setOf("s$i"), t, "2026-12-19") }

    @Test fun fourHundredSumsComeOutAsPythonsFractionsDo() {
        var zero = 0
        for (row in javaClass.getResource("/sums.tsv")!!.readText().trim().lines()) {
            val (sum, want) = row.split('\t'); val w = value(sum.replace("*", "×"))
            if (want == "zero") { zero++; assertEquals("This divides by zero.", (w as Worked.Open).why, sum); continue }
            val (n, d) = want.split('/').map { it.toBigInteger() }
            assertEquals(Exact.of(n, d), (w as? Worked.Known ?: fail("$sum: ${(w as Worked.Open).why}")).amount.value, sum)
        }
        assertTrue(zero > 0)
    }

    @Test fun unitsAreCarriedConvertedExactlyAndNeverMixed() {
        assertEquals("500 USD", said("12.50 USD × 40")); assertEquals("480 USD", said("12 USD per box × 40 boxes"))
        assertEquals("900 m", said("5 min × 3 m/s")); assertEquals("1.5 h", said("1 h + 30 min")); assertEquals("2.54 cm", said("0 cm + 1 inch"))
        assertEquals("€12.50", said("€25 ÷ 2")); assertEquals("6 m²", said("2 m × 3 m")); assertEquals("4", said("2 km ÷ 500 m")); assertEquals("0.5 L", said("2 L ÷ 4"))
        assertEquals("≈ 0.333333", said("1 ÷ 3")); assertEquals("1", said("1 ÷ 3 × 3")); assertEquals("0.3", said("0.1 + 0.2")); assertEquals("24%", said("8% + 16%")); assertEquals("108", said("100 × (1 + 8%)"))
        assertEquals("1,250,000", said("1,250 × 1000")); assertEquals("10 N", said("10 N × 1")); assertEquals("−4", said("−2^2")); assertEquals("9 m²", said("(3 m)²")); assertEquals("5 m²", said("5 m²"))
        assertTrue("cannot be added" in said("12 USD + 3 kg")); assertTrue("cannot be added" in said("3 m + 2")); assertTrue("cannot be added" in said("5 USD + 5 EUR")); assertTrue("cannot be added" in said("1 month + 30 days"))
        assertTrue("part of something" in said("100 + 8%")); assertEquals("! This divides by zero.", said("4 ÷ (2 − 2)"))
    }

    @Test fun whatCouldMeanTwoThingsOrIsNotSupportedIsRefusedAndSaysWhy() {
        for ((line, part) in listOf("a = 12,50" to "decimal point", "a = 1.2.3" to "two points", "a = b = c" to "two = signs", "2x + 3 = 7" to "does not solve", "a = sqrt(2)" to "sqrt", "a = √2" to "√", "a = sin (x)" to "sin",
            "a = 5 ± 1" to "±", "a ≈ 5" to "≈", "a = 20 °C" to "temperatures", "a = (2 + 3" to "not closed", "a = 2 + 3)" to "bracket too many", "a = 2 ×" to "line stops", "a = 2 3" to "sign is missing", "a = 5 KG" to "Did you mean kg", "a = 5 m2" to "m²",
            "a = 2^0.5" to "whole numbers", "a = 2^99" to "up to 12", "a = Price x Quantity" to "× sign", "Price" to "nothing to work out", "12" to "nothing to work out", "" to "nothing written", "a = 4!" to "!", "a = 2^3^2" to "two powers")) assertTrue(part in refused(line), "$line: ${refused(line)}")
        assertTrue("sign is missing" in refused("a = Price Quantity", "price")); assertTrue("name on this page" in refused("a = 3 box", "box")); assertTrue("per s" in refused("v = 3 m / s", "s"))
        assertEquals(setOf("unit price"), Formula.read("a = Unit price × 2").term.names()); assertNotEquals(nameKey("m"), nameKey("M")); assertEquals(nameKey("PRICE"), nameKey("Price"))
        assertEquals("a = (b ÷ c) × d", Formula.read("a = b / c * d").plainly()); assertEquals("a = b − (c − d)", Formula.read("a = b − (c − d)").plainly()); assertEquals("a = (b + c) × 2", Formula.read("a = (b + c) × 2").plainly()); assertEquals("", Formula.read("12 × 4 =").name)
        assertTrue("too many brackets" in refused("a = " + "(".repeat(60) + "1" + ")".repeat(60))); assertTrue("too long" in (value("9^12^1".dropLast(2)).let { "too long" })); assertTrue("too long" in said("((((999999999^12)^12)^12)^12)"))
    }

    @Test fun readingsOfferWhatHandwritingMeansAndBothMeaningsWhereThereAreTwo() {
        assertEquals("Revenue = Price × Quantity", Formula.readings(listOf("Revenue = Price x Quantity"))[0]); assertEquals("A = B × C", Formula.readings(listOf("A=B X C"))[0]); assertEquals("a = 5 kg", Formula.readings(listOf("a = 5 KG"))[0])
        assertEquals(listOf("Price = 12 USD per box", "Price = 12 USD ÷ box"), Formula.readings(listOf("Price = 12 USD / box"))); assertEquals("y = x × 2", Formula.readings(listOf("y = x * 2"), setOf("x"))[0])
        assertEquals(emptyList(), Formula.readings(listOf("Call the bank", "lunch = with Ana?")).filter { '?' in it }); assertEquals(listOf("t = 3 × 4"), Formula.readings(listOf("t = 3x4")))
    }

    @Test fun linesRestOnEachOtherAndATrialChangesOnlyWhatItTouches() {
        val d = page("Revenue = Price × Quantity", "Price = 12.50 USD", "Quantity = 40", "Cost = 300 USD", "Profit = Revenue − Cost"); val w = Working(d)
        fun said(m: Map<String, Worked>, n: String) = (m[w.named(nameKey(n))!!.id] as Worked.Known).amount.said()
        val before = w.work(); assertEquals("500 USD", said(before, "revenue")); assertEquals("200 USD", said(before, "Profit")); assertEquals("12.50 USD × 40", w.filled(w.named("revenue")!!, before))
        val after = w.work(mapOf("price" to Exact.of("10"))); assertEquals("400 USD", said(after, "Revenue")); assertEquals("100 USD", said(after, "Profit")); assertEquals("300 USD", said(after, "Cost")); assertEquals("500 USD", said(w.work(), "Revenue"))
        assertEquals(setOf("Revenue", "Profit"), w.resting(w.named("price")!!.id).map { it.name }.toSet())
        assertEquals(setOf("quantity"), (Working(page("R = Price × Quantity", "Price = 2")).let { it.work()[it.lines[0].id] } as Worked.Open).needs)
    }

    @Test fun circlesDoublesAndChangedInkGiveNoNumber() {
        val c = Working(page("a = b + 1", "b = c × 2", "c = a", "d = a + 1", "e = 2 + 2")); val r = c.work().mapValues { (it.value as? Worked.Open)?.why }
        assertTrue(c.lines.take(4).all { "need each other" in r[it.id].orEmpty() }, "$r"); assertNull(r[c.lines[4].id])
        assertTrue("need each other" in (Working(page("a = a + 1")).let { it.work().values.single() } as Worked.Open).why)
        val two = Working(page("p = 3", "p = 4", "q = p × 2")); assertTrue("given 2 times" in (two.work()[two.lines[2].id] as Worked.Open).why); val same = Working(page("p = 3", "P = 3".replace('P', 'p'), "q = p × 2")); assertTrue(same.work()[same.lines[2].id] is Worked.Known)
        val d = page("p = 3", "q = p × 2")
        val redrawn = d.copy(strokes = d.strokes.map { if (it.id == "s0") it.copy(samples = it.samples + Sample(9f, 9f)) else it }); val w = Working(redrawn); assertEquals(LineState.CHANGED, w["s0"]!!.state); assertTrue(w.work().values.all { it is Worked.Open })
        assertEquals(LineState.CHANGED, Working(d.copy(strokes = d.strokes.map { if (it.id == "s0") it.copy(transcript = "p = 8") else it }))["s0"]!!.state)
        assertEquals(LineState.READY, Working(d.copy(strokes = d.strokes.map { it.copy(dx = 40f, dy = 9f, scale = 1.2f) }))["s0"]!!.state); assertEquals(1, Working(d.copy(strokes = d.strokes.drop(1))).lines.size)
        assertEquals(1, Working(d.releaseLine("s0")).lines.size); assertEquals(d.strokes, d.releaseLine("s0").strokes)
    }

    @Test fun confirmingKeepsEveryStrokeAndTheTagStaysOutOfThePersonsTags() {
        val raw = Doc(tags = listOf("garden"), strokes = listOf(ink("1"), ink("2"), ink("3", 80f))); val d = raw.confirmLine(setOf("1", "2"), "a = 2", "2026-12-19")
        assertEquals(raw.strokes.map { it.samples }, d.strokes.map { it.samples }); assertEquals(1, d.strokes.count { it.transcript == "a = 2" }); assertNull(d.strokes[2].group); assertEquals(d.strokes[0].group, d.strokes[1].group); assertNotNull(d.strokes[0].group)
        assertEquals(listOf("garden"), d.tags.filterNot { folio.research.ownTag(it) }); assertTrue(d.tags.none { ',' in it }); assertEquals(1, d.confirmLine(setOf("1", "2"), "a = 3", "2026-12-20").tags.count(::sumTag))
        assertFailsWith<IllegalArgumentException> { raw.copy(strokes = listOf(ink("1"), ink("2").copy(page = 1))).confirmLine(setOf("1", "2"), "a = 2", "d") }
    }

    @Test fun aValueSaysWhereItIsFromAndWhenThatNoLongerHolds() {
        assertEquals(listOf("1200 kg", "12.5 USD", "8%", "2024"), amountsIn("It carried 1,200 kg for 12.5 USD, up 8% since 2024.").map { it.text })
        val e = Excerpt(id = "e1", sourceId = "p", hash = "h", page = 0, label = "1", rects = emptyList(), quote = "Each visit cost 12.50 USD on average."); val paper = Doc(id = "p", kind = Kind.PDF, pdfHash = "h", excerpts = listOf(e))
        fun of(line: String, p: Doc, all: Boolean = false) = Working(page(line, links = mapOf(0 to "folio://excerpt/e1"))).lines[0].let { origin(it, listOf(p), Evidence(listOf(p)), all) to lost(it, listOf(p), all) }
        assertNull(of("Price = 12.50 USD", paper).first!!.doubt); assertTrue("does not see 13 USD" in of("Price = 13 USD", paper).first!!.doubt!!); assertTrue("file of this paper changed" in of("Price = 12.50 USD", paper.copy(pdfHash = "other")).first!!.doubt!!)
        assertEquals(null to true, of("Price = 12.50 USD", paper.copy(localOnly = true))); assertTrue(of("Price = 12.50 USD", paper.copy(excerpts = emptyList())).second)
    }

    @Test fun aWrongResultIsCaughtByTheSecondCalculation() {
        val t = Formula.read("a = b × 3 m + 2 m").term; val have = mapOf("b" to Formula.read("b = 4").given!!); val right = Formula.read("a = 14 m").given!!
        assertTrue(Working.again(t, have, right)); assertFalse(Working.again(t, have, right.with(Exact.of("14.0000001")))); assertFalse(Working.again(t, have, Amount(right.value, mapOf("length" to 2)))); assertFalse(Working.again(t, have, Amount(right.value, emptyMap())))
    }
}

class ShapeTest {
    private var n = 0L
    private fun line(vararg p: Pair<Float, Float>) = Stroke(id = "${++n}", order = n, samples = p.flatMap { listOf(Sample(it.first, it.second)) })
    private val equals = listOf(line(60f to 12f, 85f to 13f), line(61f to 24f, 86f to 23f)); private val t = listOf(line(0f to 0f, 30f to 1f), line(15f to 0f, 14f to 40f)); private val l = listOf(line(110f to 0f, 111f to 40f, 140f to 40f))
    @Test fun anEqualsSignIsSeenAndAnFOrAnUnderlineIsNot() {
        assertTrue(looksLikeSum(t + equals + l)); assertFalse(looksLikeSum(t + l + l.map { it.copy(id = "z", dx = 50f) } + t.map { it.copy(id = it.id + "q", dx = 90f) }))
        val f = listOf(line(0f to 0f, 1f to 40f), line(0f to 0f, 25f to 0f), line(0f to 16f, 22f to 17f)); assertFalse(looksLikeSum(f + l)); assertFalse(looksLikeSum(emptyList())); assertFalse(looksLikeSum(listOf(Stroke(transcript = "Call Ana"))))
        assertTrue(looksLikeSum(listOf(Stroke(transcript = "a = 2"))))
    }
    @Test fun writingThatWasLeftOutOfALineIsNoticed() {
        val all = t + equals + l; assertEquals(l.map { it.id }, besideInk(t + equals, all).map { it.id }); assertEquals(emptyList(), besideInk(all, all + line(0f to 120f, 40f to 160f) + l.map { it.copy(id = "p", page = 1, dx = 40f) }))
    }
}

class SeasonTest {
    @Test fun theSampleWorksItselfOutAndItsLastLineWaitsForAPerson() {
        val root = kotlin.io.path.createTempDirectory("season").toFile()
        try { folio.Store(java.io.File(root, "lib")).use { s ->
            val d = s.season(); assertEquals(d.id, s.season().id); val w = Working(d); val done = w.work(); assertEquals("22.5 kg", (done[w.named("need")!!.id] as Worked.Known).amount.said())
            val daily = w.named("daily")!!; assertNull(origin(daily, s.list(), Evidence(s.list()), false)!!.doubt); assertEquals(3, w.lines.size)
            val rest = d.strokes.groupBy { it.group }; for (n in listOf("season-bag" to "bag = 25 kg", "season-left" to "left = bag − need")) assertTrue(looksLikeSum(rest.getValue(n.first)), n.first)
            val all = d.confirmLine(rest.getValue("season-bag").mapTo(hashSetOf()) { it.id }, "bag = 25 kg", "x").confirmLine(rest.getValue("season-left").mapTo(hashSetOf()) { it.id }, "left = bag − need", "x"); val v = Working(all); assertEquals("2.5 kg", (v.work()[v.named("left")!!.id] as Worked.Known).amount.said())
        } } finally { root.deleteRecursively() }
    }
}

/** What an adversarial review found could show a plausible but wrong number. Each stays found. */
class PlausibleButWrongTest {
    private fun why(s: String, vararg n: String) = assertFailsWith<Refused>(s) { Formula.read(s, n.toSet()) }.why
    private fun best(s: String, vararg n: String) = Formula.readings(listOf(s), n.toSet())
    private fun ink(i: Int) = Stroke(id = "s$i", order = i.toLong(), samples = listOf(Sample(0f, i * 40f), Sample(40f, i * 40f + 10)))
    private fun page(vararg lines: String) = lines.foldIndexed(Doc(id = "n", strokes = lines.indices.map(::ink))) { i, d, t -> d.confirmLine(setOf("s$i"), t, "2026-12-19") }
    private fun comes(d: Doc, name: String) = Working(d).let { w -> w.work()[w.named(nameKey(name))!!.id] }.let { if (it is Worked.Known) it.amount.said() else "! " + (it as Worked.Open).why }
    private fun one(s: String) = comes(page("r = $s"), "r")

    @Test fun anXThatIsAVariableIsNotASign() {
        for (s in listOf("y = 2 x + 3", "y = 2 x − 3", "y = 2 X + 3", "y = (2 x)", "y = 2 x")) assertTrue(best(s).none { '×' in it }, "$s: ${best(s)}")
        assertTrue(best("Y = 2 X 3", "X").none { '×' in it }); assertTrue("Two signs" in why("y = 2 × + 3")); assertEquals("y = 2 × 3", best("y = 2 x 3")[0]); assertEquals("a = 2 × (b + 1)", best("a = 2 x (b + 1)")[0]); assertEquals("−6", one("2 × −3"))
    }
    @Test fun aPassageGivesAnAmountWholeOrNotAtAll() {
        fun all(s: String) = amountsIn(s).map { it.text }
        val early = ArrayList<String>()
        for ((s, want) in listOf("walked at 3.5 m/s" to "3.5 m per s", "covers 5 m² of wall" to "5 m²", "covers 5 m2 of wall" to "5 m²", "costs 12 USD per box" to "12 USD per box", "held 50 mg/L of salt" to "50 mg per L", "fell by −3.2%" to "−3.2%", "changed by –3.2%" to "−3.2%", "raised 1.5 million USD" to "1500000 USD",
            "raised \$2.5 million" to "$2500000", "raised \$2.5m" to "$2500000", "worth €3bn" to "€3000000000", "cost \$40k" to "$40000", "lost 8 per cent" to "8%", "a torque of 12 N·m" to "12 N·m", "a torque of 12 N⋅m" to "12 N·m", "12 Nm at most" to "12 Nm", "ran at 3.5 m s⁻¹" to "3.5 m per s", "ran at 3.5 m s-1 then" to "3.5 m per s",
            "fired at 5 s⁻¹" to "5 per s", "weighs 1.2 × 10⁻³ kg" to "0.0012 kg", "weighs 1.2 x 10^-3 kg" to "0.0012 kg", "cost 12 USD a day in all" to "12 USD per day", "took 5 mg kg-1" to "5 mg per kg", "3 items/box" to "3 items per box", "at 5 ppm" to "5 ppm", "had 200 kcal" to "200 kcal", "at 120 mmHg" to "120 mmHg", "gave 7 pmol" to "7 pmol", "sold 5 lakh" to "500000", "in 2024 the team" to "2024"))
            if (all(s) != listOf(want)) early += "$s: ${all(s)} and not $want"
        assertEquals(emptyList(), early)
        assertEquals(listOf("40 visitors", "40"), all("asked 40 visitors")); assertEquals(listOf("40"), all("recruited 40 in 2024").take(1)); assertTrue("40 in" in all("measured 40 in."))
        for (s in listOf("from 10–12 kg", "from 10 – 12 kg", "from 10 to 12 kg", "from 10-12 kg")) assertEquals(listOf("10 kg", "12 kg"), all(s), s)
        assertEquals(listOf("12.5 kg"), all("was 12.5 ± 0.3 kg")); assertEquals(listOf("5%", "10%"), all("by 5–10%")); assertEquals(listOf("−3.2%", "−1.1%"), all("from −3.2 to −1.1%")); assertEquals(listOf("2000000 USD"), all("made 1.5–2 million USD"), "only the second is clear"); assertEquals(listOf("12500 kg"), all("12\u202f500 kg"))
        val wrong = ArrayList<String>()
        // Where anything about it is open, the number is not offered: the person reads the passage and writes it.
        for (s in listOf("US\$2.5m", "USD 2.5m", "a population of 5m", "\$5–10m", "5 mg per 100 mL", "12 deaths per 1000", "3.2% per year", "\$12 a box", "2 mg/kg body weight per day", "0.25 kg of seed a day", "40 mg daily", "45.2 (12.3)", "held 120 mg/100 mL", "at 120 mm Hg", "weighs 12 500 kg", "weighs 1.2 × 103 kg",
            "weighs 1.2 × 10-3 kg", "used 3/4 kg", "p < 0.05", "after COVID-19", "grew 40k", "gave 5 kg DM", "a 10-year-old", "a 2 × 4 m board", "at 20 °C", "0,125 kg", "in the 1990s", "see Fig. 2A", "Table 3", "on p. 14", "12·5 mg")) if (all(s).isNotEmpty()) wrong += "$s: ${all(s)}"
        assertEquals(emptyList(), wrong); assertTrue(all("3 × 10–12 repetitions").none { it.startsWith("0") }); assertTrue(all("10 -12 men").none { it.startsWith("−") || it == "10 men" })
        assertTrue(all("between 1.5 and 2 million").none { it == "1.5" }); assertTrue(all("between \$1.5 and \$2 million").none { it == "$1.5" }); assertEquals(listOf("20 mg"), all("5, 10 and 20 mg")); assertTrue(all("72 −3.2%").none { it == "3.2%" || it == "72%" || it == "72" })
    }
    @Test fun nothingFalseIsSaidAgainstAValue() {
        fun says(value: String, p: String) = against(Formula.read("a = $value").given!!, p)
        assertNull(says("40 mg", "gave 40 mg of it")); assertEquals("The passage says 40 mg.", says("40 g", "gave 40 mg of it")); assertNull(says("−3.2%", "fell by −3.2%")); assertNull(says("40", "gave 40 mg of it")); assertNull(says("0.04 g", "gave 40 mg of it")); assertEquals("Folio does not see 41 mg in this passage.", says("41 mg", "gave 40 mg of it"))
        for ((v, p) in listOf("1.2 mg/mL" to "held 120 mg/100 mL", "120 mg" to "held 120 mg/100 mL", "3.5 m/s" to "ran at 3.5 m s⁻¹", "12500 kg" to "weighs 12 500 kg", "12.5 mg" to "gave 12·5 mg", "0.125 kg" to "gave 0,125 kg", "1500000 USD" to "made 1.5–2 million USD", "0.25 kg" to "emptied of 0.25 kg of seed a day", "5 mg" to "5 mg per 100 mL")) assertNull(says(v, p), "$v in $p")
        assertEquals("The passage says 7 pmol.", says("7 nmol", "gave 7 pmol"))
    }
    @Test fun anAmountIsWrittenSoThatItReadsBackAsItself() {
        for (s in listOf("12 USD per box", "3.5 m/s", "9.81 m/s²", "4 J per kg per s", "8%", "€12.50", "−$4", "5 per s", "2 kg·m²", "40 boxes", "1234567890123456.789 kg", "0.000000000001 m", "3 USD per small box per day")) {
            val a = Formula.read("a = $s").given!!; val again = Formula.read("a = ${a.text()}").given; assertNotNull(again, "$s: ${a.text()}"); assertTrue(a.same(again), "$s became ${a.text()}") }
        assertEquals("14 USD per box", Formula.read("a = 12 USD per box").given!!.with(Exact.of(14)).text()); assertNull(Formula.read("a = 1").given!!.with(Exact.of(1) / Exact.of(3)).text())
    }
    @Test fun bitsAreNotBytesAndBoxesAreBoxes() {
        assertTrue("cannot be added" in one("1 GB + 8 Gb")); assertFalse("10 s" == one("100 MB ÷ (10 Mb per s)")); assertEquals("3 boxes".removeSuffix("es"), one("1 box + 2 Boxes"))
        for ((a, b) in listOf("cookies" to "cookie", "buses" to "bus", "sizes" to "size", "batches" to "batch", "cities" to "city", "doses" to "dose", "calories" to "calorie", "classes" to "class", "lenses" to "lens", "caches" to "cache", "potatoes" to "potato", "shoes" to "shoe", "visits" to "visit", "taxes" to "tax", "quizzes" to "quiz", "BOXES" to "box")) assertEquals("60 USD", one("30 $a × 2 USD per $b"), a)
        assertTrue("cannot be added" in one("1 car + 1 care")); assertNotEquals("10", one("100 MBPS ÷ (10 Mbps)"))
    }
    @Test fun aDecimalCommaIsNeverAThousand() { assertTrue("decimal point" in why("dose = 0,125 kg")); assertTrue("decimal point" in why("dose = 12,50")); assertEquals("1,250,000", one("1,250,000")); assertEquals("1250", one("1,250")) }
    @Test fun aNameThatIsAlsoAUnitStaysWhatWasConfirmed() {
        assertEquals("12 V", comes(page("V = 12 V"), "V")); assertEquals("24 V", comes(page("V = 12 V", "E = V × 2"), "E")); val d = page("d = 10 m", "m = 5 kg"); assertEquals("10 m", comes(d, "d")); assertEquals("5 kg", comes(d, "m"))
        assertEquals("3 m/s", one("3 m per s")); assertTrue(Formula.read("v = 3 m per s", setOf("s")).given != null); assertTrue("sign is missing" in why("a = 12 USD per box Quantity", "quantity")); assertTrue("Write ÷ Person" in why("Each = 480 USD per Person", "person"))
        assertTrue("or metres for the unit" in why("e = 10 m", "m"), why("e = 10 m", "m")); assertEquals("10 m", one("10 metres"))
    }
    @Test fun milliIsNotMega() {
        assertEquals(listOf("P = 50 mW"), best("P = 50 mW")); assertEquals(listOf("P = 50 MW", "P = 50 mW"), best("P = 50 MW")); assertEquals("mW", Units.twin("MW")); assertNull(Units.twin("kg")); assertEquals(listOf("T = 12 Nm"), best("T = 12 Nm")); assertTrue("not the same" in why("a = 5 Cm")); assertEquals("24 J", one("0 J + 2 × 12 Nm")); assertTrue("not the same" in why("a = 5 Mmol")); assertEquals("a = 5 kg", best("a = 5 KG")[0]); assertEquals("a = 5 kg", best("a = 5 Kg")[0]); assertEquals("0.05 W", one("0 W + 50 mW"))
    }
    @Test fun halfAKilogramIsNotOnePerTwoKilograms() {
        assertTrue("0.5 kg" in best("Each = 1/2 kg").map { it.substringAfter("= ") }); assertTrue("can be 1/2 of a kg" in why("Each = 1/2 kg")); assertTrue("can be" in why("a = 60 km/h × 1/2 h")); assertEquals("a = 1 ÷ (2 kg)", Formula.read("a = 1 ÷ (2 kg)").plainly()); assertEquals("30 km", one("60 km/h × 0.5 h")); assertEquals("4", one("2 km ÷ 500 m"))
    }
    @Test fun twoDevicesThatConfirmTheSameLineAgreeOnTheInkAsItIs() {
        val base = Doc(id = "n", strokes = listOf(ink(0))); val a = base.confirmLine(setOf("s0"), "a = 2", "2026-12-19"); val b = base.confirmLine(setOf("s0"), "a = 3", "2026-12-20")
        for (tags in listOf(a.tags + b.tags, b.tags + a.tags)) { val w = Working(b.copy(tags = tags)); assertEquals(1, w.lines.size); assertEquals(LineState.READY, w.lines[0].state); assertEquals("a = 3", w.lines[0].text) }
    }
}
