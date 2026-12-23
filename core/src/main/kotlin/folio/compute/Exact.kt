package folio.compute

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/** Something Folio does not work out, with the reason in the words the person will read. */
class Refused(val why: String) : Exception(why)

/** A number kept as a fraction, so nothing is rounded until it is written down. */
class Exact private constructor(val over: BigInteger, val under: BigInteger) : Comparable<Exact> {
    operator fun plus(b: Exact) = of(over * b.under + b.over * under, under * b.under)
    operator fun minus(b: Exact) = this + -b
    operator fun unaryMinus() = Exact(over.negate(), under)
    operator fun times(b: Exact) = of(over * b.over, under * b.under)
    operator fun div(b: Exact): Exact {
        if (b.isZero) throw Refused("This divides by zero.")
        return of(over * b.under, under * b.over)
    }
    fun power(n: Int): Exact = if (n >= 0) of(over.pow(n), under.pow(n)) else ONE / power(-n)
    val isZero get() = over.signum() == 0
    val sign get() = over.signum()
    override fun compareTo(other: Exact) = (over * other.under).compareTo(other.over * under)
    override fun equals(other: Any?) = other is Exact && over == other.over && under == other.under
    override fun hashCode() = over.hashCode() * 31 + under.hashCode()
    fun decimal(mc: MathContext): BigDecimal = BigDecimal(over).divide(BigDecimal(under), mc)

    /** The whole number if it can be written out in full, otherwise null. */
    fun whole(): BigDecimal? = runCatching { BigDecimal(over).divide(BigDecimal(under)) }.getOrNull()
        ?.let { if (it.signum() == 0) BigDecimal.ZERO else it.stripTrailingZeros() }?.takeIf { it.precision() <= 15 && it.scale() in -15..12 }

    /** As it is written on the page, and whether anything was rounded away to write it. */
    fun written(places: Int = 0): Pair<String, Boolean> {
        whole()?.let { v -> return group(if (v.scale() in 1 until places) v.setScale(places) else if (v.scale() < 0) v.setScale(0) else v) to true }
        val near = decimal(MathContext(6, RoundingMode.HALF_EVEN)); val size = near.precision() - near.scale()
        if (size > 15 || size < -5) return near.stripTrailingZeros().let { v -> "${v.unscaledValue().toBigDecimal().movePointLeft(v.precision() - 1).toPlainString()} × 10^${size - 1}" } to false
        return group(near.setScale(maxOf(0, near.scale())).let { if (it.scale() > 0) it.stripTrailingZeros().let { s -> if (s.scale() < 0) s.setScale(0) else s } else it }) to false
    }
    /** Exact: 0.25, and 1/3 where a decimal would have to be rounded. */
    override fun toString() = when { whole() != null -> written().first; under == BigInteger.ONE -> over.toString().replace('-', '−'); else -> "$over/$under".replace('-', '−') }

    companion object {
        /** Past this many digits a result says nothing to a person and only costs time. */
        private const val MOST_BITS = 2_000
        fun of(over: BigInteger, under: BigInteger = BigInteger.ONE): Exact {
            if (under.signum() == 0) throw Refused("This divides by zero.")
            val g = over.gcd(under).max(BigInteger.ONE).let { if (under.signum() < 0) it.negate() else it }
            val a = over / g; val b = under / g
            if (a.bitLength() > MOST_BITS || b.bitLength() > MOST_BITS) throw Refused("This number is too long for Folio to work with.")
            return Exact(a, b)
        }
        fun of(v: BigDecimal): Exact = if (v.scale() > 0) of(v.unscaledValue(), BigInteger.TEN.pow(v.scale())) else of(v.toBigIntegerExact())
        fun of(v: Long) = of(BigInteger.valueOf(v))
        fun of(s: String) = of(BigDecimal(s))
        val ZERO = of(0); val ONE = of(1)
        private fun group(v: BigDecimal): String {
            val s = v.abs().toPlainString(); val whole = s.substringBefore('.')
            val grouped = if (whole.length > 4) whole.reversed().chunked(3).joinToString(",").reversed() else whole
            return (if (v.signum() < 0) "−" else "") + grouped + (if ('.' in s) "." + s.substringAfter('.') else "")
        }
    }
}
