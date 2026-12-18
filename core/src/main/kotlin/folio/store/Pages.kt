package folio

enum class PageEdit { INSERT, DUPLICATE, MOVE, DELETE }

/** Names for the sheets of a revision written before page identities existed. Both devices derive the
 * same names because they are a function of a revision both hold, never of a blank sheet's content. */
internal fun legacyPageIds(anchor: String, count: Int): List<String> = List(count) { "L.${anchor.take(32)}.$it" }

// Keep the same immutable geometry, transcript and destination. A duplicate
// owns new IDs so selecting its group can never change the original page.
// `known` names the sheets of this document in their current order. A moved sheet keeps its name; an
// inserted or duplicated one gets a fresh name, so two blank sheets are never confused.
fun Doc.changePages(operation: PageEdit, from: Int, target: Int = from, known: List<String> = pageIds): Doc {
    require(kind != Kind.PDF && kind != Kind.CANVAS && pdfHash == null && from in 0 until pages)
    require(known.size == pages && known.toSet().size == pages) { "Page identities are needed to change pages" }
    val order = (0 until pages).toMutableList()
    when (operation) {
        PageEdit.INSERT -> order.add(target, -1)
        PageEdit.DUPLICATE -> order.add(from + 1, from)
        PageEdit.MOVE -> order.add(target, order.removeAt(from))
        PageEdit.DELETE -> order.removeAt(from)
    }
    require(order.size in 1..100_000)
    val duplicate = if (operation == PageEdit.DUPLICATE) from + 1 else -1
    val position = IntArray(pages) { -1 }
    order.forEachIndexed { i, old -> if (old >= 0 && i != duplicate) position[old] = i }
    val marks = strokes.mapNotNullTo(ArrayList()) { s ->
        when (val next = position[s.page]) {
            -1 -> null
            s.page -> s
            else -> s.copy(page = next)
        }
    }
    if (duplicate >= 0) {
        val groups = mutableMapOf<String, String>()
        for (s in strokes) if (s.page == from) {
            marks.add(s.copy(page = duplicate, id = uid(), group = s.group?.let { groups.getOrPut(it) { uid() } }))
        }
    }
    require(marks.size <= 200_000)
    val marked = bookmarks.toSet()
    return copy(
        pages = order.size, strokes = marks,
        bookmarks = order.indices.filter { order[it] >= 0 && order[it] in marked },
        pageText = if (pageText.isEmpty()) pageText else order.map { pageText.getOrNull(it).orEmpty() },
        pageIds = order.mapIndexed { i, old -> if (old < 0 || i == duplicate) uid() else known[old] }
    )
}

/** This document laid out in `order`. Content on a sheet that `order` leaves out is dropped. */
internal fun Doc.onto(mine: List<String>, order: List<String>): Doc {
    val place = HashMap<String, Int>(order.size * 2)
    order.forEachIndexed { i, id -> place[id] = i }
    val position = IntArray(mine.size) { place[mine[it]] ?: -1 }
    val source = HashMap<String, Int>(mine.size * 2)
    mine.forEachIndexed { i, id -> source[id] = i }
    return copy(
        pages = order.size, pageIds = order,
        strokes = strokes.mapNotNull { s ->
            when (val next = position[s.page]) { -1 -> null; s.page -> s; else -> s.copy(page = next) }
        },
        bookmarks = bookmarks.mapNotNull { position.getOrNull(it)?.takeIf { p -> p >= 0 } }.sorted(),
        pageText = if (pageText.isEmpty()) pageText else order.map { id -> source[id]?.let(pageText::getOrNull).orEmpty() }
    )
}
