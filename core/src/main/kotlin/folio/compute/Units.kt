package folio.compute

/**
 * A unit, what it measures and how much of it. [scale] is exact. A word Folio does not know becomes a unit of the
 * person's own, which measures only itself: 40 boxes and 12 USD per box make USD, and boxes never turn into kilograms.
 */
data class Measure(val sign: String, val scale: Exact, val dims: Map<String, Int>, val own: Boolean = false)

object Units {
    private val known = LinkedHashMap<String, Measure>()
    private val words = HashMap<String, Measure>()
    private val inFull = HashMap<Measure, String>()
    private fun add(dims: Map<String, Int>, vararg rows: Pair<String, String>) {
        for ((names, scale) in rows) {
            val all = names.split('|'); val (a, b) = scale.split('/').let { it[0] to it.getOrElse(1) { "1" } }
            val m = Measure(all[0], Exact.of(a) / Exact.of(b), dims)
            // A sign is written one way only: Mg is not mg. A word may be written in any case.
            (all.firstOrNull { it.length > 3 && it.endsWith("s") } ?: all.last().takeIf { it.length > 3 })?.let { inFull[m] = it }
            for (n in all) if (n.length > 4 || n in SPELLED) words[n.lowercase()] = m else known[n] = m
        }
    }
    private val SPELLED = setOf("inch", "feet", "foot", "yard", "mile", "gram", "hour", "hours", "day", "days", "week", "volt", "watt", "mole", "hrs", "mins", "secs", "year")
    private val L = mapOf("length" to 1); private val M = mapOf("mass" to 1); private val T = mapOf("time" to 1)
    private val A = mapOf("current" to 1); private val N = mapOf("amount" to 1)
    private val FORCE = mapOf("mass" to 1, "length" to 1, "time" to -2); private val ENERGY = mapOf("mass" to 1, "length" to 2, "time" to -2)
    private val POWER = mapOf("mass" to 1, "length" to 2, "time" to -3)

