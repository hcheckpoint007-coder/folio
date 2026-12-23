package studio.folio.tablet

import android.view.View
import folio.Doc
import folio.Kind
import folio.research.Reattachment
import folio.research.VersionKind
import folio.research.citedPassages
import folio.research.linkVersions
import folio.research.reattach
import folio.research.unlinkVersions
import folio.research.versions

/** F3: other versions of the open paper, by DOI, arXiv id or a link the person made; never by title. */
internal fun MainActivity.paperVersions() {
    val paper = doc
    if (paper.kind != Kind.PDF) return
    val box = column()
    val status = label("", 13, colors.soft).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    work({
        val all = store.list()
        versions(paper, all) { store.isProtected(it.project) || it.localOnly } to citedPassages(paper, all).filter { it.citedIn.isNotEmpty() }
    }, failure = { notice("Could not read the library.") }) { (found, cited) ->
        if (found.isEmpty()) box.mount(label("No other version in this library. Versions are matched by DOI or arXiv id, or linked by you; never by title.", 14, colors.soft), FILL)
        for (v in found) {
            box.mount(label(v.other.title, 16).apply { setPadding(0, dp(10), 0, 0) }, FILL)
            box.mount(label("${v.kind.title} · ${v.reason}", 13, colors.soft), FILL)
            for (d in v.differences) box.mount(label("${d.field}: ${d.here.ifBlank { "—" }} → ${d.there.ifBlank { "—" }}", 12, colors.soft), FILL)
            val actions = row()
            actions.mount(button("Open") { open(v.other) })
            if (cited.isNotEmpty() && v.kind != VersionKind.IDENTICAL) actions.mount(button("Move ${if (cited.size == 1) "citation" else "${cited.size} citations"} here") {
                moveCitations(paper, v.other, cited.map { it.excerpt }, status)
            })
            if (v.kind == VersionKind.LINKED) actions.mount(button("Unlink") {
                work({ store.get(paper.id)?.let { now -> store.save(unlinkVersions(now), now) } }, failure = { notice("Could not unlink them.") }) {
                    status.text = "Unlinked. Both papers and their highlights stay."; refresh()
                }
            })
            box.mount(actions, FILL)
        }
        if (cited.isNotEmpty()) box.mount(label("Cited: " + cited.joinToString("; ") { c -> "p. ${c.excerpt.label} in " + c.citedIn.joinToString(", ") { it.title } }, 13, colors.soft)
            .apply { setPadding(0, dp(10), 0, 0) }, FILL)
        box.mount(button("Link a paper as a version…") { linkVersionTo(paper) }, FILL)
        box.mount(status, FILL)
    }
    dialog("Versions of this paper", box)
}

private fun MainActivity.moveCitations(from: Doc, to: Doc, passages: List<folio.Excerpt>, status: android.widget.TextView) {
    work({
        var moved = 0; val left = ArrayList<String>()
        for (passage in passages) {
            val all = store.list()
            val target = store.get(to.id) ?: break
            when (val r = reattach(passage, from, target, all)) {
                is Reattachment.Unresolved -> left += "p. ${passage.label}: ${r.reason}"
                is Reattachment.Moved -> {
                    // The passage and every draft that cites it move together, or none of them does.
                    try { store.save(listOf(r.target to target) + r.drafts.mapNotNull { d -> store.get(d.id)?.let { d to it } }); moved++ }
                    catch (e: Exception) { left += "p. ${passage.label}: it could not be saved, so it stays where it was." }
                }
            }
        }
        (if (moved > 0) "Moved $moved to “${to.title}”. " else "") + left.joinToString(" ")
    }, failure = { notice("Could not finish. Look at the paper’s citations to see which were moved.") }) { done -> status.text = done; refresh() }
}

private fun MainActivity.linkVersionTo(paper: Doc) {
    val others = store.list().filter { it.kind == Kind.PDF && it.id != paper.id && !it.deleted }
    if (others.isEmpty()) { notice("No other paper to link."); return }
    choices("Link as a version", others.take(40).map { other ->
        other.title to {
            val (a, b) = linkVersions(store.get(paper.id) ?: paper, other)
            work({ store.save(b, other); store.save(a, store.get(a.id)!!) }, failure = { notice("Could not link them.") }) { notice("Linked as versions") }
        }
    })
}
