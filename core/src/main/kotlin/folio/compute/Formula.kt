package folio.compute

import java.math.BigDecimal

/** One letter keeps its case, because m and M are different things in a formula. A word does not. */
fun nameKey(name: String) = name.trim().replace(Regex("\\s+"), " ").let { if (it.length == 1) it else it.lowercase() }

sealed class Term {
    class Value(val amount: Amount) : Term()
    class Name(val name: String) : Term() { val key = nameKey(name) }
    class Minus(val of: Term) : Term()
    class Two(val sign: Char, val a: Term, val b: Term) : Term()
    class Power(val of: Term, val n: Int) : Term()

    fun names(): Set<String> = when (this) { is Value -> emptySet(); is Name -> setOf(key); is Minus -> of.names(); is Two -> a.names() + b.names(); is Power -> of.names() }

    /** Written out with a bracket round every step whose order is not plain, so that the person confirms what will be worked out. */
    fun plainly(): String = say(0)
    private fun say(around: Int): String = when (this) {
        is Value -> amount.write().let { if (around > 2 && (' ' in it || it.startsWith("−"))) "($it)" else it }
        is Name -> name
        is Minus -> ("−" + of.say(3)).let { if (around > 2) "($it)" else it }
        // −2^2 is −4 and (−2)^2 is 4; (2^3)^2 is not 2^(3^2).
        is Power -> (of.say(4) + "^$n").let { if (around > 3) "($it)" else it }
        is Two -> {
            val sum = sign == '+' || sign == '−'
            // a ÷ b × c and a ÷ b ÷ c are read in two ways by people, so both get their brackets.
            fun side(t: Term, right: Boolean): String {
                // 1 ÷ (2 kg) is not half a kilogram, and is never shown as if it might be.
                if (right && sign == '÷' && t is Value && ' ' in t.amount.write()) return "(${t.amount.write()})"
                val inner = t is Two && (if (sum) (right && (t.sign == '+' || t.sign == '−')) else (t.sign == '+' || t.sign == '−' || sign == '÷' || t.sign == '÷'))
                return t.say(1).let { if (inner) "($it)" else it }
            }
            val s = "${side(a, false)} $sign ${side(b, true)}"; if (around > 2) "($s)" else s
        }
    }
}

/** One line: a name, what it is, or a sum without a name. */
class Formula(val name: String, val term: Term, val text: String, /** The words that were read as units here. */ val unitWords: Set<String> = emptySet()) {
    val key = nameKey(name)
    /** The line only gives a value. Such a line can be tried with another one. */
    val given: Amount? get() = (term as? Term.Value)?.amount ?: ((term as? Term.Minus)?.of as? Term.Value)?.amount?.unaryMinus()
    val own: List<String> get() { val out = linkedSetOf<String>(); fun walk(t: Term) { when (t) { is Term.Value -> t.amount.shown.filter { it.first.own }.forEach { out += it.first.sign }; is Term.Minus -> walk(t.of); is Term.Two -> { walk(t.a); walk(t.b) }; is Term.Power -> walk(t.of); is Term.Name -> Unit } }; walk(term); return out.toList() }
    fun plainly() = if (name.isEmpty()) term.plainly() else "$name = ${term.plainly()}"

