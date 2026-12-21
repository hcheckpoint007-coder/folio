package folio.find

/**
 * Connect this to previous notes, without a model: other notes ranked by the uncommon words, tags and links they share with this one, each with both
 * excerpts and the words that matched. Sharing words is not agreeing; nothing here says two notes agree or contradict.
 */
data class Note(val id: String, val title: String, val text: String, val tags: List<String> = emptyList(), val links: Set<String> = emptySet())
data class Link(val note: Note, val score: Double, val words: List<String>, val tags: List<String>, val linked: Boolean, val here: String, val there: String)

object Connect {
    private val common = setOf("about", "after", "again", "also", "because", "before", "being", "between", "could", "every", "first", "from", "have", "here",
        "into", "just", "like", "more", "most", "much", "only", "other", "over", "same", "should", "some", "such", "than", "that", "their", "them", "then",
        "there", "these", "they", "this", "those", "through", "very", "what", "when", "where", "which", "while", "will", "with", "would", "your", "were", "been")
    fun words(text: String) = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 3 && it !in common && it.any(Char::isLetter) }

    fun rank(from: Note, others: List<Note>, most: Int = 8): List<Link> {
        val all = others.filter { it.id != from.id }
        // A word shared with every note says nothing: weight by how rare it is among them.
        val df = HashMap<String, Int>(); for (n in all) for (w in words(n.text).toSet()) df[w] = (df[w] ?: 0) + 1
        val mine = words(from.text).toSet()
        return all.mapNotNull { n ->
            val shared = words(n.text).toSet().intersect(mine)
            val tags = n.tags.intersect(from.tags.toSet()).toList()
            val linked = n.id in from.links || from.id in n.links
            val score = shared.sumOf { 1.0 / (df[it] ?: 1) } + 2.0 * tags.size + if (linked) 3.0 else 0.0
            // One shared word, often a name, makes a decoy, not a connection: two or more, a shared tag or a link are needed.
            if (score <= 0.0 || (!linked && tags.isEmpty() && shared.size < 2)) null else Link(n, score, shared.sortedByDescending { 1.0 / (df[it] ?: 1) }.take(6), tags, linked, excerpt(from.text, shared), excerpt(n.text, shared))
        }.sortedByDescending { it.score }.take(most)
    }
    /** The sentence that holds the most of the shared words. */
    fun excerpt(text: String, words: Set<String>): String = text.split(Regex("(?<=[.!?])\\s+|\\n")).map { it.trim() }.filter { it.isNotEmpty() }
        .maxByOrNull { s -> words.count { it in s.lowercase() } }?.take(240) ?: ""
}
