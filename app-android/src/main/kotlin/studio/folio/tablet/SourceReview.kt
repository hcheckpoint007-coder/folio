package studio.folio.tablet

import android.app.AlertDialog
import android.graphics.Typeface
import android.text.TextUtils
import android.view.View
import folio.*
import folio.research.Anchor
import folio.research.CitationCheck
import folio.research.LinkKind
import folio.research.QuoteMatch
import folio.research.bibtex
import folio.research.portableMarkdown
import folio.research.reviewSources

/**
 * Draft source review. Works offline with no provider. Link validity, quotation wording and
 * support are reported separately, and support is always left to the writer.
 */
internal fun MainActivity.sourceReview() = saved {
    val draft = doc
    if (draft.text.isBlank()) { notice("Write or insert citations first."); return@saved }
    work({ reviewSources(draft, store.list()) }) { review ->
        lateinit var popup: AlertDialog
        val box = column()
        val parts = buildList {
            add(resources.getQuantityString(R.plurals.review_citations, review.checks.size, review.checks.size))
            add("${review.valid} anchors valid")
            if (review.missing > 0) add("${review.missing} missing")
            if (review.changed > 0) add("${review.changed} changed or moved")
            if (review.differing > 0) add("${review.differing} quotations differ")
            if (review.incomplete > 0) add("${review.incomplete} with incomplete details")
            if (review.uncited.isNotEmpty()) add("${review.uncited.size} sentences to check")
        }
        box.mount(label(parts.joinToString(" · "), 15, colors.ink), FILL)
        box.mount(label(getString(R.string.review_support_note), 13, colors.soft).apply {
            setPadding(0, dp(6), 0, dp(10))
        }, FILL)
        fun current(): Boolean = (doc.id == draft.id && doc.text == draft.text).also {
            if (!it) notice(getString(R.string.review_stale))
        }
        val attention = review.checks.filter { attention(it) }
        val fine = review.checks - attention.toSet()
        fun section(title: String, items: List<CitationCheck>) {
            if (items.isEmpty()) return
            box.mount(label(title, 13, colors.soft).apply {
                isAccessibilityHeading = true
                setPadding(0, dp(14), 0, dp(4))
            }, FILL)
            for (check in items) box.mount(checkView(check) {
                val actions = mutableListOf<Pair<String, () -> Unit>>()
                actions += "Show in draft" to { if (current()) { popup.dismiss(); locateText(check.link.start, check.link.end) } }
                val source = check.source
                val e = check.excerpt
                if (source != null && e != null && check.anchor != Anchor.IN_TRASH) {
                    actions += (if (check.anchor == Anchor.VALID) "Open passage" else "Reattach passage") to {
                        popup.dismiss()
                        if (check.anchor == Anchor.VALID) openCited(source, e) else openPassage(source, e)
                    }
                    actions += "Passage details" to { passageDetails(source, e) }
                } else if (source != null && check.link.kind == LinkKind.DOC && !source.deleted) {
                    actions += "Open document" to { popup.dismiss(); open(source) }
                }
                if (check.anchor == Anchor.IN_TRASH) actions += "Open Library to restore" to { popup.dismiss(); library() }
                for ((other, passage) in check.opposing)
                    actions += "Opposing · ${other.title} · p. ${passage.label}" to { passageDetails(other, passage) }
                choices(check.link.caption.ifBlank { "Citation" }, actions)
            }, FILL)
        }
        section("Needs attention", attention)
        section("Anchors valid · support still to judge", fine)
        if (review.uncited.isNotEmpty()) {
            box.mount(label(getString(R.string.review_uncited), 13, colors.soft).apply {
                isAccessibilityHeading = true
                setPadding(0, dp(14), 0, dp(4))
            }, FILL)
            for (sentence in review.uncited) box.mount(label(sentence.text, 15, colors.ink).apply {
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(8), dp(8), dp(8), dp(8))
                minHeight = dp(48)
                contentDescription = "Uncited sentence: ${sentence.text}. Show in draft"
                clickable { if (current()) { popup.dismiss(); locateText(sentence.start, sentence.end) } }
            }, FILL)
        }
        if (review.checks.isEmpty() && review.uncited.isEmpty())
            box.mount(label("No citations yet. Use Insert to cite a passage.", 15, colors.soft), FILL)
        popup = dialog(getString(R.string.review_title), box)
    }
}

private fun attention(c: CitationCheck) = c.anchor != Anchor.VALID || c.quote == QuoteMatch.DIFFERS ||
    c.metadataGaps.isNotEmpty() || c.privateInShared || c.opposing.isNotEmpty() ||
    c.excerpt?.let { it.role != "Support" } == true

