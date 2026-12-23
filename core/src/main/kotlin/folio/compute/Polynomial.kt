package folio.compute

/**
 * Exact work with one unknown, up to the square: what Explain, Solve, Graph and Check my work can do on this device without a model. Every number is a
 * fraction, so nothing is rounded. An expression is simplified; only an equation is solved. A step is checked against the line before it, and the
 * first change that does not follow is named without giving away the answer.
 */
class Poly(coefficients: List<Exact>) {
    /** c[0] + c[1]x + c[2]x² … with no zero at the top. */
    val c: List<Exact> = coefficients.dropLastWhile { it.isZero }
    val degree get() = c.size - 1
    operator fun get(i: Int): Exact = c.getOrElse(i) { Exact.ZERO }
    operator fun plus(o: Poly) = Poly(List(maxOf(c.size, o.c.size)) { this[it] + o[it] })
    operator fun minus(o: Poly) = this + -o
    operator fun unaryMinus() = Poly(c.map { -it })
    operator fun times(o: Poly): Poly {
        if (c.isEmpty() || o.c.isEmpty()) return ZERO
        val r = MutableList(c.size + o.c.size - 1) { Exact.ZERO }
        for (i in c.indices) for (j in o.c.indices) r[i + j] = r[i + j] + c[i] * o.c[j]
        return Poly(r)
    }
    fun at(x: Exact): Exact = c.foldRight(Exact.ZERO) { k, acc -> acc * x + k }
    override fun equals(other: Any?) = other is Poly && c == other.c
    override fun hashCode() = c.hashCode()
    /** Written the usual way, highest power first: x² + 2x + 1. */
    fun written(x: String = "x"): String {
        if (c.isEmpty()) return "0"
        val out = StringBuilder()
        for (i in degree downTo 0) {
            val k = this[i]; if (k.isZero) continue
            val size = if (k.sign < 0) -k else k
            out.append(if (out.isEmpty()) (if (k.sign < 0) "−" else "") else if (k.sign < 0) " − " else " + ")
            val number = if (i > 0 && size == Exact.ONE) "" else size.toString().let { if (i > 0 && '/' in it) "($it)" else it }
            out.append(number).append(when (i) { 0 -> ""; 1 -> x; 2 -> "$x²"; else -> "$x^$i" })
        }
        return out.toString()
    }
    override fun toString() = written()
    companion object {
        val ZERO = Poly(emptyList())
        fun of(vararg k: Long) = Poly(k.map { Exact.of(it) })
        fun constant(k: Exact) = Poly(listOf(k))
        val X = Poly(listOf(Exact.ZERO, Exact.ONE))
    }
}

/** A line as written: an expression, an equation, or y = an expression of x. */
sealed class Written {
    abstract val text: String
    class Expression(override val text: String, val p: Poly, val unknown: String? = null) : Written()
    /** [unknown] is the letter it is solved for, as written. */
    class Equation(override val text: String, val left: Poly, val right: Poly, val leftText: String, val rightText: String, val unknown: String = "x") : Written()
    /** y = …: a curve to draw, and an equation only where y is set to a number. */
    class Curve(override val text: String, val name: String, val p: Poly) : Written()
    /** left op right, with op one of <, <=, >, >=. */
    class Inequality(override val text: String, val left: Poly, val right: Poly, val op: String, val unknown: String = "x") : Written()
}

/** One stretch of the number line; a null end runs on for ever. A single point has both ends equal and included. */
data class Interval(val low: Exact?, val lowIn: Boolean, val high: Exact?, val highIn: Boolean)

