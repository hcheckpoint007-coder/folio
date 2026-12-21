package folio.assistant

import folio.research.withoutHeld

import folio.Doc
import folio.Excerpt
import java.text.Normalizer
import java.util.Locale

const val MEMORY = "project-memory"
const val GENERATED = "generated"
const val QUEUE = "reading-queue"

data class SourceChoice(val source: Doc, val passage: Excerpt, val score: Int)

private val word = Regex("[\\p{L}\\p{M}\\p{Nd}]+")
private fun tokens(value: String) = word.findAll(Normalizer.normalize(value, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT)).map { it.value }.filter { it.length > 1 }.take(512).toSet()

/** Never expands a request by itself. The UI shows candidates and the user selects each one. */
fun sourceChoices(origin: Doc, library: List<Doc>, query: String): List<SourceChoice> {
    if (origin.deleted || origin.localOnly) return emptyList()
    val terms = tokens(query)
    return library.withoutHeld().asSequence().filter {
        !it.deleted && !it.localOnly && it.project == origin.project && it.pdfHash != null
    }.flatMap { d ->
        d.excerpts.asSequence().filter {
            it.sourceId == d.id && it.hash == d.pdfHash && it.page in 0 until d.pages &&
                it.rects.isNotEmpty() && it.quote.isNotBlank()
        }.map { e ->
            val match = tokens(e.quote + " " + e.claim + " " + e.comment)
            SourceChoice(d, e, terms.count { it in match })
        }
    }.filter { terms.isEmpty() || it.score > 0 }
        .sortedWith(compareByDescending<SourceChoice> { it.score }.thenBy { it.passage.id })
        .take(100).toList()
}

fun projectNotes(origin: Doc, library: List<Doc>, tag: String): List<Doc> =
    if (origin.localOnly || origin.deleted) emptyList() else library.filter {
        it.project == origin.project && tag in it.tags && !it.localOnly && !it.deleted &&
            (tag != MEMORY || GENERATED !in it.tags)
    }

fun Doc.linkAnswer(ids: Set<String>, answer: Doc): Doc {
    require(!deleted && answer.project == project && GENERATED in answer.tags && !answer.deleted)
    require(ids.isNotEmpty() && strokes.count { it.id in ids && it.link == null } == ids.size)
    return copy(strokes = strokes.map {
        if (it.id in ids) it.copy(link = "folio://doc/${answer.id}") else it
    })
}

/** Device-session opt-in. The timer only offers a review. There is no network path here. */
class ReviewGate(private val cooldownMs: Long = 60_000) {
    private var enabledFor: String? = null
    private var previous: Long? = null
    fun enabled(id: String) = enabledFor == id
    fun enable(id: String?) { enabledFor = id; previous = null }
    fun offer(id: String, nowMs: Long): Boolean {
        if (!enabled(id) || previous?.let { nowMs - it < cooldownMs } == true) return false
        previous = nowMs
        return true
    }
}
