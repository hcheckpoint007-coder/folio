package folio

private class Incompatible : Exception()

private fun <T> choose(base: T, left: T, right: T): T = when {
    left == right || right == base -> left
    left == base -> right
    else -> throw Incompatible()
}

private fun <T, K> combineById(base: List<T>, left: List<T>, right: List<T>, key: (T) -> K): List<T> {
    val before = base.associateBy(key)
    val a = left.associateBy(key)
    val b = right.associateBy(key)
    return (a.keys + b.keys).mapNotNull { choose(before[it], a[it], b[it]) }
}

// Each side may replace one contiguous range of complete lines. Overlapping edits
// and insertions at the same boundary require an explicit choice from the writer.
private data class Patch(val start: Int, val end: Int, val content: List<String>)

private fun List<String>.changes(other: List<String>): Patch {
    var prefix = 0
    var suffix = 0
    val common = minOf(size, other.size)
    while (prefix < common && this[prefix] == other[prefix]) prefix++
    while (suffix < common - prefix && this[lastIndex - suffix] == other[other.lastIndex - suffix]) suffix++
    return Patch(prefix, size - suffix, other.subList(prefix, other.size - suffix))
}

private fun mergeText(base: String, left: String, right: String): String {
    if (left == right || base == left || base == right) return choose(base, left, right)
    val lines = base.split('\n')
    val (a, b) = listOf(lines.changes(left.split('\n')), lines.changes(right.split('\n'))).sortedBy { it.start }
    if (a.start == b.start || a.end > b.start) throw Incompatible()
    return (lines.take(a.start) + a.content + lines.subList(a.end, b.start) + b.content + lines.drop(b.end))
        .joinToString("\n")
}

private fun Doc.sameContent(other: Doc) =
    pages == other.pages && pageIds == other.pageIds && text == other.text && pageText == other.pageText &&
        bookmarks == other.bookmarks && excerpts == other.excerpts && strokes == other.strokes

// Page numbers are positions, not identities. A new stroke can still have a
// valid index after deletion and silently land on the next sheet. Even with
// unchanged page counts, moved ink, page text or bookmarks can reveal a move.
private fun canMergePages(base: Doc, a: Doc, b: Doc): Boolean {
    val resized = base.pages != a.pages || base.pages != b.pages
    if (!resized && (base.pages == 1 || base.kind == Kind.PDF || base.kind == Kind.CANVAS)) return true
    if (base.sameContent(a) || base.sameContent(b) || a.sameContent(b)) return true
    if (resized || base.pageText != a.pageText || base.pageText != b.pageText) return false

    // A single bookmark toggle is independent. Losing one and gaining
    // another could be the only evidence of moving a blank bookmarked page.
    fun shiftedBookmarks(doc: Doc): Boolean {
        if (doc.bookmarks == base.bookmarks) return false
        val before = base.bookmarks.toSet()
        val after = doc.bookmarks.toSet()
        return !before.containsAll(after) && !after.containsAll(before)
    }
    if (shiftedBookmarks(a) || shiftedBookmarks(b)) return false
    val original = base.strokes.associateBy(Stroke::id)
    fun moved(stroke: Stroke): Boolean {
        val prior = original[stroke.id] ?: return false
        return prior.page != stroke.page
    }
    return a.strokes.none(::moved) && b.strokes.none(::moved)
}

// The sheets both sides still have, in the order one of them chose, with each side's new sheets placed
// after the sheet they followed there. Two different reorders are not merged.
private fun mergeOrder(base: List<String>, a: List<String>, b: List<String>): List<String>? {
    val inA = a.toHashSet()
    val inB = b.toHashSet()
    val kept = base.filter { it in inA && it in inB }
    val both = kept.toHashSet()
    val result = try {
        choose(kept, a.filter(both::contains), b.filter(both::contains)).toMutableList()
    } catch (_: Incompatible) { return null }
    val old = base.toHashSet()
    for (side in listOf(a, b)) {
        var after = -1
        for (id in side) {
            val at = result.indexOf(id)
            if (at >= 0) after = at
            else if (id !in old) { result.add(after + 1, id); after++ }
        }
    }
    return result.takeIf { it.isNotEmpty() && it.toHashSet().size == it.size }
}