object Algebra {
    /** Reads one line with one unknown. Refuses anything else in words a person can act on. */
    fun read(text: String): Written {
        val shown = text.trim().replace('−', '-').replace('–', '-').replace('×', '*').replace('·', '*').replace("²", "^2").replace("³", "^3")
        // Y and y are the same letter; the words keep how they were written.
        val t = shown.lowercase().replace("≤", "<=").replace("≥", ">=")
        // A word that is a unit is not an unknown: those lines belong to Calculate, which keeps units.
        Regex("[a-z]{2,}").findAll(t).map { it.value }.firstOrNull { Units.of(it) != null }?.let { throw Refused("This line has a unit ($it). Calculate works with units; this works with one unknown.") }
        Regex("<=|>=|<|>").find(t)?.let { m ->
            if ('=' in t.replace("<=", "").replace(">=", "") || Regex("<=|>=|<|>").findAll(t).count() > 1) throw Refused("Write one comparison per line, such as 2x + 3 < 7")
            val l = t.substring(0, m.range.first).trim(); val r = t.substring(m.range.last + 1).trim()
            val all = letters(l) + letters(r)
            if (all.size > 1) throw Refused("Only one unknown is worked here; this line has ${all.sorted().joinToString(" and ")}")
            return Written.Inequality(text, parse(l), parse(r), m.value, all.singleOrNull()?.toString() ?: "x")
        }
        val sides = t.split('=')
        if (sides.size > 2) throw Refused("Write one equals sign per line")
        if (sides.size == 1) return Written.Expression(text, parse(sides[0]), letters(t).singleOrNull()?.toString())
        val l = sides[0].trim(); val r = sides[1].trim()
        // y = … of x is a curve. Any other line is an equation in at most one letter, counted over both sides together: v = 3 · 6 is solved for v.
        if ((l.matches(Regex("[a-wyz]")) || l == "f(x)") && letters(r) == setOf('x')) return Written.Curve(text, l, parse(r))
        val all = letters(l) + letters(r)
        if (all.size > 1) throw Refused("Only one unknown is worked here; this line has ${all.sorted().joinToString(" and ")}")
        val shownSides = shown.split('=')
        return Written.Equation(text, parse(l), parse(r), shownSides[0].trim(), shownSides[1].trim(), all.singleOrNull()?.toString() ?: "x")
    }
    private fun letters(s: String) = s.filter { it.isLetter() }.toSet()

    /** What x makes the two sides equal: one value, two, every x, or none. Above the square it refuses. */
    sealed class Solution {
        class Values(val x: List<Exact>, val double: Boolean = false) : Solution()
        object Every : Solution()
        object None : Solution()
        /** Real only where a square root is whole; otherwise it says so rather than round. */
        class Irrational(val discriminant: Exact) : Solution()
    }
    fun solve(left: Poly, right: Poly): Solution {
        val p = left - right
        return when (p.degree) {
            -1 -> Solution.Every
            0 -> Solution.None
            1 -> Solution.Values(listOf(-p[0] / p[1]))
            2 -> {
                val a = p[2]; val b = p[1]; val k = p[0]; val d = b * b - Exact.of(4) * a * k
                when {
                    d.sign < 0 -> Solution.None
                    d.isZero -> Solution.Values(listOf(-b / (Exact.of(2) * a)), double = true)
                    else -> root(d)?.let { s -> Solution.Values(listOf((-b - s) / (Exact.of(2) * a), (-b + s) / (Exact.of(2) * a)).sorted()) } ?: Solution.Irrational(d)
                }
            }
            else -> throw Refused("Only lines up to x² are solved here")
        }
    }
    /** The exact square root of a fraction, where there is one. */
    private fun root(v: Exact): Exact? {
        fun whole(n: java.math.BigInteger) = if (n.signum() < 0) null else Roots.floor(n).takeIf { it * it == n }
        val o = whole(v.over) ?: return null; val u = whole(v.under) ?: return null
        return Exact.of(o, u)
    }

    /** Everything this device can say about y = ax² + bx + c without a model. */
    class Study(val p: Poly, val factored: String?, val roots: Solution, val vertex: Pair<Exact, Exact>?, val opens: String?)
    fun study(p: Poly): Study {
        if (p.degree > 2) throw Refused("Only curves up to x² are studied here")
        val roots = runCatching { solve(p, Poly.ZERO) }.getOrElse { Solution.None }
        val vertex = if (p.degree == 2) { val x = -p[1] / (Exact.of(2) * p[2]); x to p.at(x) } else null
        return Study(p, factor(p), roots, vertex, if (p.degree == 2) (if (p[2].sign > 0) "upwards" else "downwards") else null)
    }
    /** a(x + h)² where it is a square, a(x − r)(x − s) where the roots are fractions, or null. */
    fun factor(p: Poly): String? {
        if (p.degree != 2) return null
        val a = p[2]; val lead = if (a == Exact.ONE) "" else if (a == -Exact.ONE) "−" else a.toString().let { if ('/' in it) "($it)" else it }
        fun bracket(r: Exact) = if (r.isZero) "x" else if (r.sign > 0) "(x − $r)" else "(x + ${-r})"
        return when (val s = solve(p, Poly.ZERO)) {
            is Solution.Values -> if (s.double) "$lead${bracket(s.x[0]).let { if (it == "x") "x²" else "$it²" }}" else "$lead${bracket(s.x[0])}${bracket(s.x[1])}"
            else -> null
        }
    }