    init {
        add(L, "m|metre|metres|meter|meters" to "1", "km|kilometre|kilometres|kilometer|kilometers" to "1000", "cm|centimetre|centimetres|centimeter|centimeters" to "0.01",
            "mm|millimetre|millimetres|millimeter|millimeters" to "0.001", "µm|μm|um" to "0.000001", "nm" to "0.000000001", "in|inch|inches" to "0.0254", "ft|foot|feet" to "0.3048", "yd|yard|yards" to "0.9144", "mi|mile|miles" to "1609.344")
        add(M, "kg|kilogram|kilograms" to "1", "g|gram|grams" to "0.001", "mg|milligram|milligrams" to "0.000001", "µg|μg|ug" to "0.000000001", "t|tonne|tonnes" to "1000", "lb|lbs|pound|pounds" to "0.45359237", "oz|ounce|ounces" to "0.028349523125")
        add(T, "s|sec|secs|second|seconds" to "1", "ms|millisecond|milliseconds" to "0.001", "min|mins|minute|minutes" to "60", "h|hr|hrs|hour|hours" to "3600", "day|days|d" to "86400", "week|weeks" to "604800")
        add(mapOf("length" to 3), "L|l|litre|litres|liter|liters" to "0.001", "mL|ml|millilitre|millilitres|milliliter|milliliters" to "0.000001", "µL|μL|uL" to "0.000000001")
        add(mapOf("time" to -1), "Hz|hertz" to "1", "kHz" to "1000", "MHz" to "1000000", "GHz" to "1000000000", "mHz" to "0.001")
        add(FORCE, "N|newton|newtons" to "1", "kN" to "1000", "mN" to "0.001", "MN" to "1000000")
        add(ENERGY, "J|joule|joules" to "1", "kJ" to "1000", "MJ" to "1000000", "mJ" to "0.001", "kWh" to "3600000", "Wh" to "3600", "Nm" to "1")
        add(mapOf("current" to 1, "time" to 1), "Ah" to "3600", "mAh" to "3.6")
        add(POWER, "W|watt|watts" to "1", "kW" to "1000", "MW" to "1000000", "GW" to "1000000000", "mW" to "0.001")
        add(mapOf("mass" to 1, "length" to -1, "time" to -2), "Pa|pascal|pascals" to "1", "kPa" to "1000", "hPa" to "100", "MPa" to "1000000", "mPa" to "0.001", "bar" to "100000")
        add(A, "A|ampere|amperes|amps" to "1", "mA" to "0.001", "µA|μA|uA" to "0.000001", "kA" to "1000")
        add(mapOf("mass" to 1, "length" to 2, "time" to -3, "current" to -1), "V|volt|volts" to "1", "mV" to "0.001", "kV" to "1000", "MV" to "1000000")
        add(mapOf("mass" to 1, "length" to 2, "time" to -3, "current" to -2), "Ω|ohm|ohms" to "1", "kΩ" to "1000", "mΩ" to "0.001", "MΩ" to "1000000")
        add(N, "mol|mole|moles" to "1", "mmol" to "0.001", "µmol|μmol|umol" to "0.000001", "nmol" to "0.000000001")
        // Months and years have no fixed number of days, so they never become days.
        add(mapOf("calendar" to 1), "month|months" to "1", "year|years" to "12")
        // One currency is never turned into another: that needs a rate, which is a value like any other.
        for (c in listOf("USD", "INR", "JPY", "CAD", "AUD", "CHF", "CNY", "SGD", "AED")) add(mapOf(c to 1), c to "1")
        add(mapOf("EUR" to 1), "EUR" to "1", "€" to "1"); add(mapOf("GBP" to 1), "GBP" to "1", "£" to "1"); add(mapOf("INR" to 1), "₹" to "1"); add(mapOf("$" to 1), "$" to "1"); add(mapOf("¥" to 1), "¥" to "1")
    }
    const val MONEY = "$€£¥₹"
    fun isMoney(m: Measure) = m.sign in MONEY || m.sign.length == 3 && m.sign.all { it in 'A'..'Z' } && !m.own
    private val TEMPERATURE = Regex("(?i)°.*|celsius|fahrenheit|kelvin")

    fun of(word: String): Measure? = known[word] ?: words[word.lowercase()]
    /** The unit as a whole word, for a page where its sign is also a name. */
    fun inFull(word: String): String? = of(word)?.let(inFull::get)
    /** The known units a word in capitals can stand for. A reader that knows only capitals cannot tell mW from MW, so both are named. */
    fun meant(word: String): List<String> = if (word.length < 2 || word.any { it.isLowerCase() }) emptyList() else known.keys.filter { it.equals(word, true) }.sortedBy { it != word }
    /** A known unit that differs from this one only in its capitals, and is something else. */
    fun twin(word: String): String? = known[word]?.let { m -> if (word.length < 2) null else known.keys.firstOrNull { it != word && it.equals(word, true) && known[it] != m } }