private fun MainActivity.checkView(c: CitationCheck, open: () -> Unit): View {
    val item = column().apply { setPadding(dp(8), dp(8), dp(8), dp(10)) }
    val title = listOfNotNull(c.link.caption.ifBlank { null }, c.source?.title?.takeIf { it != c.link.caption })
        .joinToString(" · ").ifBlank { "Citation" }
    item.mount(label(title, 15, colors.ink).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }, FILL)
    fun line(text: String, shade: Int) = item.mount(label(text, 13, shade).apply { setPadding(0, dp(2), 0, 0) }, FILL)
    // Three separate checks, never merged into one verdict.
    line("Link · ${c.anchor.title}", if (c.anchor == Anchor.VALID) colors.success else colors.warn)
    if (c.link.kind == LinkKind.EXCERPT) line("Wording · ${c.quote.title}", if (c.quote == QuoteMatch.DIFFERS) colors.warn else colors.soft)
    if (c.quote == QuoteMatch.DIFFERS) line("In draft: “${c.draftQuote.take(240)}”", colors.warn)
    c.excerpt?.let { e ->
        if (e.quote.isNotBlank()) item.mount(label("“${e.quote.take(400)}”", 15, colors.ink, true).apply {
            setPadding(0, dp(6), 0, dp(4))
            setTextIsSelectable(false)
        }, FILL)
        if (e.role != "Support") line("Passage marked ${e.role}", colors.warn)
    }
    line("Support · for you to judge", colors.soft)
    if (c.metadataGaps.isNotEmpty()) line("Missing ${c.metadataGaps.joinToString(", ")}", colors.warn)
    if (c.privateInShared) line("Private source cited in a shared draft", colors.warn)
    if (c.opposing.isNotEmpty()) line(resources.getQuantityString(R.plurals.review_opposing, c.opposing.size, c.opposing.size), colors.warn)
    item.minimumHeight = dp(48)
    item.clickable { open() }
    item.contentDescription = listOf(title, c.anchor.title, c.quote.title,
        if (c.opposing.isEmpty()) "" else "${c.opposing.size} opposing passages").filter { it.isNotBlank() }.joinToString(". ")
    return item
}

/** Preview of a Portable Markdown copy: what is cited, what is missing, then export. */
internal fun MainActivity.portableExport(source: Doc) = saved {
    work({ portableMarkdown(source, store.list()) }) { result ->
        val box = column()
        box.mount(label(resources.getQuantityString(R.plurals.portable_references, result.references.size, result.references.size),
            15, colors.ink), FILL)
        val unresolved = result.issues.filter { it.problem.unresolved }
        if (unresolved.isNotEmpty()) {
            box.mount(label(resources.getQuantityString(R.plurals.portable_unresolved, unresolved.size, unresolved.size),
                14, colors.warn).apply { setPadding(0, dp(8), 0, dp(2)) }, FILL)
            for (issue in unresolved) box.mount(label("${issue.problem.title} · ${issue.caption}", 13, colors.warn), FILL)
        }
        val notes = result.issues.filter { !it.problem.unresolved }.distinctBy { it.problem to it.caption }
        if (notes.isNotEmpty()) {
            box.mount(label("Notes", 13, colors.soft).apply { setPadding(0, dp(10), 0, dp(2)); isAccessibilityHeading = true }, FILL)
            for (issue in notes) box.mount(label(listOf(issue.problem.title, issue.caption, issue.detail)
                .filter { it.isNotBlank() }.joinToString(" · "), 13, colors.soft), FILL)
        }
        if (result.references.isNotEmpty()) {
            box.mount(label("References", 13, colors.soft).apply { setPadding(0, dp(10), 0, dp(2)); isAccessibilityHeading = true }, FILL)
            box.mount(label(result.references.joinToString("\n") { "${it.number}. ${it.entry}" }, 13, colors.ink).apply {
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
            }, FILL)
        }
        box.mount(label(getString(R.string.portable_note), 13, colors.soft).apply { setPadding(0, dp(10), 0, 0) }, FILL)
        dialog(getString(R.string.portable_title), box,
            getString(if (result.complete) R.string.portable_export else R.string.portable_export_incomplete)) {
            val bytes = result.markdown.toByteArray(Charsets.UTF_8)
            export("text/markdown", "${source.title} (portable).md") { it.write(bytes) }
        }
    }
}

/** BibTeX for the sources the draft cites, when their details are adequate. */
internal fun MainActivity.bibtexExport(source: Doc) = saved {
    work({ bibtex(portableMarkdown(source, store.list()).references.map { it.source }) }) { bib ->
        if (bib.keys.isEmpty()) {
            notice(if (bib.skipped.isEmpty()) "This draft cites no sources yet." else "Add a title and author or year to the cited sources first.")
            return@work
        }
        val box = column()
        box.mount(label(resources.getQuantityString(R.plurals.bibtex_records, bib.keys.size, bib.keys.size), 15, colors.ink), FILL)
        if (bib.skipped.isNotEmpty()) box.mount(label("Skipped for missing details: " +
            bib.skipped.joinToString(", ") { it.title.ifBlank { "Untitled" } }, 13, colors.warn), FILL)
        box.mount(label(bib.text.take(1200), 12, colors.ink).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(0, dp(8), 0, 0)
        }, FILL)
        dialog(getString(R.string.bibtex_title), box, getString(R.string.portable_export)) {
            val bytes = bib.text.toByteArray(Charsets.UTF_8)
            export("application/x-bibtex", "${source.title}.bib") { it.write(bytes) }
        }
    }
}
