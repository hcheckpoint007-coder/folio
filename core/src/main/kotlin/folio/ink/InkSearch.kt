package folio.ink

import folio.Doc
import folio.Stroke
import folio.Tool

/**
 * Where a search found handwriting. Only identifiers travel in a result: the strokes, their page and
 * their place are read again from the open revision when the person taps, so a move, an erase or a
 * newer copy from another device is never shown from a stale picture.
 */
enum class InkSource {
    /** A reviewed transcript whose whole selection this device recorded when it was saved. */
    REVIEWED_GROUP,
    /** A reviewed transcript saved on its first stroke only, by an earlier release or another device. */
    REVIEWED_ANCHOR,
    /** An automatic, unreviewed reading kept only on this device. */
    RECOGNIZED
}

data class InkTarget(val anchor: String, val strokes: List<String>, val page: Int, val source: InkSource)

data class InkMatch(val target: InkTarget, val text: String)

/** The strokes a reviewed transcript covered, recorded locally when this device saved it. */
data class Membership(val anchor: String, val transcript: String, val members: List<String>)

/** An automatic reading of one line of ink. Valid only while every stroke still has its fingerprint. */
data class RecognizedLine(
    val doc: String, val revision: String, val page: Int, val strokes: List<String>,
    val fingerprints: List<String>, val recognizer: String, val text: String
) {
    init { require(strokes.size == fingerprints.size && strokes.isNotEmpty()) }
    /** Identifies the same ink read by the same recognizer, whichever revision it was read in. */
    val key: String get() = recognizer + "|" + fingerprints.joinToString(",")
}

/**
 * Changes whenever the stroke is redrawn, erased in part, moved, scaled, recolored into a highlighter or
 * moved to another page. Ink that is merely saved again keeps its fingerprint.
 */
/** True while every stroke this reading covers is still in `doc` exactly as it was read. */
fun RecognizedLine.currentIn(doc: folio.Doc): Boolean {
    val now = doc.strokes.associateBy { it.id }
    return strokes.indices.all { i -> now[strokes[i]]?.fingerprint() == fingerprints[i] }
}

fun Stroke.fingerprint(): String {
    var h = -3750763034362895579L
    fun mix(v: Long) { h = (h xor v) * 1099511628211L }
    mix(page.toLong()); mix(tool.ordinal.toLong())
    mix(dx.toRawBits().toLong()); mix(dy.toRawBits().toLong()); mix(scale.toRawBits().toLong())
    mix(samples.size.toLong())
    for (p in samples) { mix(p.x.toRawBits().toLong()); mix(p.y.toRawBits().toLong()) }
    return id + ":" + h.toULong().toString(36)
}

private fun String.containsAll(terms: List<String>) = terms.all { contains(it, ignoreCase = true) }
private fun String.containsAny(terms: List<String>) = terms.any { contains(it, ignoreCase = true) }

/** Lines whose strokes are all present and unchanged in this document. Everything else is stale. */
fun Doc.current(lines: List<RecognizedLine>): List<RecognizedLine> {
    if (lines.isEmpty() || deleted) return emptyList()
    val byId = strokes.associateBy { it.id }
    return lines.filter { line ->
        line.doc == id && line.strokes.indices.all { i ->
            byId[line.strokes[i]]?.let { it.fingerprint() == line.fingerprints[i] } == true
        }
    }
}

/**
 * Every place the terms occur in handwriting, in page order. Reviewed transcripts come first in
 * authority: an automatic line that shares any stroke with reviewed ink is never offered.
 */
fun Doc.inkMatches(
    terms: List<String>,
    memberships: Map<String, Membership> = emptyMap(),
    recognized: List<RecognizedLine> = emptyList()
): List<InkMatch> {
    if (terms.isEmpty() || deleted) return emptyList()
    val byId = strokes.associateBy { it.id }
    val reviewed = strokes.filter { it.transcript.isNotBlank() }
    val strict = reviewed.filter { it.transcript.containsAll(terms) }
    val found = strict.ifEmpty { reviewed.filter { it.transcript.containsAny(terms) } }
    val manual = HashSet<String>()
    for (s in reviewed) {
        manual += s.id
        val m = memberships[s.id]
        if (m != null && m.transcript == s.transcript) manual += m.members
    }
    val matches = ArrayList<InkMatch>()
    for (s in found) {
        val m = memberships[s.id]?.takeIf { it.transcript == s.transcript }
        val target = if (m == null) InkTarget(s.id, listOf(s.id), s.page, InkSource.REVIEWED_ANCHOR) else {
            val members = (listOf(s.id) + m.members).distinct().filter { byId[it]?.page == s.page }
            InkTarget(s.id, members, s.page, InkSource.REVIEWED_GROUP)
        }
        matches += InkMatch(target, s.transcript)
    }
    for (line in current(recognized)) {
        if (line.strokes.any { it in manual } || !line.text.containsAll(terms)) continue
        matches += InkMatch(InkTarget(line.strokes.first(), line.strokes, line.page, InkSource.RECOGNIZED), line.text)
    }
    val rank = strokes.withIndex().associate { (i, s) -> s.id to (s.order to i) }
    return matches.distinctBy { it.target.strokes.toSet() }.sortedWith(
        compareBy<InkMatch> { it.target.page }.thenBy { m ->
            m.target.strokes.mapNotNull { rank[it]?.first }.minOrNull() ?: Long.MAX_VALUE
        }.thenBy { m -> m.target.strokes.mapNotNull { rank[it]?.second }.minOrNull() ?: Int.MAX_VALUE })
}

/** What a target names in this revision. Empty when the ink has gone: never substitute other ink. */
data class Resolved(val page: Int, val strokes: List<Stroke>, val partial: Boolean)

fun Doc.resolve(target: InkTarget): Resolved? {
    if (deleted) return null
    val wanted = target.strokes.toHashSet()
    val present = strokes.filter { it.id in wanted }
    if (present.isEmpty()) return null
    val page = (present.firstOrNull { it.id == target.anchor } ?: present.first()).page
    val shown = present.filter { it.page == page }
    if (page !in 0 until pages) return null
    return Resolved(page, shown, shown.size < target.strokes.size)
}

/**
 * Lines of ink an automatic reader may index on one page: transformed geometry, writing order within
 * a line, no highlighter-only marks and nothing a person already transcribed.
 */
fun Doc.indexableLines(page: Int, covered: Set<String>, maxStrokes: Int = 500, maxSamples: Long = 100_000): List<List<Stroke>> {
    val ink = strokes.filter { it.page == page && it.tool != Tool.HIGHLIGHTER && it.samples.isNotEmpty() && it.id !in covered }
    if (ink.isEmpty()) return emptyList()
    return HandwritingLines.split(ink, maxLines = 64, maxStrokes = 20_000).filter { line ->
        line.size <= maxStrokes && line.sumOf { it.samples.size.toLong() } <= maxSamples
    }
}

/** Strokes whose reading belongs to a person: reviewed anchors and the selections recorded with them. */
fun Doc.reviewedInk(memberships: Map<String, Membership>): Set<String> {
    val ids = HashSet<String>()
    for (s in strokes) if (s.transcript.isNotBlank()) {
        ids += s.id
        memberships[s.id]?.takeIf { it.transcript == s.transcript }?.let { ids += it.members }
    }
    return ids
}
