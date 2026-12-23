package folio.compute

import java.math.BigDecimal

/**
 * Numbers as people write them: 4000, 1,250.75 and 12,50,000. A number with no single reading is refused, never guessed: “12,50” is twelve and a half
 * to one reader and a slip to another, and in a price “1.200” is one euro twenty or twelve hundred.
 */
object Figures {
    /** A digit of any script (१५), and a space of any kind. Written out, because \d and \s mean less on a computer than on a tablet, a phone or an iPad. */
    const val DIGIT = "\\p{Nd}"; const val SPACE = "[\\t-\\r\\u0085\\p{Z}]"
    /** All of a written number, with every point and comma inside it. */
    const val TOKEN = "$DIGIT+(?:[.,]$DIGIT+)*"
    private val certain = Regex("$DIGIT+(?:\\.$DIGIT+)?|[1-9]\\d{0,2}(?:,\\d{3})+(?:\\.\\d+)?|[1-9]\\d?(?:,\\d{2})+,\\d{3}(?:\\.\\d+)?")
    private val points = Regex("[1-9]\\d{0,2}\\.\\d{3}")
    private val commas = Regex("$DIGIT+,$DIGIT{1,2}|$DIGIT{1,3}(?:\\.$DIGIT{3})+,$DIGIT+")
    /** [t] as a number, or null where it cannot be told; [price] when it is an amount or a count to be worked with, where three places after a point may be thousands. */
    fun read(t: String, price: Boolean = false): BigDecimal? = if (!certain.matches(t) || price && points.matches(t)) null else t.replace(",", "").toBigDecimal()
    /** Whether [t] is one number that people read in two ways, rather than a list or a version. */
    fun twoWays(t: String, price: Boolean = false) = commas.matches(t) || price && points.matches(t)
}
