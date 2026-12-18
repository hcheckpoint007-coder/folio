package folio

/**
 * Comparing two versions of a notebook sheet by sheet and stroke by stroke. Strokes are matched by their
 * stable IDs and then by content, including placement, so equal counts never pass for equal drawings.
 */
enum class PageMatch {
    /** Both versions carry the same sheet name. */
    NAMED,
    /** Neither version names its sheets and the page count is unchanged. */
    POSITION,
    /** The same strokes sit on these two pages and on no others. */
    INK,
    /** Nothing reliable pairs these pages: the person chooses. */
    UNCERTAIN
}

/** One sheet in an earlier version and in the current one. A null side was added or removed. */
data class PagePair(val before: Int?, val after: Int?, val match: PageMatch)

data class PageMap(val pairs: List<PagePair>) {
    val certain get() = pairs.none { it.match == PageMatch.UNCERTAIN }
    fun forCurrent(page: Int): PagePair? = pairs.firstOrNull { it.after == page }
}

fun pairPages(before: Doc, beforeIds: List<String>, after: Doc, afterIds: List<String>): PageMap {
    val named = beforeIds.size == before.pages && afterIds.size == after.pages &&
        beforeIds.toSet().intersect(afterIds.toSet()).isNotEmpty()
    if (named) {
        val pairs = ArrayList<PagePair>()
        val seen = HashSet<Int>()
        for (j in 0 until after.pages) {
            val i = beforeIds.indexOf(afterIds[j]).takeIf { it >= 0 }
            if (i != null) seen += i
            pairs += PagePair(i, j, PageMatch.NAMED)
        }
        for (i in 0 until before.pages) if (i !in seen) pairs += PagePair(i, null, PageMatch.NAMED)
        return PageMap(pairs)
    }
    // Shared strokes are evidence only when every one of them agrees.
    val homes = HashMap<Int, MutableSet<Int>>()
    val now = after.strokes.associate { it.id to it.page }
    for (s in before.strokes) now[s.id]?.let { homes.getOrPut(s.page) { HashSet() } += it }
    val byInk = HashMap<Int, Int>()
    for ((i, targets) in homes) if (targets.size == 1) byInk[i] = targets.single()
    val contested = byInk.values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
    byInk.values.removeAll(contested)
    val positional = before.pages == after.pages && homes.all { (i, t) -> t == setOf(i) }
    val pairs = ArrayList<PagePair>()
    val used = HashSet<Int>()
    for (j in 0 until after.pages) {
        val i = when {
            positional -> j
            else -> byInk.entries.firstOrNull { it.value == j }?.key
        }
        if (i != null) used += i
        pairs += PagePair(i, j, when {
            positional -> PageMatch.POSITION
            i != null -> PageMatch.INK
            else -> PageMatch.UNCERTAIN
        })
    }
    for (i in 0 until before.pages) if (i !in used)
        pairs += PagePair(i, null, if (positional) PageMatch.POSITION else PageMatch.UNCERTAIN)
    return PageMap(pairs)
}

data class InkDiff(
    val added: List<Stroke>,
    val removed: List<Stroke>,
    /** Same stroke, drawn differently: points, outline, pen, color or width. */
    val changed: List<Pair<Stroke, Stroke>>,
    /** Same drawing, moved or resized. */
    val moved: List<Pair<Stroke, Stroke>>,
    /** Same drawing in the same place; only its group, link, transcript or order differ. */
    val relabeled: List<Pair<Stroke, Stroke>>,
    val unchanged: Int
) {
    val same get() = added.isEmpty() && removed.isEmpty() && changed.isEmpty() && moved.isEmpty() && relabeled.isEmpty()
    val drawingSame get() = added.isEmpty() && removed.isEmpty() && changed.isEmpty() && moved.isEmpty()
    fun describe(): String = listOfNotNull(
        added.size.takeIf { it > 0 }?.let { "$it added" },
        removed.size.takeIf { it > 0 }?.let { "$it removed" },
        changed.size.takeIf { it > 0 }?.let { "$it redrawn" },
        moved.size.takeIf { it > 0 }?.let { "$it moved" },
        relabeled.size.takeIf { it > 0 }?.let { "$it relabeled" }
    ).joinToString(", ").ifEmpty { "Same ink" }
}

private fun Stroke.sameDrawing(o: Stroke) = tool == o.tool && color == o.color && width == o.width &&
    brushVersion == o.brushVersion && samples == o.samples && outlines == o.outlines
private fun Stroke.samePlace(o: Stroke) = dx == o.dx && dy == o.dy && scale == o.scale

