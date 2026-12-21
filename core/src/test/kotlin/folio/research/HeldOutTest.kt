package folio.research

import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.*

/**
 * Passages and sentences written by someone who had not seen the reader. What matters first is that nothing false is called
 * shown or ruled out; then how often Folio says it cannot tell. The scores go to build/held-out-*.txt. Set FOLIO_HELD to try another set.
 * A set counts as unseen only the first time it is scored; that score is recorded with the release.
 */
class HeldOutTest {
    private val sets: Map<String, JsonObject> = (listOf("own", "set-1", "set-2", "set-3").mapNotNull { n -> javaClass.getResource("/counts/$n.json")?.readText()?.let { n to it } } +
        listOfNotNull(System.getenv("FOLIO_HELD")?.let { File(it).nameWithoutExtension to File(it).readText() })).associate { (n, t) -> n to Json.parseToJsonElement(t).jsonObject }
    private fun JsonObject.s(k: String) = get(k)?.takeIf { it !is JsonNull }?.jsonPrimitive?.content.orEmpty()
    private fun JsonObject.n(k: String) = getValue(k).jsonPrimitive.long
    private fun JsonObject.given() = getValue("given").jsonObject.let { g -> Paired(g.s("people"), g.n("total"), g.s("outcome").removePrefix("were "), g.state(), g.s("first"), g.n("before"), g.s("second"), g.n("after"), Condition.entries.toSet()) }
    /** The sets mark “held a licence” as a state. The form would not: only “were …” is one there. */
    private fun JsonObject.state() = s("state") == "true" && s("outcome").removePrefix("were ").let { ' ' !in it || it.substringBefore(' ') in setOf("on", "in", "at", "under") }
    private fun quantity(w: String) = Quantity.entries.first { it.name.equals(w, true) }

    @Test fun nothingFalseIsCalledShown() { val decided = sets.flatMap { (n, set) -> score(n, set) }; assertTrue(decided.isEmpty(), "a sentence was decided wrongly:\n" + decided.joinToString("\n")) }

    private fun score(name: String, set: JsonObject): List<String> {
        val out = StringBuilder(); fun say(t: String) { out.appendLine(t) }
        val passages = set.getValue("passages").jsonArray.map { it.jsonObject }; var found = 0; var silent = 0; val wrong = mutableListOf<String>(); var against = 0; var missed = 0
        for (p in passages) {
            val got = pairedCounts(p.s("text")); val want = p["expect"] as? JsonObject
            val same = want != null && got.any { it.paired.total == want.n("total") && it.paired.before == want.n("before") && it.paired.after == want.n("after") }
            if (want == null) { if (got.isEmpty()) silent++ else wrong += "${p.s("id")}: offered ${got.first().paired.let { "${it.before}, ${it.after} of ${it.total} ${it.what}" }}" }
            else if (same) found++ else if (got.isNotEmpty()) wrong += "${p.s("id")}: offered ${got.first().paired.let { "${it.before}, ${it.after} of ${it.total} ${it.what}" }}" else say("  not found ${p.s("id")}: ${p.s("text").replace("\n", " / ").take(170)}")
            // A warning matters more than support: what speaks against a comparison has to be seen.
            if (same) for ((c, k) in listOf(Condition.MATCHED to "matched", Condition.COMPLETE to "complete", Condition.MEANING to "meaning")) if (p.s(k) == "against") { if (c in got.first().warns) against++ else { missed++; say("  no warning ${p.s("id")} $k") } }
        }
        val usable = passages.count { it["expect"] is JsonObject }
        say("passages: $found of $usable usable pairs found, $silent of ${passages.size - usable} unusable left alone, ${wrong.size} wrong offers, warnings seen $against, missed $missed"); wrong.forEach { say("  wrong offer $it") }

        val claims = set.getValue("claims").jsonArray.map { it.jsonObject }; var right = 0; var unsure = 0; val false_ = mutableListOf<String>(); val other = mutableListOf<String>()
        for (c in claims) {
            val a = c.given(); val rows = (c["record"] as? JsonObject)?.let { listOf(Row(quantity(it.s("quantity")), it.n("count"))) }.orEmpty()
            val read = readClaim(c.s("sentence"), a); val truth = c.s("truth")
            val got = when (read) { is Said.Testable -> if (read.rest.isNotEmpty() && truth == "not testable") "other" else judge(read.claim, a.fit(rows)).standing.name.lowercase(); Said.Careful -> "careful"; Said.Unclear -> "unsure"; Said.Other -> "other" }
            when {
                got == truth || got == "other" && truth == "not testable" || got == "unsure" && truth == "not testable" -> right++
                got == "unsure" || got == "other" || got == "careful" -> { unsure++; say("  left open ${c.s("id")} ($truth, $got): ${c.s("sentence")}") }
                got == "required" || got == "contradicted" -> false_ += "${c.s("id")}: called $got, is $truth: ${c.s("sentence")}"
                else -> other += "${c.s("id")}: called $got, is $truth: ${c.s("sentence")}"
            }
        }
        say("claims: $right of ${claims.size} right, $unsure left open, ${false_.size} falsely decided, ${other.size} called possible"); (false_ + other).forEach { say("  $it") }

        val records = set.getValue("records").jsonArray.map { it.jsonObject }; var rows = 0; var alone = 0; val bad = mutableListOf<String>()
        for (r in records) {
            val a = r.given(); val got = rowsIn(r.s("text"), a).filter { it.row.total == null || it.row.total == a.total }; val want = r["expect"] as? JsonObject
            if (want == null) { if (got.isEmpty()) alone++ else bad += "${r.s("id")}: offered ${got.first().row.quantity} ${got.first().row.count}: ${r.s("text").take(140)}" }
            else if (got.any { it.row.quantity == quantity(want.s("quantity")) && it.row.count == want.n("count") }) rows++ else if (got.isNotEmpty()) bad += "${r.s("id")}: offered ${got.first().row.quantity} ${got.first().row.count}: ${r.s("text").take(140)}" else say("  not found ${r.s("id")}: ${r.s("text").take(140)}")
        }
        say("records: $rows of ${records.count { it["expect"] is JsonObject }} found, $alone left alone, ${bad.size} wrong offers"); bad.forEach { say("  $it") }
        File("build/held-out-$name.txt").apply { parentFile.mkdirs() }.writeText(out.toString())
        return false_
    }
}
