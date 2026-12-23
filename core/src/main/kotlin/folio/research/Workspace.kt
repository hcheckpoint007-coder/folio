package folio.research

import folio.Doc
import folio.Excerpt
import folio.Kind

/**
 * F5: research templates and the review queue. Templates are plain text with fresh ids: no scripts, no
 * personal data, and links only to documents that exist when the note is made. The queue is computed
 * from the notes themselves; nothing is sent anywhere and no AI is involved.
 */
enum class ResearchTemplate(val title: String, val kind: Kind) {
    PAPER_REVIEW("Paper review", Kind.NOTE),
    COMPARISON("Comparison", Kind.NOTE),
    DRAFT_OUTLINE("Draft outline", Kind.DRAFT);

    /**
     * A new document from this template in `project`. A paper review of an open paper links that paper; a
     * comparison of a claim lists the passages in the project that support or contradict it, as citations.
     */
    fun create(project: String, local: Boolean = false, paper: Doc? = null, claim: String = "", projectDocs: List<Doc> = emptyList()): Doc {
        val text = when (this) {
            PAPER_REVIEW -> buildString {
                append("# Review: ${paper?.title?.takeIf { it.isNotBlank() } ?: "Untitled paper"}\n\n")
                append("## Source\n\n").append(paper?.let { docLink(it) } ?: "Which paper, edition and pages.").append("\n\n")
                append("## Question\n\nWhat this paper sets out to answer.\n\n")
                append("## Method\n\nHow the evidence was gathered.\n\n")
                append("## Result\n\nWhat was found, with the passage that says it.\n\n")
                append("## Limitation\n\nWhat the result cannot show.\n\n")
                append("## Next action\n\n- [ ] \n")
            }
            COMPARISON -> buildString {
                val subject = claim.trim().ifBlank { "the claim" }
                append("# Comparison: $subject\n\n")
                // A shared comparison never quotes a private paper.
                val passages = projectDocs.filter { it.kind == Kind.PDF && !it.deleted && (local || !it.localOnly) }
                    .flatMap { d -> d.excerpts.filter { claim.isBlank() || it.claim.equals(claim.trim(), ignoreCase = true) }.map { d to it } }
                val (against, others) = passages.partition { (_, e) -> e.role.equals("Conflict", true) || e.role.equals("Contradicts", true) }
                // A passage that only raises a question supports nothing.
                val (asking, supporting) = others.partition { (_, e) -> e.role.equals("Question", true) }
                fun listed(l: List<Pair<Doc, Excerpt>>) = l.joinToString("\n") { (d, e) -> e.quote.ifBlank { "(no quotation)" }.lines().joinToString("\n") { "> $it".trimEnd() } + "\n\n${citation(d, e)}\n" }
                append("## Supporting\n\n")
                append(if (supporting.isEmpty()) "No passage marked as support yet.\n" else listed(supporting))
                append("\n## Conflicting\n\n")
                append(if (against.isEmpty()) "No passage marked as conflicting yet.\n" else listed(against))
                if (asking.isNotEmpty()) append("\n## Raising a question\n\n").append(listed(asking))
                append("\n## What decides it\n\n")
            }
            DRAFT_OUTLINE -> "# Outline\n\n## Claim\n\nOne sentence the draft argues.\n\n## Evidence\n\nThe passages that support it.\n\n" +
                "## Objection\n\nThe strongest case against it.\n\n## Response\n\nWhy the claim still holds, or how it changes.\n"
        }
        val title = when (this) {
            PAPER_REVIEW -> "Review: ${paper?.title?.takeIf { it.isNotBlank() } ?: "paper"}"
            COMPARISON -> "Comparison: ${claim.trim().ifBlank { "claim" }}"
            DRAFT_OUTLINE -> "Outline"
        }.take(240)
        return Doc(title = title, kind = kind, text = text, project = project.ifBlank { "Inbox" }, localOnly = local)
    }
}

enum class ReviewKind(val title: String) { QUESTION("Open question"), UNCITED("Claim without a citation"), CONFLICT("Conflicting evidence") }

/** One thing waiting for review, with where it is: a document and an offset in its text, or a passage. */
data class ReviewItem(val kind: ReviewKind, val doc: Doc, val text: String, val offset: Int = -1, val excerptId: String? = null) {
    /** Stable across edits elsewhere in the document, so a resolution sticks to the item it was made for. */
    val key: String get() = "${kind.name}:${doc.id}:${excerptId ?: text.trim().lowercase().hashCode()}"
}

private val openTask = Regex("""(?m)^[ \t]*[-*+] \[ ] (.+)$""")
private val question = Regex("""(?m)^(?![ \t]*(?:[-*+] \[[ xX]]|#|>)).*?([^.!?\n]{6,}\?)[ \t]*$""")

/**
 * Open questions (unticked tasks and lines ending in a question mark), assertions in drafts without a
 * citation, and passages that contradict another passage about the same claim, in `docs` minus `resolved`.
 */
fun reviewQueue(docs: List<Doc>, resolved: Set<String> = emptySet()): List<ReviewItem> {
    val live = docs.filter { !it.deleted }
    val items = ArrayList<ReviewItem>()
    for (d in live) {
        if (d.kind == Kind.NOTE || d.kind == Kind.DRAFT || d.kind == Kind.CANVAS) {
            openTask.findAll(d.text).forEach { items += ReviewItem(ReviewKind.QUESTION, d, it.groupValues[1].trim(), it.range.first) }
            question.findAll(d.text).forEach { m -> items += ReviewItem(ReviewKind.QUESTION, d, m.value.trim(), m.range.first) }
        }
        if (d.kind == Kind.DRAFT) uncitedAssertions(d.text).forEach { items += ReviewItem(ReviewKind.UNCITED, d, it.text, it.start) }
    }
    val byClaim = live.filter { it.kind == Kind.PDF }.flatMap { d -> d.excerpts.filter { it.claim.isNotBlank() }.map { d to it } }
        .groupBy { it.second.claim.trim().lowercase() }
    for ((_, group) in byClaim) {
        val roles = group.map { it.second.role.lowercase() }.toSet()
        if (roles.any { it == "conflict" || it == "contradicts" } && roles.any { it == "support" || it == "supports" })
            group.forEach { (d, e) -> items += ReviewItem(ReviewKind.CONFLICT, d, "${e.claim}: ${e.role} — ${e.quote.take(140)}", excerptId = e.id) }
    }
    return items.distinctBy { it.key }.filter { it.key !in resolved }
}
