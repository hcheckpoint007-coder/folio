package folio.answer

/**
 * The part of TeX that answers about notes and papers use, read into a small tree that each app draws with its own fonts.
 * It defines nothing and loads nothing. A command it does not know is shown by name, so no formula is silently changed.
 */
sealed class Tex {
    enum class Face { ITALIC, UPRIGHT, BOLD, SIGN }
    data class Word(val text: String, val face: Face) : Tex()
    data class Space(val ems: Float) : Tex()
    data class Row(val of: List<Tex>) : Tex()
    data class Over(val top: Tex, val under: Tex) : Tex()
    data class Root(val of: Tex, val index: Tex?) : Tex()
    /** [beside] false sets them above and below, as with a sum. */
    data class Script(val base: Tex, val up: Tex?, val down: Tex?, val beside: Boolean = true) : Tex()
    data class Fence(val open: String, val of: Tex, val close: String) : Tex()
    data class Grid(val rows: List<List<Tex>>, val open: String, val close: String, /** Columns meet at their sign, as in a derivation. */ val aligned: Boolean) : Tex()
    data class Mark(val of: Tex, val sign: String) : Tex()

    companion object {
        private const val LONGEST = 4000; private const val DEEPEST = 24
        private val letters = ("alpha α beta β gamma γ delta δ epsilon ϵ varepsilon ε zeta ζ eta η theta θ vartheta ϑ iota ι kappa κ lambda λ mu μ nu ν xi ξ pi π rho ρ sigma σ tau τ upsilon υ phi ϕ varphi φ chi χ psi ψ omega ω " +
            "Gamma Γ Delta Δ Theta Θ Lambda Λ Xi Ξ Pi Π Sigma Σ Upsilon Υ Phi Φ Psi Ψ Omega Ω ell ℓ hbar ℏ partial ∂ nabla ∇ infty ∞ emptyset ∅ forall ∀ exists ∃ Re ℜ Im ℑ").split(' ').chunked(2).associate { it[0] to it[1] }
        private val signs = ("times × cdot · div ÷ pm ± mp ∓ leq ≤ le ≤ geq ≥ ge ≥ neq ≠ ne ≠ approx ≈ sim ∼ simeq ≃ equiv ≡ propto ∝ to → rightleftharpoons ⇌ rightharpoonup ⇀ leftrightarrow ↔ rightarrow → leftarrow ← Rightarrow ⇒ implies ⇒ iff ⇔ Leftrightarrow ⇔ mapsto ↦ longrightarrow ⟶ in ∈ notin ∉ subset ⊂ subseteq ⊆ cup ∪ cap ∩ setminus ∖ " +
            "land ∧ wedge ∧ lor ∨ vee ∨ neg ¬ mid ∣ parallel ∥ perp ⊥ circ ∘ ast ∗ star ⋆ oplus ⊕ otimes ⊗ odot ⊙ ldots … dots … cdots ⋯ vdots ⋮ ddots ⋱ ll ≪ gg ≫ top ⊤ bot ⊥ prime ′ colon : lbrace { rbrace } { { } } % % & & # # _ _ $ $ | ‖ Vert ‖ vert | langle ⟨ rangle ⟩ lfloor ⌊ rfloor ⌋ lceil ⌈ rceil ⌉ triangleq ≜ because ∵ therefore ∴").split(' ').chunked(2).associate { it[0] to it[1] }
        private val large = mapOf("sum" to "∑", "prod" to "∏", "int" to "∫", "iint" to "∬", "oint" to "∮", "bigcup" to "⋃", "bigcap" to "⋂")
        private val words = setOf("sin", "cos", "tan", "log", "ln", "exp", "max", "min", "lim", "sup", "inf", "arg", "det", "dim", "softmax", "Pr", "gcd", "deg", "ker", "tanh", "sinh", "cosh", "argmax", "argmin")
        private val marks = mapOf("hat" to "^", "widehat" to "^", "bar" to "‾", "overline" to "‾", "vec" to "→", "tilde" to "~", "widetilde" to "~", "dot" to "˙", "ddot" to "¨")
        private val faces = mapOf("text" to Face.UPRIGHT, "mathrm" to Face.UPRIGHT, "operatorname" to Face.UPRIGHT, "textrm" to Face.UPRIGHT, "mathsf" to Face.UPRIGHT, "texttt" to Face.UPRIGHT, "mathbf" to Face.BOLD, "boldsymbol" to Face.BOLD, "textbf" to Face.BOLD, "bm" to Face.BOLD, "mathit" to Face.ITALIC, "mathcal" to Face.ITALIC, "mathbb" to Face.BOLD)
        private val nothing = setOf("displaystyle", "textstyle", "limits", "nolimits", "big", "Big", "bigg", "Bigg", "bigl", "bigr", "Bigl", "Bigr", "biggl", "biggr", "nonumber", "notag")

        fun read(source: String): Tex = Parser(source.take(LONGEST)).all()
        fun plain(source: String): String = words(read(source)).replace(Regex("\\s+"), " ").trim()

        private fun words(t: Tex): String = when (t) {
            is Word -> if (t.face == Face.SIGN && t.text in "=<>≤≥≠≈×÷±→⇒⇔∈∝≡+−∼≪≫⇌⇀↔") " ${t.text} " else t.text
            is Space -> if (t.ems > 0.1f) " " else ""
            // A sign with nothing before it belongs to what follows: −b, not − b.
            is Row -> t.of.withIndex().joinToString("") { (i, x) -> val before = t.of.take(i).lastOrNull { it !is Space }
                if (x is Word && x.face == Face.SIGN && x.text in "−+±" && (before == null || before is Word && before.face == Face.SIGN && before.text !in ")]}!|")) x.text
                else if (x is Over) { val after = t.of.drop(i + 1).firstOrNull { it !is Space && !it.empty() }; val front = t.of.take(i).lastOrNull { it !is Space && !it.empty() }
                    // 2½ stays a number with a fraction behind it, and is not 21/2.
                    if (front is Word && front.text.all { it.isDigit() } && whole(x.top) && whole(x.under)) " " + words(x)
                    // On one line 3/4 ÷ 1/2 and 1/2x mean something else than the drawn fractions do.
                    else if (front is Word && front.text in "÷/" || factor(front, true) || factor(after, false) || after is Word && after.text == "%") "(" + words(x) + ")" else words(x) }
                else words(x) }
            is Over -> wrapped(t.top) + "/" + wrapped(t.under)
            is Root -> (if (t.index == null) "√" else raised(words(t.index).trim(), false) + "√") + wrapped(t.of)
            is Script -> (if (t.base is Over) "(" + words(t.base) + ")" else words(t.base).trimEnd()) + (t.down?.let { raised(words(it).trim(), true) } ?: "") + (t.up?.let { raised(words(it).trim(), false) } ?: "")
            is Fence -> t.open + words(t.of).trim() + t.close
            is Grid -> t.rows.joinToString("; ", t.open, t.close) { r -> r.joinToString(if (t.aligned) " " else ", ") { words(it).trim() } }
            is Mark -> words(t.of) + mapOf("^" to "\u0302", "‾" to "\u0304", "→" to "\u20D7", "~" to "\u0303", "˙" to "\u0307", "¨" to "\u0308")[t.sign].orEmpty()
        }
        private fun Tex.empty() = this is Row && of.isEmpty()
        private fun whole(t: Tex) = t is Word && t.text.isNotEmpty() && t.text.all { it.isDigit() }
        /** Something a fraction beside it is multiplied by: a letter, a number, a bracket on its near side. Not a sign. */
        private fun factor(t: Tex?, front: Boolean) = when (t) { null, is Space -> false; is Word -> t.face != Face.SIGN && t.text !in (if (front) "([{" else ")]}!.") || t.face == Face.SIGN && t.text in (if (front) ")]}" else "([{"); is Row -> t.of.isNotEmpty(); else -> true }
        private fun wrapped(t: Tex) = words(t).trim().let { if (it.length <= 1 || it.all { c -> c.isLetterOrDigit() || c == '.' } || t is Fence || t is Root || t is Script && t.base is Word) it else "($it)" }
        private const val UP = "0123456789+-−=()nixykTabcdeghjlmoprstuvwz"; private const val UPS = "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁻⁼⁽⁾ⁿⁱˣʸᵏᵀᵃᵇᶜᵈᵉᵍʰʲˡᵐᵒᵖʳˢᵗᵘᵛʷᶻ"
        private const val LOW = "0123456789+-−=()aeoxhklmnpstijruv"; private const val LOWS = "₀₁₂₃₄₅₆₇₈₉₊₋₋₌₍₎ₐₑₒₓₕₖₗₘₙₚₛₜᵢⱼᵣᵤᵥ"
        private fun raised(t: String, low: Boolean): String { val from = if (low) LOW else UP; val to = if (low) LOWS else UPS
            return if (t.isNotEmpty() && t.length <= 6 && t.all { it in from }) t.map { to[from.indexOf(it)] }.joinToString("") else (if (low) "_" else "^") + (if (t.length == 1) t else "($t)") }
    }

