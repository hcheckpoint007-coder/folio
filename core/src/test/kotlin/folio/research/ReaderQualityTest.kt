package folio.research

import kotlinx.serialization.json.*
import java.math.BigDecimal
import kotlin.test.*

/**
 * How well the local reader finds two compared percentages, on 80 invented passages written by someone who had not seen
 * it. The first 40 were used to improve it. The second 40 were scored once, unseen: 40 of 40 pairs, 30 names, 33 times,
 * 36 "who", 4 wrong offers. After that score the bugs it showed were fixed, so neither set is unseen any more. These
 * floors only stop it getting worse; they are not a measure of how it does on a paper it has never met.
 */
class ReaderQualityTest {
    private class Score { var expected = 0; var found = 0; var names = 0; var wrongNames = 0; var times = 0; var who = 0; var extra = 0 }
    private fun score(file: String): Score {
        fun n(s: String) = s.lowercase().replace(Regex("^(the|a|an) "), "").replace(Regex("\\s+"), " ").trim()
        val total = Score()
        for (c in Json.parseToJsonElement(javaClass.getResource("/reader/$file")!!.readText()).jsonObject["cases"]!!.jsonArray.map { it.jsonObject }) {
            val left = proposals(c["text"]!!.jsonPrimitive.content).toMutableList()
            for (w in c["expect"]!!.jsonArray.map { it.jsonObject }) {
                fun s(k: String) = w[k]!!.jsonPrimitive.content
                total.expected++
                val same = left.filter { it.finding.first.value.compareTo(BigDecimal(s("a"))) == 0 && it.finding.second.value.compareTo(BigDecimal(s("b"))) == 0 }
                val hit = same.firstOrNull { it.finding.window?.words.equals(s("time"), true) } ?: same.firstOrNull() ?: continue
                left.remove(hit); total.found++; val f = hit.finding
                if (n(f.first.label) == n(s("first")) && n(f.second.label) == n(s("second"))) total.names++
                else if (f.first.label.isNotBlank() && f.second.label.isNotBlank()) total.wrongNames++
                if (n(f.window?.words.orEmpty()) == n(s("time"))) total.times++
                if (n(f.sample) == n(s("who"))) total.who++
            }
            total.extra += left.size
        }
        return total
    }

    @Test fun theReaderKeepsWhatItCanDo() {
        for ((file, floor) in listOf("passages-1.json" to listOf(41, 41, 38, 41, 41), "passages-2.json" to listOf(40, 40, 35, 35, 38))) {
            val s = score(file); val got = listOf(s.expected, s.found, s.names, s.times, s.who)
            println("READER $file expected, found, names, times, who: $got; names given but different ${s.wrongNames}; wrongly offered ${s.extra}")
            assertTrue(got.zip(floor).all { (a, b) -> a >= b }, "$file $got is below $floor"); assertEquals(0, s.extra, "$file offers something that is not there")
        }
    }
}