// What one sheet holds, without its position.
private fun Doc.sheet(ids: List<String>, id: String): Any? {
    val at = ids.indexOf(id)
    if (at < 0) return null
    return Triple(strokes.filter { it.page == at }.map { it.copy(page = 0) }, at in bookmarks, pageText.getOrNull(at).orEmpty())
}

/** `ids` names the sheets of base, a and b in order. Returns null when a person has to choose. */
private fun mergeByPage(base: Doc, a: Doc, b: Doc, ids: List<List<String>>): Doc? {
    val (baseIds, aIds, bIds) = ids
    val order = mergeOrder(baseIds, aIds, bIds) ?: return null
    // Deleting a sheet the other device changed would hide that change. Keep both versions instead.
    for (id in baseIds) {
        val before = base.sheet(baseIds, id)
        if (id !in aIds && id in bIds && b.sheet(bIds, id) != before) return null
        if (id !in bIds && id in aIds && a.sheet(aIds, id) != before) return null
    }
    val origin = base.onto(baseIds, order)
    val left = a.onto(aIds, order)
    val right = b.onto(bIds, order)
    return try {
        val texts = listOf(origin, left, right).map { d -> List(order.size) { d.pageText.getOrNull(it).orEmpty() } }
        val pageText = if (texts.all { t -> t.all(String::isEmpty) }) emptyList()
            else List(order.size) { choose(texts[0][it], texts[1][it], texts[2][it]) }
        combine(origin, left, right, order.size, pageText).copy(pageIds = order).also { it.validate() }
    } catch (_: Incompatible) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun combine(base: Doc, a: Doc, b: Doc, pages: Int, pageText: List<String>) = base.copy(
    kind = a.kind, deleted = a.deleted, pdfHash = a.pdfHash, localOnly = a.localOnly,
    title = choose(base.title, a.title, b.title),
    text = mergeText(base.text, a.text, b.text),
    project = choose(base.project, a.project, b.project),
    notebook = choose(base.notebook, a.notebook, b.notebook),
    tags = combineById(base.tags, a.tags, b.tags) { it },
    pinned = choose(base.pinned, a.pinned, b.pinned),
    source = choose(base.source, a.source, b.source),
    pages = pages,
    pageText = pageText,
    bookmarks = combineById(base.bookmarks, a.bookmarks, b.bookmarks) { it }.sorted(),
    strokes = combineById(base.strokes, a.strokes, b.strokes, Stroke::id)
        .sortedWith(compareBy(Stroke::order, Stroke::id)),
    excerpts = combineById(base.excerpts, a.excerpts, b.excerpts, Excerpt::id),
    frames = choose(base.frames, a.frames, b.frames)
)

/** `ids` names the sheets of base, a and b (see Store.pageIds). Without it pages are positions. */
internal fun mergeDocs(base: Doc, a: Doc, b: Doc, ids: List<List<String>>? = null): Doc? {
    if (a == b || base == b) return a
    if (base == a) return b
    // Never silently transfer anchors onto a revised edition or hide an edit in trash.
    if (a.deleted != b.deleted || a.pdfHash != b.pdfHash || a.kind != b.kind || a.localOnly != b.localOnly) return null
    val named = a.pageIds.isNotEmpty() || b.pageIds.isNotEmpty()
    if (named) {
        if (ids == null || base.kind == Kind.PDF || base.kind == Kind.CANVAS || base.pdfHash != null) return null
        // A side written by an older release after it changed the page count has no names in common.
        if (ids[0].isNotEmpty() && ids.drop(1).any { side -> side.none(ids[0]::contains) }) return null
        return mergeByPage(base, a, b, ids)
    }
    if (!canMergePages(base, a, b)) return null
    return try {
        combine(base, a, b, choose(base.pages, a.pages, b.pages), choose(base.pageText, a.pageText, b.pageText))
            .also { it.validate() }
    } catch (_: Incompatible) {
        null
    } catch (_: IllegalArgumentException) {
        null // e.g. a page was removed on one side while the other side added ink to it
    }
}