    private class Parser(val s: String) {
        var i = 0
        fun all(): Tex { val out = ArrayList<Tex>(); while (i < s.length) { out += row(0) { false }; if (i < s.length) { if (s[i] == '}' || s[i] == '&') i++ else if (s.startsWith("\\\\", i)) { line(); out += Space(1f) } else if (at("right") || at("end")) { command(); } else i++ } }
            return out.singleOrNull() ?: Row(out.flatMap { (it as? Row)?.of ?: listOf(it) }) }
        /** Up to a closing brace, a column, a new line, \right or \end, whichever this is inside of. */
        fun row(depth: Int, stop: () -> Boolean): Tex {
            val out = ArrayList<Tex>()
            while (i < s.length && !stop()) {
                val c = s[i]
                if (c == '}' || c == '&' || s.startsWith("\\\\", i) || at("right") || at("end")) break
                if (c == '^' || c == '_' || c == '\'') {
                    val base = out.removeLastOrNull() ?: Row(emptyList()); var up: Tex? = null; var down: Tex? = null
                    while (i < s.length && (s[i] == '^' || s[i] == '_' || s[i] == '\'')) { val k = s[i]; if (k == '\'') { i++; val p = Word("′", Face.UPRIGHT); up = up?.let { Row(listOf(it, p)) } ?: p } else { i++; spaces(); val a = one(depth + 1); if (k == '^') up = up?.let { Row(listOf(it, a)) } ?: a else down = down?.let { Row(listOf(it, a)) } ?: a } }
                    out += Script(base, up, down, !(base is Word && (base.text in large.values && base.text != "∫" || base.text in setOf("lim", "max", "min", "sup", "inf", "argmax", "argmin")))); continue
                }
                if (c.isWhitespace() || c == '~') { if (c == '~') out += Space(.25f); i++; continue }
                out += one(depth)
            }
            return out.singleOrNull() ?: Row(out)
        }
        fun spaces() { while (i < s.length && s[i].isWhitespace()) i++ }
        /** This command here, and not one that only begins like it: \\right, not \\rightharpoonup. */
        private fun at(name: String) = s.startsWith("\\$name", i) && s.getOrNull(i + name.length + 1)?.isLetter() != true
        /** Past the end of a line and the distance that may follow it: \\\\[4pt]. */
        private fun line() { i += 2; if (i < s.length && s[i] == '*') i++; Regex("""\[\s*-?[\d.]+\s*[a-z]{2}\s*]""").matchAt(s, i)?.let { i = it.range.last + 1 } }
        /** What a command works on. Without braces that is one sign: \\frac12 is a half. */
        private fun group(depth: Int): Tex { spaces(); if (i >= s.length) return Row(emptyList()); return if (s[i].isDigit()) Word(s[i++].toString(), Face.UPRIGHT) else one(depth) }
        private fun raw(): String { spaces(); if (i >= s.length || s[i] != '{') return if (i < s.length) s[i++].toString() else ""; var d = 0; val from = i + 1; while (i < s.length) { if (s[i] == '{') d++ else if (s[i] == '}' && --d == 0) break; i++ }; return s.substring(from, minOf(i, s.length)).also { i = minOf(i + 1, s.length) } }
        private fun command(): String { i++; if (i >= s.length) return ""; if (!s[i].isLetter()) return s[i++].toString(); val from = i; while (i < s.length && s[i].isLetter()) i++; return s.substring(from, i) }
        private fun fence(): String { spaces(); if (i >= s.length) return ""; if (s[i] == '\\') { val c = command(); return signs[c] ?: letters[c] ?: "" }; return s[i++].toString().let { if (it == ".") "" else it } }
        fun one(depth: Int): Tex {
            if (i >= s.length) return Row(emptyList()); val c = s[i]
            if (depth > DEEPEST) { val rest = s.substring(i); i = s.length; return Word(rest, Face.UPRIGHT) }
            if (c == '{') { i++; val r = row(depth + 1) { false }; if (i < s.length && s[i] == '}') i++; return r }
            if (c == '\\') return after(command(), depth)
            if (c.isDigit() || c == '.' && s.getOrNull(i + 1)?.isDigit() == true) { val from = i; while (i < s.length && (s[i].isDigit() || (s[i] == '.' || s[i] == ',') && s.getOrNull(i + 1)?.isDigit() == true)) i++; return Word(s.substring(from, i), Face.UPRIGHT) }
            i++
            return when { c.isLetter() -> Word(c.toString(), if (c.code < 0x370 || c in 'α'..'ω') Face.ITALIC else Face.UPRIGHT); c == '-' -> Word("−", Face.SIGN); c == '*' -> Word("∗", Face.SIGN); else -> Word(c.toString(), if (c in "=+<>/:,;|") Face.SIGN else Face.UPRIGHT) }
        }
        private fun after(name: String, depth: Int): Tex = when {
            name == "frac" || name == "dfrac" || name == "tfrac" || name == "cfrac" -> Over(group(depth + 1), group(depth + 1))
            name == "binom" -> Fence("(", Grid(listOf(listOf(group(depth + 1)), listOf(group(depth + 1))), "", "", false), ")")
            name == "sqrt" -> { spaces(); var n: Tex? = null; if (i < s.length && s[i] == '[') { i++; n = row(depth + 1) { i < s.length && s[i] == ']' }; if (i < s.length) i++ }; Root(group(depth + 1), n) }
            name in faces -> Word((if (name == "operatorname" && i < s.length && s[i] == '*') { i++; raw() } else raw()).let { if (name == "text" || name == "textrm" || name == "textbf" || name == "operatorname") it.replace("\\_", "_").replace("\\%", "%") else Tex.words(Parser(it).all()).trim() }, faces.getValue(name))
            name in marks -> Mark(group(depth + 1), marks.getValue(name))
            name == "left" -> { val a = fence(); val r = row(depth + 1) { false }; var b = ""; if (at("right")) { command(); b = fence() }; Fence(a, r, b) }
            name == "right" || name == "middle" -> Word(fence(), Face.SIGN)
            name == "begin" -> grid(raw(), depth + 1)
            name == "end" -> { raw(); Row(emptyList()) }
            name in large -> Word(large.getValue(name), Face.SIGN)
            name in words -> Word(name, Face.UPRIGHT)
            name in letters -> Word(letters.getValue(name), if (letters.getValue(name)[0] in 'Α'..'Ω' || letters.getValue(name)[0] !in 'α'..'ϵ') Face.UPRIGHT else Face.ITALIC)
            name in signs -> Word(signs.getValue(name), Face.SIGN)
            name == "," || name == ":" || name == ";" || name == " " -> Space(if (name == ",") .17f else .25f)
            name == "!" -> Space(0f); name == "quad" -> Space(1f); name == "qquad" -> Space(2f)
            name in nothing || name.isEmpty() -> Row(emptyList())
            name == "label" || name == "tag" -> { val t = raw(); if (name == "tag") Word("  ($t)", Face.UPRIGHT) else Row(emptyList()) }
            else -> Word("\\$name", Face.UPRIGHT)
        }
        private fun grid(kind: String, depth: Int): Tex {
            spaces(); if (kind.startsWith("array") && i < s.length && s[i] == '{') raw()
            val rows = ArrayList<List<Tex>>(); var cells = ArrayList<Tex>()
            while (i < s.length) {
                cells += row(depth) { false }
                if (i >= s.length || at("end")) break
                if (s[i] == '&') i++ else if (s.startsWith("\\\\", i)) { line(); rows += cells; cells = ArrayList(); if (rows.size > 30) break } else if (at("right")) command() else i++
            }
            if (at("end")) { command(); raw() }
            if (cells.any { !(it is Row && it.of.isEmpty()) }) rows += cells
            val (a, b) = when (kind.trimEnd('*')) { "pmatrix" -> "(" to ")"; "bmatrix" -> "[" to "]"; "Bmatrix" -> "{" to "}"; "vmatrix" -> "|" to "|"; "Vmatrix" -> "‖" to "‖"; "cases", "dcases" -> "{" to ""; "rcases" -> "" to "}"; else -> "" to "" }
            return Grid(rows, a, b, kind.startsWith("align") || kind.startsWith("split") || kind.startsWith("gather") || kind.startsWith("equation"))
        }
    }
}