    private fun holds(v: Exact, op: String) = when (op) { "<" -> v.sign < 0; "<=" -> v.sign <= 0; ">" -> v.sign > 0; else -> v.sign >= 0 }
    /** Every x for which left op right, as stretches of the number line, exactly. Refused where a root is not a fraction or above the square. */
    fun solve(i: Written.Inequality): List<Interval> = interval(i.left - i.right, i.op)
    fun interval(p: Poly, op: String): List<Interval> {
        if (p.degree <= 0) return if (holds(p[0], op)) listOf(Interval(null, false, null, false)) else emptyList()
        val points = when (val s = solve(p, Poly.ZERO)) {
            is Solution.Values -> s.x.distinct().sorted()
            Solution.None -> emptyList()
            Solution.Every -> return listOf(Interval(null, false, null, false))
            is Solution.Irrational -> throw Refused("Its boundaries are not fractions; Folio does not round them here.")
        }
        // The line between and around the boundaries, piece by piece, each tested at one of its own points.
        data class Piece(val low: Exact?, val lowIn: Boolean, val high: Exact?, val highIn: Boolean, val ok: Boolean)
        val pieces = ArrayList<Piece>()
        val two = Exact.of(2)
        if (points.isEmpty()) pieces += Piece(null, false, null, false, holds(p.at(Exact.ZERO), op))
        else {
            pieces += Piece(null, false, points.first(), false, holds(p.at(points.first() - Exact.ONE), op))
            points.forEachIndexed { k, r ->
                pieces += Piece(r, true, r, true, holds(p.at(r), op))
                val next = points.getOrNull(k + 1)
                pieces += Piece(r, false, next, false, holds(p.at(if (next == null) r + Exact.ONE else (r + next) / two), op))
            }
        }
        val out = ArrayList<Interval>(); var open: Interval? = null
        for (x in pieces) {
            if (x.ok) open = if (open == null) Interval(x.low, x.lowIn, x.high, x.highIn) else open.copy(high = x.high, highIn = x.highIn)
            else { open?.let(out::add); open = null }
        }
        open?.let(out::add)
        return out
    }
    /** As a person would write it: x < 2, −2 ≤ x ≤ 2, x < −2 or x > 2, every x except x = −1, no real x. */
    fun describe(set: List<Interval>, x: String = "x"): String {
        if (set.isEmpty()) return "no real $x"
        if (set.size == 1 && set[0].low == null && set[0].high == null) return "every $x"
        if (set.size == 2 && set[0].low == null && set[1].high == null && set[0].high == set[1].low && !set[0].highIn && !set[1].lowIn) return "every $x except $x = ${set[0].high}"
        return set.joinToString(" or ") { i -> when {
            i.low != null && i.low == i.high -> "$x = ${i.low}"
            i.low == null -> "$x ${if (i.highIn) "≤" else "<"} ${i.high}"
            i.high == null -> "$x ${if (i.lowIn) "≥" else ">"} ${i.low}"
            else -> "${i.low} ${if (i.lowIn) "≤" else "<"} $x ${if (i.highIn) "≤" else "<"} ${i.high}"
        } }
    }
    private fun flipped(op: String) = when (op) { "<" -> ">"; ">" -> "<"; "<=" -> ">="; else -> "<=" }