    companion object {
        private const val MOST_SIGNS = 240
        private val functions = Regex("""(?i)(?<!\p{L})(sqrt|sin|cos|tan|log|ln|exp|max|min|mod|sum|abs|lim)\s*\(|[√∑∫∏∂∞!]""")
        private val relations = Regex("""[<>≤≥≈≠±~]""")

        /**
         * Reads one line exactly, or says why it cannot. Nothing is guessed: what could mean two things is refused,
         * and [readings] offers both. [names] are the names the page already uses. [units] are words a person already
         * confirmed as units in this line, which stay units whatever is named later.
         */
        fun read(line: String, names: Set<String> = emptySet(), units: Set<String> = emptySet()): Formula {
            val text = line.trim()
            if (text.isEmpty()) throw Refused("There is nothing written here.")
            if (text.length > MOST_SIGNS) throw Refused("This line is too long for one sum. Write it as several lines.")
            functions.find(text)?.let { throw Refused("Folio does not work with ${it.groupValues[1].lowercase().ifEmpty { it.value }} yet. It adds, subtracts, multiplies, divides and takes whole powers.") }
            relations.find(text)?.let { throw Refused("Folio reads = and not ${it.value}.") }
            val parts = text.split('=').map { it.trim() }
            if (parts.size > 2 && parts.drop(2).any { it.isNotEmpty() }) throw Refused("There are two = signs. Write one on each line.")
            val (left, right) = when {
                parts.size == 1 -> "" to parts[0]
                parts[1].isEmpty() -> "" to parts[0]
                else -> parts[0] to parts[1]
            }
            if (left.isNotEmpty() && !NAME.matches(left)) {
                if (left.any { it.isDigit() } || left.any { it in "+-−×*÷/(^" }) throw Refused("Write one name in front of the = sign. Folio works out a value, and does not solve for an unknown yet.")
                throw Refused("“$left” is not a name Folio can use. Use letters and digits.")
            }
            val reader = Reader(lex(right), names, nameKey(left), units); val term = reader.all()
            if (left.isEmpty() && (term is Term.Value || term is Term.Name)) throw Refused("There is nothing to work out here. Write a name and =, like Price = 12.")
            return Formula(left.replace(Regex("\\s+"), " "), term, text, reader.used)
        }
        private val NAME = Regex("""[\p{L}][\p{L}\p{M}\p{Nd}₀-₉_'’]*(?:\s+[\p{L}\p{Nd}][\p{L}\p{M}\p{Nd}₀-₉_'’]*)*""")

        internal sealed class Piece { class Num(val v: BigDecimal, val s: String) : Piece(); class Word(val s: String) : Piece(); class Sign(val c: Char) : Piece() }
        private val lexer = Regex("""\s+|([1-9]\d{0,2}(?:,\d{3})+(?![\d,])(?:\.\d+)?|\d+(?:\.\d+)?|\.\d+)|(°?\p{L}[\p{L}\p{M}\p{Nd}₀-₉_'’]*|°)|(.)""")
        internal fun lex(s: String): List<Piece> = lexer.findAll(s).mapNotNull { m ->
            val (num, word, sign) = m.destructured
            when {
                num.isNotEmpty() -> {
                    val after = s.getOrNull(m.range.last + 1); val next = s.getOrNull(m.range.last + 2)
                    if (after == ',' && next?.isDigit() == true) throw Refused("Write a decimal point and not a comma, like 12.50.")
                    if (after == '.' ) throw Refused("There are two points in one number.")
                    Piece.Num(BigDecimal(num.replace(",", "")), num)
                }
                word.isNotEmpty() -> Piece.Word(word)
                sign.isNotEmpty() -> Piece.Sign(when (sign[0]) { '-', '–', '—', '−' -> '−'; '*', '×', '•', '∙' -> '×'; '÷', ':' -> '÷'; '[', '{' -> '('; ']', '}' -> ')'; else -> sign[0] })
                else -> null
            }
        }.toList()

        private const val RAISED = "⁰¹²³⁴⁵⁶⁷⁸⁹"
        private class Reader(val p: List<Piece>, val names: Set<String>, val own: String, val units: Set<String>) {
            var i = 0; var deep = 0; val used = linkedSetOf<String>()
            private fun sign() = (p.getOrNull(i) as? Piece.Sign)?.c
            private fun word(at: Int = i) = (p.getOrNull(at) as? Piece.Word)?.s
            /** In V = 12 V the last V is the unit: a line cannot need itself. */
            private fun named(w: String) = w !in units && nameKey(w) in names && !(nameKey(w) == own && Units.of(w) != null)
            private fun twice(w: String, n: String): Nothing = throw Refused("“$w” is a name on this page. Write × between $n and $w" + (Units.inFull(w)?.let { ", or $it for the unit." } ?: "."))
            fun all(): Term {
                val t = sum()
                if (i < p.size) when (val x = p[i]) {
                    is Piece.Sign -> throw Refused(if (x.c == ')') "There is a bracket too many." else "Folio does not know the sign ${x.c} here.")
                    else -> throw Refused("A sign is missing in front of “${say(x)}”. Write × if it is multiplied.")
                }
                return t
            }
            private fun say(x: Piece) = when (x) { is Piece.Num -> x.s; is Piece.Word -> x.s; is Piece.Sign -> x.c.toString() }
            private fun sum(): Term { var t = product(); while (sign() == '+' || sign() == '−') { val s = sign()!!; i++; t = Term.Two(s, t, product()) }; return t }
            private fun product(): Term {
                var t = minus()
                while (true) { val s = sign(); if (s != '×' && s != '÷' && s != '/' && s != '·') break; 
                    val n = p[i - 1] as? Piece.Num; i++; val at = p.getOrNull(i); val r = minus()
                    // People write 1/2 kg for half a kilogram, and 6/2 kg for either.
                    if (n != null && at is Piece.Num && (s == '/' || s == '÷') && r is Term.Value && (r.amount.shown.isNotEmpty() || r.amount.percent)) { val u = if (r.amount.percent) "%" else r.amount.unit; throw Refused("“${n.s}/${at.s} $u” can be ${n.s}/${at.s} of a $u, or ${n.s} divided by ${at.s} $u. Write it as a decimal, or as ${n.s} ÷ (${at.s} $u).") }
                    t = Term.Two(if (s == '×' || s == '·') '×' else '÷', t, r) }
                return t
            }
            private fun minus(): Term { if (sign() == '−') { i++; return Term.Minus(deeper { minus() }) }; 
                // A plus after another sign is what is left of a sign that was misread.
                if (sign() == '+') { if ((p.getOrNull(i - 1) as? Piece.Sign)?.c?.let { it != '(' } == true) throw Refused("Two signs stand next to each other."); i++ }
                return power() }
            private fun <T> deeper(f: () -> T): T { if (++deep > 40) throw Refused("There are too many brackets inside each other."); return f().also { deep-- } }
            /** A raised number after the last thing read, or null. */
            private fun raised(): Int? {
                if (sign() == '^') {
                    i++; var back = false; val open = sign() == '('; if (open) i++
                    if (sign() == '−') { back = true; i++ }
                    val n = (p.getOrNull(i) as? Piece.Num)?.v ?: throw Refused("Folio raises to whole numbers only, like x^2.")
                    i++; if (open) { if (sign() != ')') throw Refused("Folio raises to whole numbers only, like x^2."); i++ }
                    val whole = runCatching { n.intValueExact() }.getOrNull()?.takeIf { it <= 12 } ?: throw Refused("Folio raises to whole numbers up to 12.")
                    return if (back) -whole else whole
                }
                val s = StringBuilder(); while (sign()?.let { it in RAISED || s.isEmpty() && it == '⁻' } == true) { val c = sign()!!; s.append(if (c == '⁻') '-' else '0' + RAISED.indexOf(c)); i++ }
                return if (s.isEmpty()) null else s.toString().toIntOrNull()?.takeIf { it in -12..12 } ?: throw Refused("Folio raises to whole numbers up to 12.")
            }
            private fun power(): Term { val t = one(); val n = raised() ?: return t; if (raised() != null) throw Refused("There are two powers on top of each other. Put brackets round the first."); return Term.Power(t, n) }
            private fun one(): Term {
                val x = p.getOrNull(i) ?: throw Refused("The line stops where a number or a name should be.")
                if (x is Piece.Sign && x.c == '(') {
                    i++; val t = deeper { sum() }; if (sign() != ')') throw Refused("A bracket is not closed."); i++; return t
                }
                if (x is Piece.Sign && x.c in Units.MONEY) {
                    i++; val n = p.getOrNull(i) as? Piece.Num ?: throw Refused("Write the amount after ${x.c}.")
                    i++; return Term.Value(quantity(n.v, Units.of(x.c.toString())))
                }
                if (x is Piece.Num) { i++; return Term.Value(quantity(x.v, null)) }
                if (x is Piece.Word) return name()
                throw Refused("The line stops where a number or a name should be.")
            }
            private fun name(): Term {
                val from = i; while (word() != null || i > from && p.getOrNull(i) is Piece.Num && word(i - 1) != null) i++
                val said = p.subList(from, i).map(::say)
                if (said.any { it.equals("per", true) }) throw Refused("“per” belongs to a unit after a number, like 12 USD per box.")
                val whole = said.joinToString(" "); if (named(whole)) return Term.Name(whole)
                if (said.size > 1 && said.any { it == "x" || it == "X" }) throw Refused("Is the x in “$whole” a × sign? Write × if it is.")
                if (said.size > 1 && said.any(::named)) throw Refused("A sign is missing in “$whole”. Write × if it is multiplied.")
                return Term.Name(whole)
            }
            /** Units follow their number. A word is a unit only there, and “/ word” is a unit only if Folio knows it. */
            private fun quantity(v: BigDecimal, before: Measure?): Amount {
                val shown = mutableListOf<Pair<Measure, Int>>(); before?.let { shown += it to 1 }
                if (sign() == '%') { if (before != null) throw Refused("This is money and a percentage at once."); i++; return Amount(Exact.of(v) / Exact.of(100), emptyMap(), emptyList(), true) }
                if (sign() == '°') throw Refused("Folio does not work with temperatures yet, because 0° is not nothing.")
                if (sign()?.let { it in Units.MONEY } == true) { if (before != null) throw Refused("There are two currencies on one amount."); shown += Units.of(sign().toString())!! to 1; i++ }
                else if (before == null && word() != null && !word().equals("per", true)) {
                    val w = word()!!
                    if (w == "x" || w == "X") throw Refused("Is the x after $v a × sign? Write × if it is.")
                    if (named(w)) twice(w, v.toPlainString()); used += w
                    val m = Units.of(w)
                    if (m != null) { i++; shown += m to (raised() ?: 1) }
                    else { val from = i; while (word() != null && !word().equals("per", true) && Units.of(word()!!) == null) i++; shown += Units.own(p.subList(from, i).joinToString(" ", transform = ::say)) to (raised() ?: 1) }
                }
                while (true) {
                    val per = word().equals("per", true); val w = word(i + 1)
                    if (per) {
                        if (w == null) throw Refused("Write a unit after “per”.")
                        // “per s” is a unit whatever else is called s. “per Person” may mean the number of people on this page.
                        if (named(w) && Units.of(w) == null) throw Refused("“$w” is a name on this page. Write ÷ $w if it is divided by it."); used += w
                        i++; val m = Units.of(w); val from = i; if (m != null) i++ else { i++; while (word() != null && !word().equals("per", true) && Units.of(word()!!) == null && !named(word()!!)) i++ }
                        shown += (m ?: Units.own(p.subList(from, i).joinToString(" ", transform = ::say))) to -(raised() ?: 1)
                    } else if ((sign() == '/' || sign() == '·') && w != null && shown.isNotEmpty() && Units.of(w) != null) {
                        if (named(w)) throw Refused("“$w” is a unit and a name on this page. Write “per $w” for the unit, or ÷ $w for the name.")
                        used += w; val down = sign() == '/'; i += 2; val n = raised() ?: 1; shown += Units.of(w)!! to if (down) -n else n
                    } else break
                }
                val one = shown.fold(Amount(Exact.ONE, emptyMap())) { a, (m, n) -> a * Amount(m.scale, m.dims, listOf(m to 1)).power(n) }
                return Amount(Exact.of(v) * one.value, one.dims, one.shown)
            }
        }

        /**
         * What a line of handwriting may say, best first: the readings of a recognizer, with the signs people write by
         * hand put in their place. Each can be read, and where a line can mean two things both are here. Nothing is
         * used until the person has chosen one.
         */
        fun readings(candidates: List<String>, names: Set<String> = emptySet()): List<String> {
            val out = linkedSetOf<String>()
            for (c in candidates) for (t in tidied(c, names)) if (runCatching { read(t, names) }.isSuccess) out += t
            return out.take(6)
        }
        private fun tidied(line: String, names: Set<String>): List<String> {
            var t = line.trim().replace(Regex("\\s+"), " ").replace(Regex("[-–—]"), "−").replace(Regex("[*•∙]"), "×").replace(Regex("\\s*=\\s*"), " = ").trim()
// An x is a sign only where it stands between two things that can be multiplied, and where x is not a name.
            if ("x" !in names && "X" !in names) t = t.replace(Regex("""(?<=[\p{L}\p{M}\d)%²³] ?)(?<![\p{L}\p{M}])[xX](?=\s+[\p{L}\d($€£¥₹]|[\d($€£¥₹])"""), "×")
            t = t.replace(Regex("""\s*×\s*"""), " × ")
// Capitals are all the built-in reader knows, so KG after a number is offered as kg, and MW as both mW and MW.
            val unit = Regex("""(?<=\d ?)(\p{Lu}{2,3})(?![\p{L}\d])""").find(t)
            val cased = unit?.let { u -> Units.meant(u.value).map { t.replaceRange(u.range, it) } }.orEmpty() + (Regex("""(?<=\d ?)(\p{L}{2,3})(?![\p{L}\d])""").find(t)?.let { u -> (runCatching { Units.of(u.value) ?: Units.own(u.value) }.exceptionOrNull()?.message)?.let { Regex("Did you mean (\\S+)\\?").find(it) }?.let { m -> t.replaceRange(u.range, m.groupValues[1]) } })
            val half = Regex("""(?<![\d.,])(\d+)\s?/\s?(\d+)(?=\s\p{L})""").find(t)?.let { m -> Exact.of(m.groupValues[1]).let { a -> runCatching { (a / Exact.of(m.groupValues[2])).whole() }.getOrNull() }?.let { t.replaceRange(m.range, it.toPlainString()) } }
            val all = (cased + half + t).filterNotNull().distinct()
            // “12 USD / box”: a price for each box, or 12 USD shared over a number of boxes.
            return all.flatMap { s -> val m = Regex("""(\d[\d.,]*\s?(?:[A-Z]{3}|\p{L}+)|[$€£¥₹]\s?\d[\d.,]*)\s?/\s?(\p{L}{2,})""").find(s)
                if (m != null && Units.of(m.groupValues[2]) == null && nameKey(m.groupValues[2]) !in names) listOf(s.replaceRange(m.range, "${m.groupValues[1]} per ${m.groupValues[2]}"), s.replaceRange(m.range, "${m.groupValues[1]} ÷ ${m.groupValues[2]}")) else listOf(s) }
        }
    }
}
