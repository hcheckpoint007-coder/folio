package folio.research

/**
 * The difference between two wordings of one passage, word by word, so that each change can be taken or left. Links, formulas and code count
 * as one piece each. A change that would lose one of them is marked, and is not taken unless the person says so.
 */
class Rewording(val before: String, val after: String) {
    /** [at] stands in the old wording. [loses] names a link, formula or number that would go. */
    data class Change(val at: IntRange, val old: String, val new: String, val loses: List<String>)
    val changes: List<Change> = differences(before, after)
    /** The old wording with the chosen changes in it. None chosen is the old wording, all chosen the new one. */
    fun with(chosen: Set<Int>): String { val out = StringBuilder(); var at = 0; changes.forEachIndexed { i, c -> out.append(before, at, c.at.first); out.append(if (i in chosen) c.new else c.old); at = c.at.last + 1 }; return out.append(before, at, before.length).toString() }
    /** What is taken at first: everything that loses nothing. */
    val safe: Set<Int> get() = changes.indices.filter { changes[it].loses.isEmpty() }.toSet()

    companion object {
        private val piece = Regex("""\[[^\]\n]*]\([^)\n]*\)|\$\$[^$]+\$\$|\$[^$\n]+\$|`[^`\n]+`|\[(?:E|S)\d+(?:, ?(?:E|S)\d+)*]|[-−]?\d+(?:[.,]\d+)*%?|[\p{L}\p{M}\p{N}\u200c\u200d'’]+|\s+|[\uD800-\uDBFF][\uDC00-\uDFFF]|.""", RegexOption.DOT_MATCHES_ALL)
        private val kept = Regex("""^(?:\[[^\]]*]\(|\$|`|\[(?:E|S)\d)|^[-−]?\d""")
        private const val MOST = 1500
        private fun differences(a: String, b: String): List<Change> {
            if (a == b) return emptyList(); val x = piece.findAll(a).map { it.value }.toList(); val y = piece.findAll(b).map { it.value }.toList()
            var head = 0; while (head < x.size && head < y.size && x[head] == y[head]) head++; var tail = 0; while (tail < x.size - head && tail < y.size - head && x[x.size - 1 - tail] == y[y.size - 1 - tail]) tail++
            val p = x.subList(head, x.size - tail); val q = y.subList(head, y.size - tail); val same = ArrayList<Pair<Int, Int>>()
            if (p.size <= MOST && q.size <= MOST) { val l = Array(p.size + 1) { IntArray(q.size + 1) }; for (i in p.indices.reversed()) for (j in q.indices.reversed()) l[i][j] = if (p[i] == q[j]) l[i + 1][j + 1] + weight(p[i]) else maxOf(l[i + 1][j], l[i][j + 1])
                var i = 0; var j = 0; while (i < p.size && j < q.size) if (p[i] == q[j] && l[i][j] == l[i + 1][j + 1] + weight(p[i])) { same += i to j; i++; j++ } else if (l[i + 1][j] >= l[i][j + 1]) i++ else j++ }
            val raw = ArrayList<IntArray>(); var i = 0; var j = 0; for ((m, n) in same + (p.size to q.size)) { if (m > i || n > j) raw += intArrayOf(i, m, j, n); i = m + 1; j = n + 1 }
            // Two changes with nothing but a space or a comma between them are one to the person reading.
            val runs = ArrayList<IntArray>(); for (r in raw) { val l = runs.lastOrNull(); if (l != null && p.subList(l[1], r[0]).none { t -> t.any(Char::isLetterOrDigit) }) { l[1] = r[1]; l[3] = r[3] } else runs += r }
            val from = IntArray(x.size + 1); for (k in x.indices) from[k + 1] = from[k] + x[k].length
            return runs.map { r -> val old = p.subList(r[0], r[1]); val new = q.subList(r[2], r[3]); val start = from[head + r[0]]; val end = from[head + r[1]]; val left = new.toMutableList(); Change(start until end, old.joinToString(""), new.joinToString(""), old.filter { kept.containsMatchIn(it) && !left.remove(it) }) }
        }
        private fun weight(t: String) = if (t.isBlank()) 1 else if (t.length == 1 && !t[0].isLetterOrDigit()) 1 else 3
    }
}