    /** A unit of the person's own. Refuses what looks like a known one written another way, because it would silently measure something else. */
    fun own(word: String): Measure {
        if (TEMPERATURE.matches(word)) throw Refused("Folio does not work with temperatures yet, because 0° is not nothing.")
        // Kg is kg. But a small and a capital m are a thousand million apart, so one is never offered for the other.
        known.keys.filter { it.equals(word, true) && it.length > 1 }.takeIf { it.isNotEmpty() }?.let { like ->
            val near = if (word.all { it.isUpperCase() } || word.all { it.isLowerCase() }) like else like.filter { word[0] == 'K' && it == "k" + word.drop(1) }
            throw Refused("“$word” is not a unit Folio knows. " + if (near.isEmpty()) "Folio knows ${like.joinToString(" and ")}, which ${if (like.size == 1) "is" else "are"} not the same." else "Did you mean ${near.joinToString(" or ")}?")
        }
        Regex("""^(\p{L}+)([23])$""").find(word)?.let { m -> if (of(m.groupValues[1]) != null) throw Refused("Write ${m.groupValues[1]}${if (m.groupValues[2] == "2") "²" else "³"} instead of $word.") }
        val one = single(word)
        // Boxes and boxes are one unit. MB and Mb are not.
        val key = if (one.length <= 2 || one.drop(1).any { it.isUpperCase() } && (one.any { it.isLowerCase() } || one.none { it in "AEIOUY" })) one else one.lowercase()
        return Measure(one, Exact.ONE, mapOf("own:$key" to 1), own = true)
    }
    /** “40 boxes” and “per box” are the same unit. The usual ways to make a plural, and the common words that go another way. */
    private fun single(w: String): String { val l = w.lowercase(); return when {
        l.length < 4 || !l.endsWith("s") || l.endsWith("ss") || l.endsWith("us") && l !in setOf("menus", "gnus") || l.endsWith("is") || l in setOf("lens", "atlas", "series", "species", "canvas", "gross", "news") -> w
        l.endsWith("ies") -> if (l.length == 4 || IE.any { l == it || l.endsWith(" $it") }) w.dropLast(1) else w.dropLast(3) + "y"
        l == "quizzes" -> w.dropLast(3)
        l.endsWith("xes") && l != "axes" || l.endsWith("sses") || l.endsWith("shes") || l.endsWith("zzes") || l in setOf("buses", "gases", "viruses", "lenses", "biases", "atlases", "choruses", "campuses", "bonuses", "censuses", "statuses", "canvases") -> w.dropLast(2)
        l.endsWith("ches") && l !in setOf("caches", "aches", "headaches", "niches", "avalanches") -> w.dropLast(2)
        l.endsWith("oes") && l !in setOf("shoes", "toes", "hoes", "canoes") -> w.dropLast(2)
        else -> w.dropLast(1)
    } }
    private val IE = setOf("cookies", "movies", "calories", "kilocalories", "rookies", "smoothies", "zombies", "selfies", "brownies", "hoodies", "ties", "pies", "dies", "lies")
}

/** A value with its unit. [value] counts base units; [shown] is only how it is written. */
class Amount(val value: Exact, val dims: Map<String, Int>, val shown: List<Pair<Measure, Int>> = emptyList(), val percent: Boolean = false) {
    private val scale get() = shown.fold(Exact.ONE) { s, (m, n) -> s * m.scale.power(n) }
    /** The number in front of the unit. */
    val number get() = if (percent) value * Exact.of(100) else value / scale
    val unit: String get() {
        if (percent) return "%"
        fun part(list: List<Pair<Measure, Int>>) = list.joinToString("·") { (m, n) -> m.sign + raised(kotlin.math.abs(n)) }
        val top = shown.filter { it.second > 0 }; val under = shown.filter { it.second < 0 }
        if (under.any { it.first.own }) return (part(top) + under.joinToString("") { " per " + part(listOf(it)) }).trim()
        return when { shown.isEmpty() -> ""; under.isEmpty() -> part(top); top.isEmpty() -> "per " + part(under); under.size == 1 -> part(top) + "/" + part(under); else -> part(top) + "/(" + part(under) + ")" }
    }
    /** The same amount in words that Folio reads back as the same amount, or null if it cannot be written in full. */
    fun text(): String? {
        val n = runCatching { java.math.BigDecimal(number.over).divide(java.math.BigDecimal(number.under)) }.getOrNull()?.let { if (it.signum() == 0) java.math.BigDecimal.ZERO else it.stripTrailingZeros() }?.toPlainString()?.takeIf { it.length <= 40 }?.replace('-', '−') ?: return null
        val m = money; if (percent) return "$n%"; if (m != null && m.sign in Units.MONEY) return (if (n.startsWith("−")) "−" else "") + m.sign + n.removePrefix("−")
        val top = shown.filter { it.second > 0 }.sortedByDescending { it.first.own }; if (top.drop(1).any { it.first.own }) return null
        fun one(u: Pair<Measure, Int>) = u.first.sign + raised(kotlin.math.abs(u.second))
        return n + (if (top.isEmpty()) "" else " ") + top.joinToString("·", transform = ::one) + shown.filter { it.second < 0 }.joinToString("") { (if (top.isEmpty() || it.first.own) " per " else "/") + one(it) }
    }
    /** The same amount of the same thing, however it is written. */
    fun same(b: Amount) = value == b.value && dims == b.dims && percent == b.percent
    private val money get() = shown.singleOrNull()?.takeIf { it.second == 1 && Units.isMoney(it.first) }?.first
    val exact get() = number.written().second
    /** The number alone, as it is written with its unit. */
    val digits get() = number.written(if (money != null) 2 else 0).first
    /** As it stands in a sentence: “1,250 USD”, “€12.50”, “8%”. */
    fun write(): String {
        val m = money; val text = number.written(if (m != null) 2 else 0).first
        return when { percent -> "$text%"; m != null && m.sign in Units.MONEY -> (if (text.startsWith("−")) "−" else "") + m.sign + text.removePrefix("−"); unit.isEmpty() -> text; else -> "$text $unit" }
    }
    /** The same, and it says when it was rounded. */
    fun said() = (if (exact) "" else "≈ ") + write()
    /** The unit as a phrase for “these do not add up”. */
    val kind get() = if (percent) "a percentage" else unit.ifEmpty { "a plain number" }
    fun with(number: Exact) = Amount(if (percent) number / Exact.of(100) else number * scale, dims, shown, percent)