fun diffInk(before: List<Stroke>, after: List<Stroke>): InkDiff {
    val old = before.associateBy { it.id }
    val new = after.associateBy { it.id }
    val changed = ArrayList<Pair<Stroke, Stroke>>()
    val moved = ArrayList<Pair<Stroke, Stroke>>()
    val relabeled = ArrayList<Pair<Stroke, Stroke>>()
    var unchanged = 0
    for (a in after) {
        val b = old[a.id] ?: continue
        when {
            !b.sameDrawing(a) -> changed += b to a
            !b.samePlace(a) -> moved += b to a
            // The page pair already accounts for a sheet that moved.
            b.copy(page = a.page) != a -> relabeled += b to a
            else -> unchanged++
        }
    }
    return InkDiff(after.filter { it.id !in old }, before.filter { it.id !in new }, changed, moved, relabeled, unchanged)
}

/** The ink of one page pair. A missing side is an empty page. */
fun diffPages(before: Doc, after: Doc, pair: PagePair): InkDiff = diffInk(
    pair.before?.let { p -> before.strokes.filter { it.page == p } }.orEmpty(),
    pair.after?.let { p -> after.strokes.filter { it.page == p } }.orEmpty())

/**
 * Copies strokes from another version into `page` of `into`: fresh IDs, groups kept among the copies
 * only, the original drawing order after everything already there. Pressure, tilt, timing, outlines,
 * placement, links and transcripts are kept exactly.
 */
fun copyInk(selected: List<Stroke>, into: Doc, page: Int): List<Stroke> {
    require(page in 0 until into.pages)
    val groups = HashMap<String, String>()
    val ids = selected.associate { it.id to uid() }
    var order = into.strokes.maxOfOrNull { it.order } ?: 0L
    return selected.withIndex().sortedWith(compareBy({ it.value.order }, { it.index })).map { (_, s) ->
        s.copy(id = ids.getValue(s.id), page = page, order = ++order, group = s.group?.let { groups.getOrPut(it) { uid() } },
            link = relink(s.link, ids, emptyMap()))
    }
}

/** A link between two things that were copied together follows the copies; any other link is kept. */
private fun relink(link: String?, strokes: Map<String, String>, excerpts: Map<String, String>): String? {
    link ?: return null
    strokes.entries.firstOrNull { link == "folio://stroke/${it.key}" }?.let { return "folio://stroke/${it.value}" }
    excerpts.entries.firstOrNull { link == "folio://excerpt/${it.key}" }?.let { return "folio://excerpt/${it.value}" }
    return link
}

/**
 * Copied ink that links to a stroke or passage of its own document which the destination no longer has.
 * Such a link would point at nothing, or at something else, after the copy.
 */
fun ambiguousLinks(ink: List<Stroke>, source: Doc, destination: Doc): List<Stroke> {
    val inSource = source.strokes.mapTo(HashSet()) { "folio://stroke/${it.id}" } +
        source.excerpts.map { "folio://excerpt/${it.id}" }
    val inDestination = destination.strokes.mapTo(HashSet()) { "folio://stroke/${it.id}" } +
        destination.excerpts.map { "folio://excerpt/${it.id}" }
    return ink.filter { s -> s.link != null && s.link in inSource && s.link !in inDestination }
}

/**
 * A separate document holding an earlier version, for "Restore as copy". Everything gets a new name so
 * links and backlinks never confuse the two; privacy is never relaxed below the current document's.
 */
fun Doc.restoredCopy(current: Doc?, title: String): Doc {
    val groups = HashMap<String, String>()
    val fresh = uid()
    val strokeIds = strokes.associate { it.id to uid() }
    val excerptIds = excerpts.associate { it.id to uid() }
    // The copy's own links, in its ink and in its text, point at the copy's own renamed parts.
    var body = text
    for ((old, new) in excerptIds) body = body.replace("folio://excerpt/$old", "folio://excerpt/$new")
    for ((old, new) in strokeIds) body = body.replace("folio://stroke/$old", "folio://stroke/$new")
    body = body.replace("folio://doc/$id", "folio://doc/$fresh")
    return copy(
        id = fresh, title = title, deleted = false, pinned = false, pageIds = emptyList(), text = body,
        localOnly = localOnly || current?.localOnly == true,
        strokes = strokes.map { s ->
            s.copy(id = strokeIds.getValue(s.id), group = s.group?.let { groups.getOrPut(it) { uid() } },
                link = relink(s.link, strokeIds, excerptIds))
        },
        excerpts = excerpts.map { e ->
            e.copy(id = excerptIds.getValue(e.id), sourceId = if (e.sourceId == id) fresh else e.sourceId)
        }
    )
}
