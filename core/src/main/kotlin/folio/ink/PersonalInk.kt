package folio.ink

import folio.Doc
import folio.Stroke
import folio.Tool
import kotlin.math.*

/**
 * Match a single connected word to reviewed examples in this document only.
 * Short, bounded trajectories keep matching independent of compositor frame rate.
 * No secondary database, network calls or background learning.
 */
object PersonalInk {
    private const val N = 48
    private const val BAND = 7
    private const val LIMIT = 0.128
    private data class P(val x: Double, val y: Double)
    private data class Shape(val path: List<P>, val ratio: Double)
    // (x + k*y, y - k*x) rotates by -atan(k) and uniformly scales the
    // result. Normalization cancels that scale. Arc-length fractions stay
    // the same, so no rotated copies of the raw stylus samples are needed.
    private fun shape(stroke: Stroke, slope: Double = 0.0): Shape? {
        val samples = stroke.samples
        if (stroke.tool == Tool.HIGHLIGHTER || samples.size !in 8..4096) return null
        val left = samples.minOf { it.x + slope * it.y }
        val top = samples.minOf { it.y - slope * it.x }
        val w = samples.maxOf { it.x + slope * it.y } - left
        val h = samples.maxOf { it.y - slope * it.x } - top
        if (w < 1e-4 || h < 1e-4 || w/h !in 0.1..28.0) return null
        val lengths = DoubleArray(samples.size)
        for (i in 1 until samples.size) {
            val a = samples[i-1]
            val b = samples[i]
            lengths[i] = lengths[i-1] + hypot(a.x.toDouble()-b.x,a.y.toDouble()-b.y)
        }
        var i = 1
        val points = List(N) { n ->
            val d = n.toDouble()/(N-1)*lengths.last()
            while (i < lengths.lastIndex && lengths[i] < d) i++
            val a = samples[i-1]
            val b = samples[i]
            val t = (d-lengths[i-1]) / max(1e-9,lengths[i]-lengths[i-1])
            val x = a.x + t * (b.x.toDouble() - a.x)
            val y = a.y + t * (b.y.toDouble() - a.y)
            P((x + slope*y - left)/w, (y - slope*x - top)/h)
        }
        return Shape(points,w/h)
    }

    private fun distance(a: Shape,b: Shape, limit: Double): Double {
        val ratio = abs(ln(a.ratio/b.ratio))
        val available = limit - ratio*0.1
        if (ratio > 0.7 || available <= 0) return Double.POSITIVE_INFINITY
        val budget = available*available*N
        var prev = DoubleArray(N+1) { Double.POSITIVE_INFINITY }
        var row = prev.copyOf()
        prev[0]=0.0
        for (i in 1..N) {
            val p = a.path[i-1]
            row.fill(Double.POSITIVE_INFINITY)
            var best = Double.POSITIVE_INFINITY
            for (j in max(1,i-BAND)..min(N,i+BAND)) {
                val q=b.path[j-1]
                val x=p.x-q.x
                val y=p.y-q.y
                row[j] = x*x + y*y + minOf(prev[j-1], min(prev[j],row[j-1]) + 0.002)
                best = min(best, row[j])
            }
            // Every remaining path must pass this row and costs never decrease.
            if (best > budget) return Double.POSITIVE_INFINITY
            val swap=prev; prev=row; row=swap
        }
        return sqrt(prev[N]/N) + ratio*0.1
    }

    /** Return alternatives for the correction field, never automatically write a guess. */
    fun suggest(doc: Doc, selection: List<Stroke>): List<String> {
        if (doc.deleted || selection.size !in 1..32) return emptyList()
        val sample = selection.filter { it.tool != Tool.HIGHLIGHTER }.singleOrNull() ?: return emptyList()
        val query = shape(sample) ?: return emptyList()
        // Baseline drift is most visible on long words. Try only small
        // rotations of the query, preserving stroke direction and order.
        val adjusted = if (query.ratio < 1.0) emptyList() else
            listOf(-0.08, 0.08, -0.16, 0.16).mapNotNull { slope ->
                shape(sample, slope)?.let { it to 0.06 * abs(slope) }
            }
        val scores = mutableMapOf<String,Double>()
        val seen = hashSetOf<String>()
        for (stroke in doc.strokes.asReversed()) {
            if (stroke.id == sample.id || stroke.group != null || stroke.transcript.length !in 1..80) continue
            val label = stroke.transcript.trim()
            if (label.isBlank() || label.any { it.isWhitespace() || it.isISOControl() }) continue
            if (seen.size >= 256) break
            seen.add(stroke.id)
            val candidate = shape(stroke) ?: continue
            val bound = scores[label] ?: LIMIT
            var score = distance(query,candidate,bound)
            for ((alt, penalty) in adjusted) {
                if (score <= penalty) break
                score = min(score, distance(alt, candidate, min(score, bound) - penalty) + penalty)
            }
            if (score < bound) scores[label]=score
        }
        return scores.entries.sortedBy { it.value }.take(3).map { it.key }
    }
}