    /** Where a line of working stops following from the line before it, said without giving the answer. Null where it follows. */
    /** Whether [x] satisfies a stated domain such as x ≥ 0 (a comparison in the same letter); true with no domain. */
    private fun within(x: Exact, domain: Written?): Boolean { val d = domain as? Written.Inequality ?: return true
        val v = d.left.at(x) - d.right.at(x); val z = v.compareTo(Exact.ZERO)
        return when (d.op) { "<" -> z < 0; ">" -> z > 0; "<=", "≤" -> z <= 0; ">=", "≥" -> z >= 0; else -> true } }
    /** What can be said of a line of working: it follows from the one before, it does not, or Folio has no exact way to tell, which is never called a mistake. */
    sealed interface Step { object Follows : Step; data class Wrong(val why: String) : Step; data class Unsure(val why: String) : Step }
    /** The reason [step] gives, or null where the line follows. For telling a mistake from what cannot be told, ask [step]. */
    fun check(before: Written, after: Written, domain: Written? = null, tell: Boolean = true): String? = when (val s = step(before, after, domain, tell)) { Step.Follows -> null; is Step.Wrong -> s.why; is Step.Unsure -> s.why }
    /** Whether a line of working follows from the line before it. With a stated [domain] (x ≥ 0), only solutions inside it count. Without [tell], a lost solution is said but not named. */
    fun step(before: Written, after: Written, domain: Written? = null, tell: Boolean = true): Step {
        if (before is Written.Inequality && after is Written.Inequality) {
            if (before.unknown != after.unknown) return Step.Wrong("These two lines are in different letters, ${before.unknown} and ${after.unknown}, so one cannot follow from the other.")
            val was = runCatching { solve(before) }.getOrElse { return Step.Unsure("The line before cannot be worked here: ${(it as? Refused)?.why ?: "it was not read"}.") }
            val now = runCatching { solve(after) }.getOrElse { return Step.Unsure("This line cannot be worked here: ${(it as? Refused)?.why ?: "it was not read"}.") }
            if (was == now) return Step.Follows
            // Said only when this is what happened: the same line multiplied by a negative number, with the comparison kept the same way.
            val pb = before.left - before.right; val pa = after.left - after.right
            if (pb.c.isNotEmpty() && pa.c.isNotEmpty() && after.op == before.op) { val k = pa.c.last() / pb.c.last(); if (k.sign < 0 && pa == pb * Poly.constant(k))
                return Step.Wrong("Multiplying or dividing both sides by a negative number turns the comparison round; this line kept it the same way.") }
            return Step.Wrong("These two lines do not describe the same numbers, so a step between them does not follow.")
        }
        if (before is Written.Inequality || after is Written.Inequality) return Step.Unsure("This step cannot be checked here: one line is a comparison and the other is not.")
        // Expressions are compared as they stand; so are two curves. Lines of different kinds cannot be checked one against the other.
        if (before is Written.Expression && after is Written.Expression) return if (before.p == after.p && (before.unknown == after.unknown || before.p.degree <= 0)) Step.Follows else Step.Wrong("${before.text.trim()} is not the same as ${after.text.trim()}. Expand both and compare each term.")
        if (before is Written.Curve && after is Written.Curve) return if (before.p == after.p && before.name == after.name) Step.Follows else Step.Wrong("These two lines describe different curves, so a step between them does not follow.")
        if (before !is Written.Equation || after !is Written.Equation) return Step.Unsure("This step cannot be checked here: one line is an equation and the other is not.")
        if (before.unknown != after.unknown && maxOf(before.left.degree, before.right.degree) > 0 && maxOf(after.left.degree, after.right.degree) > 0) return Step.Wrong("These two lines are in different letters, ${before.unknown} and ${after.unknown}, so one cannot follow from the other.")
        // The same equation scaled, or one with exactly the same solutions, follows.
        if (normal(before.left - before.right) == normal(after.left - after.right)) return Step.Follows
        val was = runCatching { solve(before.left, before.right) }.getOrElse { return Step.Unsure("The line before cannot be checked here: ${(it as? Refused)?.why ?: "it was not read"}.") }
        val now = runCatching { solve(after.left, after.right) }.getOrElse { return Step.Unsure("This line cannot be checked here: ${(it as? Refused)?.why ?: "it was not read"}.") }
        if (was is Solution.Values && now is Solution.Values && was.x.toSet() == now.x.toSet() || was === Solution.Every && now === Solution.Every || was === Solution.None && now === Solution.None) return Step.Follows
        // A step can lose a solution (dividing by something with the unknown in it) or add one (squaring both sides): each is said apart, without the value.
        if (was is Solution.Values && now is Solution.Values) {
            val wasIn = was.x.filter { within(it, domain) }.toSet(); val nowIn = now.x.filter { within(it, domain) }.toSet()
            if (domain != null && wasIn == nowIn) return Step.Follows
            val lost = wasIn - nowIn; val added = nowIn - wasIn
            if (lost.isNotEmpty() && added.isEmpty()) return Step.Wrong("This step loses a solution the line before has" + (if (!tell) "" else ": ${lost.joinToString(" and ") { "${before.unknown} = ${it.toString().replace("-", "−")}" }}") +
                (if (domain == null) " (over the real numbers)" else " (within ${domain.text})") + ". Taking a square root or dividing by something with ${before.unknown} in it can do that.")
            if (added.isNotEmpty() && lost.isEmpty()) return Step.Wrong("This step adds a solution the line before does not have, so it only works one way (as squaring both sides does). Check every answer in the first line.")
        }
        return Step.Wrong(when {
            before.left != after.left && before.right == after.right -> "The left side changed: ${before.leftText} is not the same as ${after.leftText}. Expand it again and compare each term."
            before.right != after.right && before.left == after.left -> "The right side changed: ${before.rightText} is not the same as ${after.rightText}."
            else -> "These two lines do not have the same solution, so a step between them does not follow. Do the same thing to both sides and compare."
        })
    }
    /** Divided by its highest coefficient, so that 2x² − 4 and x² − 2 are one equation. */
    private fun normal(p: Poly): Poly = if (p.c.isEmpty()) p else Poly(p.c.map { it / p.c.last() })
    /** Both sides of an equation at x, as a check by substitution. */
    fun substitute(e: Written.Equation, x: Exact): Pair<Exact, Exact> = e.left.at(x) to e.right.at(x)

