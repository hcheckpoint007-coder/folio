package folio.compute

import folio.Stroke
import folio.Tool

private class Span(s: Stroke) {
    private val xs = s.samples.map { it.x * s.scale + s.dx }; private val ys = s.samples.map { it.y * s.scale + s.dy }
    val left = xs.min(); val right = xs.max(); val top = ys.min(); val bottom = ys.max(); val wide = right - left; val tall = bottom - top; val middle = (top + bottom) / 2
}

/** Two short level lines, one over the other: an = sign, drawn by hand. It decides only whether calculating is offered. */
fun looksLikeSum(ink: List<Stroke>): Boolean {
    if (ink.any { it.transcript.isNotBlank() && runCatching { Formula.read(it.transcript) }.isSuccess }) return true
    val spans = ink.filter { it.tool != Tool.HIGHLIGHTER && it.samples.size > 1 }.takeIf { it.size in 4..400 }?.map(::Span) ?: return false
    val all = spans.maxOf { it.right } - spans.minOf { it.left }; val tall = spans.maxOf { it.bottom } - spans.minOf { it.top }
    val level = spans.filter { it.wide > 4f && it.tall < it.wide * .4f && it.wide < all * .4f }
    return level.any { a -> level.any { b -> b !== a && b.middle > a.middle && b.middle - a.middle in a.wide * .12f..maxOf(a.wide * 1.3f, 6f) && b.middle - a.middle < tall * .8f && a.wide / b.wide in .5f..2f && minOf(a.right, b.right) - maxOf(a.left, b.left) > minOf(a.wide, b.wide) * .6f &&
        // Nothing crosses between the two, as it does in an F or an E.
        spans.none { it !== a && it !== b && it.left < minOf(a.right, b.right) && it.right > maxOf(a.left, b.left) && it.top < b.middle && it.bottom > a.middle } } }
}

/** Writing on the same line that is not part of what was chosen, so that half a sum is not taken for a whole one. */
fun besideInk(chosen: List<Stroke>, all: List<Stroke>): List<Stroke> {
    if (chosen.isEmpty()) return emptyList()
    val ids = chosen.mapTo(hashSetOf()) { it.id }; val mine = chosen.filter { it.samples.isNotEmpty() }.map(::Span); if (mine.isEmpty()) return emptyList()
    val left = mine.minOf { it.left }; val right = mine.maxOf { it.right }; val top = mine.minOf { it.top }; val bottom = mine.maxOf { it.bottom }; val tall = maxOf(bottom - top, 8f)
    return all.filter { s -> s.page == chosen[0].page && s.id !in ids && s.tool != Tool.HIGHLIGHTER && s.samples.isNotEmpty() && Span(s).let { it.middle in top..bottom && it.tall < tall * 2 && it.right > left - tall * 2.2f && it.left < right + tall * 2.2f } }
}
