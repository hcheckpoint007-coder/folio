package folio.work

import kotlinx.serialization.Serializable

/**
 * A mind map made without a model, from the headings written on the pages and the bookmarks. A node's id comes from its page's stable id and its place
 * on that page, never from its words, so two sections both called “Results” stay two nodes and a moved chapter keeps its links. Every page is accounted
 * for: a page with no heading hangs under the section it falls in.
 */
object MindMap {
    data class Node(val id: String, var label: String, val page: Int?, val pageId: String?, val children: MutableList<Node> = ArrayList(), val unheaded: Boolean = false)
    /** What a person changed on a map, kept apart from the pages so the map can be built again from them. */
    @Serializable data class Edits(val parent: Map<String, String> = emptyMap(), val order: Map<String, List<String>> = emptyMap(), val label: Map<String, String> = emptyMap())

    private val HEAD = Regex("^(#{1,6})\\s*(.+)$")
    private val CHAPTER = Regex("(?i)^(chapter|part|unit|section)\\b.*")

    fun build(title: String, pages: List<String>, pageIds: List<String> = emptyList(), bookmarks: List<Int> = emptyList()): Node {
        val root = Node("root", title, null, null)
        val stack = ArrayList<Pair<Int, Node>>()                     // (level, node): the open headings
        fun pid(p: Int) = pageIds.getOrNull(p) ?: "p$p"
        fun attach(level: Int, n: Node) {
            while (stack.isNotEmpty() && stack.last().first >= level) stack.removeAt(stack.lastIndex)
            (stack.lastOrNull()?.second ?: root).children += n; stack += level to n
        }
        pages.forEachIndexed { p, text ->
            var k = 0; var headed = false
            for (raw in text.lines()) { val l = raw.trim()
                val h = HEAD.find(l)
                val (level, label) = when { h != null -> h.groupValues[1].length to h.groupValues[2].trim(); CHAPTER.matches(l) && l.length < 80 -> 1 to l; else -> continue }
                attach(level, Node("${pid(p)}#h${k++}", label, p, pid(p))); headed = true
            }
            if (!headed) {
                val n = Node("${pid(p)}#page", if (p in bookmarks) "Page ${p + 1} · bookmarked" else "Page ${p + 1}", p, pid(p), unheaded = true)
                if (p in bookmarks) attach(1, n) else (stack.lastOrNull()?.second ?: root).children += n
            }
        }
        return root
    }

    fun all(root: Node): List<Node> = listOf(root) + root.children.flatMap(::all)
    fun find(root: Node, id: String) = all(root).firstOrNull { it.id == id }
    fun parentOf(root: Node, id: String): Node? = all(root).firstOrNull { p -> p.children.any { it.id == id } }
    private fun within(n: Node, id: String): Boolean = n.id == id || n.children.any { within(it, id) }

    /** Moves [id] under [to] at [index]; refused (false) for the root, for itself and for anything inside it. */
    fun move(root: Node, id: String, to: String, index: Int = Int.MAX_VALUE): Boolean {
        val n = find(root, id) ?: return false; val target = find(root, to) ?: return false
        if (n === root || within(n, to)) return false
        parentOf(root, id)!!.children.remove(n); target.children.add(index.coerceIn(0, target.children.size), n); return true
    }
    /** Keyboard moves: up and down among siblings, in under the sibling above, out beside the parent. */
    fun step(root: Node, id: String, way: Way): Boolean {
        val parent = parentOf(root, id) ?: return false; val i = parent.children.indexOfFirst { it.id == id }
        return when (way) {
            Way.UP -> i > 0 && move(root, id, parent.id, i - 1)
            Way.DOWN -> i < parent.children.lastIndex && move(root, id, parent.id, i + 1)
            Way.IN -> i > 0 && move(root, id, parent.children[i - 1].id)
            Way.OUT -> parent !== root && parentOf(root, parent.id)!!.let { g -> move(root, id, g.id, g.children.indexOf(parent) + 1) }
        }
    }
    enum class Way { UP, DOWN, IN, OUT }

    /** The map as a person has arranged it, as edits against the built one. */
    fun edits(root: Node): Edits {
        val parent = HashMap<String, String>(); val order = HashMap<String, List<String>>(); val label = HashMap<String, String>()
        for (n in all(root)) { order[n.id] = n.children.map { it.id }; n.children.forEach { parent[it.id] = n.id } }
        return Edits(parent, order, label)
    }
    /** [built] rearranged by [edits]. Nodes that are gone are returned as missing; new nodes stay where the pages put them. */
    fun restore(built: Node, edits: Edits): Pair<Node, List<String>> {
        val missing = edits.parent.keys.filter { find(built, it) == null }
        // A move can be refused only because another has not been made yet (two branches that changed places), so go round until nothing changes.
        do { var again = false; for ((id, p) in edits.parent) if (find(built, id) != null && find(built, p) != null && parentOf(built, id)?.id != p && move(built, id, p)) again = true } while (again)
        for (n in all(built)) edits.order[n.id]?.let { want ->
            val made = n.children.toList(); val row = made.filter { it.id in want }.sortedBy { want.indexOf(it.id) }.toMutableList()
            made.forEachIndexed { i, c -> if (row.none { it === c }) row.add(if (i == 0) 0 else row.indexOfFirst { it === made[i - 1] } + 1, c) }
            n.children.clear(); n.children.addAll(row)
        }
        for ((id, l) in edits.label) find(built, id)?.label = l
        return built to missing
    }
    /** The same map as an indented outline, for reading aloud and for keyboards. */
    fun outline(root: Node): List<Pair<Int, Node>> { val out = ArrayList<Pair<Int, Node>>(); fun go(n: Node, d: Int) { out += d to n; n.children.forEach { go(it, d + 1) } }; go(root, 0); return out }
    fun copy(n: Node): Node = n.copy(children = n.children.map(::copy).toMutableList())

    /** Where each node sits: the root in the middle, its branches shared between right and left, each leaf on its own row. Units are rows and columns. */
    data class At(val node: Node, val depth: Int, val side: Int, val row: Float)
    fun layout(root: Node): List<At> {
        val out = ArrayList<At>(listOf()); val kids = root.children; val half = (kids.size + 1) / 2
        for ((side, branch) in listOf(1 to kids.take(half), -1 to kids.drop(half))) {
            var row = 0f
            fun place(n: Node, d: Int): Float {
                if (n.children.isEmpty()) { val r = row; row += 1f; out += At(n, d, side, r); return r }
                val rows = n.children.map { place(it, d + 1) }; val r = (rows.first() + rows.last()) / 2; out += At(n, d, side, r); return r
            }
            val rows = branch.map { place(it, 1) }; val shift = row / 2f
            for (i in out.indices) if (out[i].side == side && out[i].depth > 0) out[i] = out[i].copy(row = out[i].row - shift)
            if (rows.isEmpty()) continue
        }
        out += At(root, 0, 0, 0f)
        return out
    }
}