    // Reading: sums of products of powers, with brackets and numbers written next to what they multiply.
    private class Reader(val s: String) {
        var i = 0
        /** A product, refused before it is made if it would pass x⁶: nesting powers cannot make the work grow without end. */
        fun bounded(a: Poly, b: Poly): Poly { if (a.degree + b.degree > 6) throw Refused("Only lines up to x³ are read here"); return a * b }
        fun ws() { while (i < s.length && s[i] == ' ') i++ }
        fun peek(): Char? { ws(); return s.getOrNull(i) }
        fun sum(): Poly {
            var p = if (peek() == '-') { i++; -product() } else { if (peek() == '+') i++; product() }
            while (true) when (peek()) { '+' -> { i++; p += product() }; '-' -> { i++; p -= product() }; else -> return p }
        }
        fun product(): Poly {
            var p = power()
            while (true) {
                val c = peek() ?: return p
                p = when {
                    c == '*' -> { i++; bounded(p, power()) }
                    c == '/' -> { i++; val d = power(); if (d.degree != 0) throw Refused("Divide only by a number here"); p * Poly.constant(Exact.ONE / d[0]) }
                    c.isDigit() || c == '.' -> throw Refused("Two numbers side by side are not read here. Write 2 1/2 as 5/2 or 2.5, or put × between them")
                    c == '(' || c.isLetter() -> bounded(p, power())
                    else -> return p
                }
            }
        }
        fun power(): Poly {
            val b = atom()
            if (peek() == '^') { i++; ws(); val start = i; while (i < s.length && s[i].isDigit()) i++; val n = s.substring(start, i).toIntOrNull() ?: throw Refused("Write a whole number after ^")
                if (n > 3) throw Refused("Powers above 3 are not worked here"); var r = Poly.of(1); repeat(n) { r = bounded(r, b) }; return r }
            return b
        }
        fun atom(): Poly {
            val c = peek() ?: throw Refused("Something is missing at the end")
            return when {
                c == '(' -> { i++; val p = sum(); if (peek() != ')') throw Refused("A bracket is not closed"); i++; p }
                c.isDigit() || c == '.' -> { val start = i; while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++; Poly.constant(Exact.of(s.substring(start, i))) }
                c.isLetter() -> { i++; Poly.X }
                else -> throw Refused("“$c” is not read here")
            }
        }
    }
    private fun parse(side: String): Poly {
        if (side.isBlank()) throw Refused("One side is empty")
        if (side.filter { it.isLetter() }.toSet().size > 1) throw Refused("Only one unknown is worked here")
        val r = Reader(side); val p = r.sum(); if (r.peek() != null) throw Refused("“${side.substring(r.i).trim()}” is not read here")
        if (p.degree > 3) throw Refused("Only lines up to x³ are read here")
        return p
    }
}
