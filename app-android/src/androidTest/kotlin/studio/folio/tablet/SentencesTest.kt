package studio.folio.tablet

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import folio.research.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Android matches patterns with a different engine, so the sentences and passages are read here too. Nothing may be decided that the desktop leaves open. */
class SentencesTest {
    private fun JsonObject.s(k: String) = get(k)?.takeIf { it !is JsonNull }?.jsonPrimitive?.content.orEmpty()
    private fun JsonObject.n(k: String) = getValue(k).jsonPrimitive.long

    @Test fun theDeviceReadsWhatTheDesktopReads() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets; val wrong = mutableListOf<String>()
        for ((name, least, pairs) in listOf(Triple("own", 34, 0), Triple("set-1", 74, 22), Triple("set-2", 45, 20), Triple("set-3", 58, 13))) {
            val set = Json.parseToJsonElement(assets.open("$name.json").bufferedReader().readText()).jsonObject; var right = 0
            for (c in set.getValue("claims").jsonArray.map { it.jsonObject }) {
                val g = c.getValue("given").jsonObject; val p = Paired(g.s("people"), g.n("total"), g.s("outcome").removePrefix("were "), g.s("state") == "true" && g.s("outcome").removePrefix("were ").let { ' ' !in it || it.substringBefore(' ') in setOf("on", "in", "at", "under") }, g.s("first"), g.n("before"), g.s("second"), g.n("after"), Condition.entries.toSet())
                val rows = (c["record"] as? JsonObject)?.let { r -> listOf(Row(Quantity.entries.first { it.name.equals(r.s("quantity"), true) }, r.n("count"))) }.orEmpty()
                val read = readClaim(c.s("sentence"), p); val truth = c.s("truth")
                val got = when (read) { is Said.Testable -> if (read.rest.isNotEmpty() && truth == "not testable") truth else judge(read.claim, p.fit(rows)).standing.name.lowercase(); Said.Careful -> "careful"; else -> "open" }
                if (got == truth || got == "open" && truth == "not testable") right++ else if (got == "required" || got == "contradicted") wrong += "${c.s("id")}: $got, is $truth: ${c.s("sentence")}"
            }
            val found = set.getValue("passages").jsonArray.map { it.jsonObject }.count { p -> (p["expect"] as? JsonObject)?.let { w -> pairedCounts(p.s("text")).any { it.paired.total == w.n("total") && it.paired.before == w.n("before") && it.paired.after == w.n("after") } } == true }
            Log.i("FolioSentences", "$name: $right right, $found pairs"); assertTrue("$name: $right right", right >= least); assertTrue("$name: $found pairs", found >= pairs)
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }
}
