package folio.design

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TokensTest {
    private val grounds = listOf(Token.WORKSPACE, Token.PAPER, Token.RAISED, Token.INSET, Token.SELECTION)
    private data class Pair3(val what: String, val ratio: Double, val least: Double)

    /** Words need 4.5, large words and the edges of controls 3. Every state a surface can be in counts, not only its rest. */
    @Test fun everythingThatIsReadCanBeRead() {
        val all = ArrayList<Pair3>()
        for (dark in listOf(false, true)) { val t = if (dark) "dark" else "light"
            for (g in grounds) { val base = g.of(dark); val states = mapOf("rest" to base, "hover" to Tint.hover(base, dark), "press" to Tint.press(base, dark))
                for ((state, c) in states) {
                    for (w in listOf(Token.TEXT, Token.SECONDARY, Token.ACTION)) all += Pair3("$t ${w.name} on ${g.name} $state", Tint.contrast(w.of(dark), c), 4.5)
                    if (state == "rest") { for (w in listOf(Token.SUCCESS, Token.WARNING, Token.DANGER, Token.PLUM)) all += Pair3("$t ${w.name} on ${g.name}", Tint.contrast(w.of(dark), c), 4.5); for (w in listOf(Token.BOUNDARY, Token.FOCUS)) all += Pair3("$t ${w.name} on ${g.name}", Tint.contrast(w.of(dark), c), 3.0) }
                }
            }
            val fill = Token.ACTION.of(dark); all += Pair3("$t ON_ACTION on ACTION", Tint.contrast(Token.ON_ACTION.of(dark), fill), 4.5)
        }
        println(all.sortedBy { it.ratio / it.least }.take(6).joinToString("\n") { "${it.what}: ${"%.2f".format(it.ratio)} of ${it.least}" })
        val bad = all.filter { it.ratio < it.least }; assertTrue(bad.isEmpty(), bad.joinToString("\n") { "${it.what}: ${"%.2f".format(it.ratio)} of ${it.least}" })
    }
    @Test fun theTableIsTheOneThatWasAgreed() {
        fun hex(c: Int) = "#%06X".format(c and 0xffffff)
        assertEquals("#ECEBE7 #101216|#F9F8F4 #171B22|#FFFEFB #252B35|#F1F0EC #202630|#20232B #EDEFF3|#555E6D #AAB4C4|#244FA3 #A6C5FF|#FFFFFF #101D35|#E3EBFA #263955|#DBDCD9 #353D48|#787E86 #8A98AC|#1747A2 #B5D2FF|#176554 #83D9BD|#885311 #F1C178|#A43140 #FF9EAA|#704784 #D2B1EC", Token.entries.joinToString("|") { hex(it.of(false)) + " " + hex(it.of(true)) })
        assertEquals("#244EAF #202B3E #BE5347 #50866E #8A5DB7", Inks.presets.joinToString(" ", transform = ::hex))
    }
    @Test fun titlesOnClothCanBeRead() { for ((n, c) in Cloth.tones) assertTrue(Tint.contrast(Tint.onto(c), c) >= 4.5, "$n: ${Tint.contrast(Tint.onto(c), c)}") }
    @Test fun mixingIsWhatAScreenDoes() { assertEquals(0xff808080.toInt(), Tint.mix(0xff000000.toInt(), 0xffffffff.toInt(), .5)); assertEquals(21.0, Tint.contrast(0xff000000.toInt(), 0xffffffff.toInt()), 1e-9); assertEquals(1.0, Tint.contrast(0xff123456.toInt(), 0xff123456.toInt()), 1e-9) }
}