    operator fun plus(b: Amount) = join(b, true)
    operator fun minus(b: Amount) = join(b, false)
    private fun join(b: Amount, add: Boolean): Amount {
        if (dims != b.dims) throw Refused("$kind and ${b.kind} cannot be ${if (add) "added" else "subtracted"}.".replaceFirstChar { it.uppercase() })
        // Eight per cent of what? One plus a share is the usual way to write a rise and says it plainly.
        if (percent != b.percent && (if (percent) b else this).value != Exact.ONE) throw Refused("A percentage is a part of something. Write what it is a part of, like Price × (1 + 8%).")
        return Amount(if (add) value + b.value else value - b.value, dims, shown.ifEmpty { b.shown }, percent && b.percent)
    }
    operator fun times(b: Amount) = scaled(b, 1)
    operator fun div(b: Amount) = scaled(b, -1)
    private fun scaled(b: Amount, way: Int): Amount {
        val d = merge(dims, b.dims, way)
        return Amount(if (way > 0) value * b.value else value / b.value, d, if (d.isEmpty()) emptyList() else tidy(shown + b.shown.map { it.first to it.second * way }))
    }
    operator fun unaryMinus() = Amount(-value, dims, shown, percent)
    fun power(n: Int): Amount {
        if (n !in -12..12) throw Refused("Folio works with powers up to 12.")
        return if (n == 1) this else Amount(value.power(n), dims.mapValues { it.value * n }.filterValues { it != 0 }, if (n == 0) emptyList() else shown.map { it.first to it.second * n })
    }
    companion object {
        fun merge(a: Map<String, Int>, b: Map<String, Int>, way: Int): Map<String, Int> =
            (a.keys + b.keys).associateWith { (a[it] ?: 0) + way * (b[it] ?: 0) }.filterValues { it != 0 }
        /** Two units of the same thing become the first of them, so minutes and seconds cancel. */
        private fun tidy(list: List<Pair<Measure, Int>>): List<Pair<Measure, Int>> {
            val out = mutableListOf<Pair<Measure, Int>>()
            for ((m, n) in list) { val i = out.indexOfFirst { it.first.dims == m.dims }; if (i < 0) out += m to n else out[i] = out[i].first to out[i].second + n }
            return out.filter { it.second != 0 }
        }
        private fun raised(n: Int) = if (n == 1) "" else n.toString().map { "⁰¹²³⁴⁵⁶⁷⁸⁹"[it - '0'] }.joinToString("")
    }
}
