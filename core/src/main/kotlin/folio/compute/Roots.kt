package folio.compute

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext

/** Square roots worked out here: Android has BigInteger.sqrt and BigDecimal.sqrt only from version 13, and Folio runs on version 10. */
internal object Roots {
    /** The largest whole number whose square is not above [n]. */
    fun floor(n: BigInteger): BigInteger {
        require(n.signum() >= 0) { "No square root of a number below 0" }
        if (n.signum() == 0) return n
        // Newton's method from above: each step is closer, until one is not.
        var x = BigInteger.ONE.shiftLeft((n.bitLength() + 1) / 2)
        while (true) { val y = (x + n / x).shiftRight(1); if (y >= x) return x; x = y }
    }
    /** The square root to [digits] figures, the rest cut off. */
    fun of(v: BigDecimal, digits: Int = 40): BigDecimal {
        if (v.signum() == 0) return BigDecimal.ZERO
        var shift = maxOf(0, 2 * digits + 2 - v.precision()); if ((v.scale() + shift) % 2 != 0) shift++
        return BigDecimal(floor(v.unscaledValue() * BigInteger.TEN.pow(shift)), (v.scale() + shift) / 2).round(MathContext(digits, java.math.RoundingMode.DOWN))
    }
}
