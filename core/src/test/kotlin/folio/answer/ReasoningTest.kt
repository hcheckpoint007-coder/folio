package folio.answer

import folio.compute.Refused
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.util.zip.ZipInputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What leaves as a file can be worked out again by a program that shares nothing with Folio, and holds nothing of the library. */
class ReasoningTest {
    private val sources = listOf(Source("E1", "After 24 hours, 40 participants recalled 72% of items with retrieval practice and 58% with rereading.", "Sample A 2026, p. 2", "doc-a", "head-a", "passage-a", 1), Source("E2", "secret-words-9", "Sample B 2026", "doc-b", "head-b"))
    private val text = "It helped after a day [E1], as [this](folio://doc/doc-a) says.\n\nCalc: 72% - 58% = 14 percentage points\n\nCalc: (3 kg + 500 g) / 2 = 1.75 kg\n\nCalc: 10 / 3 = 3.33\n\n```rates\nA: easy 9/10, hard 54/90\nB: easy 72/90, hard 5/10\n```\n\n```graph\ny = a x^2 - 1/3\na = 0.5\n```\n\n```attention\nsize: 4\nscores: 0, 2\n```\n\nCalc: 2 + 2 = 5\n\nAn unrelated part [E2]."
    private val a = Answer("answer-0007", "Does it help?", doc = "my-note", sources = sources, route = "Stand-in", from = listOf("other-note")).reading(text, true)
    private val day = LocalDate.of(2026, 12, 20)
    private fun made(ids: List<String> = a.shown.dropLast(1).map { it.id }, quotes: Set<String> = emptySet(), changed: Set<String> = emptySet()) = Reasoning.of(a, ids, { it.place }, { false }, quotes, changed, day)
    private val python = listOf("/usr/bin/python3", "/opt/homebrew/bin/python3").firstOrNull { File(it).canExecute() }
    private val program = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "tools/verify_reasoning.py") }.first { it.exists() }
    private fun verified(manifest: String): Pair<Int, String> { val room = createTempDirectory("reasoning").toFile(); File(room, "manifest.json").writeText(manifest); val p = ProcessBuilder(python!!, "-I", program.path, room.path).redirectErrorStream(true).start(); val out = p.inputStream.readBytes().decodeToString(); return p.waitFor() to out }

    @Test fun nothingOfTheLibraryGoesAlong() {
        val r = made(); for (t in listOf(r.manifest, r.markdown)) for (no in listOf("folio://", "doc-a", "head-a", "passage-a", "my-note", "other-note", "answer-0007", "secret-words-9", "After 24 hours")) assertFalse(no in t, "$no in $t"); assertTrue("[S1]" in r.markdown && "Sample A 2026, p. 2" in r.markdown && "words not included" in r.markdown)
        assertTrue("After 24 hours" in made(quotes = setOf("E1")).manifest); assertTrue(r.inventory.any { "not quoted" in it } && r.inventory.last().let { "1 other section" in it && "handwriting" in it }, r.inventory.toString())
        assertTrue("stays on this device" in assertFailsWith<Refused> { Reasoning.of(a, listOf("s1"), { it.place }, { it == "other-note" }) }.why); assertFailsWith<Refused> { Reasoning.of(a, listOf("none"), { it.place }, { false }) }
        val out = ByteArrayOutputStream(); r.write(out); val names = ZipInputStream(out.toByteArray().inputStream()).use { z -> generateSequence { z.nextEntry }.map { it.name }.toList() }; assertEquals(listOf("explanation.md", "manifest.json"), names); val again = ByteArrayOutputStream(); r.write(again); assertTrue(out.toByteArray().contentEquals(again.toByteArray()), "The same choice gives the same file")
    }
    @Test fun anotherProgramGetsTheSameNumbers() {
        assertTrue(python != null, "Python is needed to check with a program that is not Folio"); val m = made().manifest; val (code, said) = verified(m)
        assertEquals(1, code, said); assertTrue("72% - 58% = 14 percentage points" in said.substringBefore("Does not come out") && "1.75 kg" in said.substringBefore("Does not come out") && "3.33" in said.substringBefore("Does not come out")); assertTrue(Regex("Does not come out\\n  K\\d: 2 \\+ 2 = 5 .*\\(worked out: 4\\)\\n[^ ]").containsMatchIn(said), said); assertEquals(3, Regex("\\n  F\\d: ").findAll(said).count()); assertTrue("words of this source are not included" in said && "Not checked: whether the sources are genuine" in said)
        val good = a.shown.filter { it.words != "2 + 2 = 5" && "unrelated" !in it.words }.map { it.id }; val fine = made(good).manifest; assertEquals(0, verified(fine).first, verified(fine).second)
        // Tampered with, missing, stale or pointing nowhere: each is told.
        assertEquals(1, verified(fine.replace("\"18/25\"", "\"19/25\"")).first); assertEquals(1, verified(fine.replace("\"shown\": \"14\"", "\"shown\": \"15\"")).first); assertEquals(1, verified(fine.replaceFirst("\"a\": \"18/25\"", "\"a\": null")).first); assertTrue("which is not among the sources" in verified(fine.replaceFirst("\"alias\": \"S1\"", "\"alias\": \"S9\"")).second); assertTrue("used twice" in verified(fine.replaceFirst("\"alias\": \"K2\"", "\"alias\": \"K1\"")).second)
        assertTrue("stale: The source has changed" in verified(made(good, changed = setOf("E1")).manifest).second); assertEquals(1, verified(fine.replace("\"together\": \"63/100\"", "\"together\": \"77/100\"")).first); assertEquals(2, verified("{").first); assertEquals(1, verified("{\"folio_reasoning\": 2}").first)
    }
    /** What a review found: an empty list, a sentence that says another number, a made-up factor, and lists that could hang the program. */
    @Test fun theOtherProgramIsNotFooled() {
        val good = a.shown.filter { it.words != "2 + 2 = 5" && "unrelated" !in it.words }.map { it.id }; val fine = made(good).manifest; fun code(m: String) = verified(m).first
        assertEquals(1, code("{\"folio_reasoning\":1}")); assertEquals(1, code(fine.replaceFirst("\"claims\": [", "\"claims\": [], \"other\": ["))); assertEquals(1, code(fine.replace("72% - 58% = 14 percentage points", "72% - 58% = 99 percentage points").let { it.replace("\"text\": \"72% - 58% = 99", "\"text\": \"72% - 58% = 14") })); assertTrue("ends with another number" in verified(fine.replace("\"written\": \"72% - 58% = 14", "\"written\": \"72% - 58% = 99")).second)
        val half = fine.replaceFirst("\"shown\": \"14\"", "\"shown\": \"28\"").replaceFirst("\"factor\": \"1/100\"", "\"factor\": \"1/200\"").replace("\"written\": \"72% - 58% = 14", "\"written\": \"72% - 58% = 28"); assertTrue("does not know" in verified(half).second.substringAfter("Not checked here"), verified(half).second)
        val start = System.nanoTime(); for (bad in listOf("1e999999999", "1/0", "9".repeat(5000))) assertEquals(1, code(fine.replaceFirst("\"18/25\"", "\"$bad\"")), bad); val tower = (1..20).fold("\"9/1\"") { e, _ -> "{\"op\":\"pow\",\"a\":$e,\"n\":12}" }; assertEquals(1, code(fine.replaceFirst("\"18/25\"", tower))); assertTrue(code("[".repeat(100_000)) == 2); assertTrue(code("{\"folio_reasoning\":1,\"sources\":[],\"claims\":[{\"alias\":\"C1\",\"sources\":[],\"calculations\":[\"K1\"],\"figures\":[]}],\"calculations\":[{\"alias\":\"K1\",\"expression\":" + "{\"op\":\"neg\",\"a\":".repeat(20_000) + "\"1/1\"" + "}".repeat(20_000) + "}],\"figures\":[],\"left_out\":{}}") in 1..2); assertTrue(System.nanoTime() - start < 20_000_000_000)
        // Plain points are no percentage points, and come out as what they are.
        val plain = Answer("answer-0008", "Q", doc = "n").reading("Calc: 72 - 58 = 14 points", true); assertEquals(0, verified(Reasoning.of(plain, listOf("s1"), { it.place }, { false }).manifest).first, verified(Reasoning.of(plain, listOf("s1"), { it.place }, { false }).manifest).second)
    }
}
