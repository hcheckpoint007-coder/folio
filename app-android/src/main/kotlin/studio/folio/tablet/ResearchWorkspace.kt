package studio.folio.tablet

import folio.research.withoutHeld
import android.view.View
import androidx.core.content.edit
import folio.Doc
import folio.Kind
import folio.research.space
import folio.research.ResearchTemplate
import folio.research.ReviewItem
import folio.research.ReviewKind
import folio.research.reviewQueue

/** F5: research templates, offered from the create menu. Plain text, fresh ids, links only to real documents. */
internal fun MainActivity.researchTemplates() {
    val project = doc.project.ifBlank { "Inbox" }
    val local = store.isProtected(project) || doc.localOnly
    choices("Start from a template", ResearchTemplate.entries.map { t ->
        t.title to {
            when (t) {
                ResearchTemplate.COMPARISON -> {
                    val claims = store.list().filter { it.project == project && it.kind == Kind.PDF }.flatMap { it.excerpts.map { e -> e.claim.trim() } }
                        .filter { it.isNotEmpty() }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
                    val claim = field("Claim to compare", claims.firstOrNull().orEmpty()).apply { contentDescription = "Claim to compare" }
                    val box = column().apply { mount(claim, FILL)
                        if (claims.isNotEmpty()) mount(label("Claims in this project: " + claims.take(6).joinToString(", "), 13, colors.soft), FILL) }
                    dialog("Comparison", box, "Create") { make(t.create(project, local, claim = claim.text.toString(), projectDocs = store.list().withoutHeld().filter { it.project == project })) }
                }
                ResearchTemplate.PAPER_REVIEW -> make(t.create(project, local, paper = doc.takeIf { it.kind == Kind.PDF }))
                ResearchTemplate.DRAFT_OUTLINE -> make(t.create(project, local))
            }
        }
    })
}

private fun MainActivity.make(next: Doc) {
    work({ store.save(next).doc }, failure = { notice("Could not create it. Nothing was added.") }) { open(it) }
}

private const val RESOLVED = "review.resolved"

/** F5: open questions, uncited claims and conflicting evidence in this project; each opens where it is. */
internal fun MainActivity.reviewQueuePanel() {
    val project = doc.project.ifBlank { "Inbox" }
    val box = column()
    val undo = row()
    val list = column()
    box.mount(undo, FILL); box.mount(list, FILL)
    var dialogRef: android.app.AlertDialog? = null
    fun resolved() = prefs.getStringSet(RESOLVED, emptySet()).orEmpty()
    fun fill() {
        list.removeAllViews()
        work({ reviewQueue(store.list().withoutHeld().filter { it.project == project }, resolved()) }, failure = { notice("Could not read the project.") }) { items ->
            if (items.isEmpty()) list.mount(label("Nothing waiting in “$project”.", 14, colors.soft), FILL)
            for ((kind, group) in items.groupBy { it.kind }) {
                list.mount(label("${kind.title}s".replace("Conflicting evidences", "Conflicting evidence"), 13, colors.soft).apply {
                    isAccessibilityHeading = true; setPadding(0, dp(12), 0, dp(4)) }, FILL)
                for (item in group.take(60)) list.mount(reviewRow(item, onOpen = { dialogRef?.dismiss(); go(item) }) {
                    prefs.edit { putStringSet(RESOLVED, resolved() + item.key) }
                    undo.removeAllViews()
                    undo.mount(label("Marked resolved.", 13, colors.soft).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, 0, WRAP, 1f)
                    undo.mount(button("Undo") { prefs.edit { putStringSet(RESOLVED, resolved() - item.key) }; undo.removeAllViews(); fill() })
                    fill()
                }, FILL)
            }
        }
    }
    fill()
    dialogRef = dialog("Review: $project", box)
}

private fun MainActivity.reviewRow(item: ReviewItem, onOpen: () -> Unit, onResolve: () -> Unit): View {
    val entry = column().apply { setPadding(0, dp(4), 0, dp(4)) }
    entry.mount(label(item.text, 15).apply { maxLines = 3; setOnClickListener { onOpen() }; contentDescription = "${item.kind.title}: ${item.text}. Open ${item.doc.title}" }, FILL)
    val actions = row()
    actions.mount(label(item.doc.title, 12, colors.soft).apply { maxLines = 1 }, 0, WRAP, 1f)
    actions.mount(button("Open") { onOpen() })
    actions.mount(button("Resolved") { onResolve() })
    entry.mount(actions, FILL)
    return entry
}

/** Opens a review item where it is: the passage on its page, or the note at the question or claim. */
private fun MainActivity.go(item: ReviewItem) {
    val excerpt = item.excerptId
    if (excerpt != null) follow("folio://excerpt/$excerpt")
    else open(item.doc, offset = item.offset.takeIf { it >= 0 })
}

internal fun resumeKey(project: String) = "resume." + project.trim().lowercase()

/**
 * F5: returns to where work in a project stopped on this device: the last document, the paper that was open
 * beside it at its page, and the caret (restored by the editor). Layout stays in this device's preferences.
 */
internal fun MainActivity.resumeProject() {
    val projects = store.list().map { it.project.ifBlank { "Inbox" } }.distinct()
        .mapNotNull { p -> prefs.getString(resumeKey(p), null)?.let(store::get)?.takeIf { !it.deleted }?.let { p to it } }
    if (projects.isEmpty()) { notice("Nothing to resume yet."); return }
    choices("Resume a project", projects.map { (project, last) ->
        "$project \u00b7 ${last.title}" to { resume(last) }
    })
}

internal fun MainActivity.resume(last: Doc) {
    val paper = prefs.getString("split.${last.id}", null)?.let(store::get)?.takeIf { !it.deleted && it.kind == Kind.PDF }
    val page = paper?.let { prefs.getInt("page.${it.id}", 0).coerceIn(0, it.pages - 1) } ?: 0
    open(last, withPaper = paper, at = page)
}

/** Two panes need this much width; a narrower screen shows one view at a time and switches between them. */
internal const val TWO_PANES = 650

/**
 * On a narrow screen, the other half of a note and its paper: its title and how to show it. Each view keeps
 * its own page, zoom and caret, so switching back returns to the same place. Null on a wide screen or without a pair.
 */
internal fun MainActivity.otherView(): Pair<String, () -> Unit>? {
    // A board is the same note as its list.
    if (textMode && doc.space() != null) return if (onBoard) "Show as a list" to { showBoard(false) } else "Show the board" to { showBoard(true) }
    if (resources.configuration.screenWidthDp >= TWO_PANES) return null
    val here = doc
    split?.let { paper ->
        return paper.title to {
            // "pair" remembers which note the paper was opened from, on this device only.
            prefs.edit { putString("pair.${paper.id}", here.id) }
            rememberCursor()
            open(paper, target = prefs.getInt("page.${paper.id}", splitNumber))
        }
    }
    if (here.kind != Kind.PDF) return null
    val note = prefs.getString("pair.${here.id}", null)?.let(store::get)?.takeIf { !it.deleted } ?: return null
    return note.title to { open(note, withPaper = here, at = page) }
}

internal fun MainActivity.viewSwitch(title: String, show: () -> Unit): View = button("\u21c4  ${title.ifBlank { "Untitled" }}") { show() }.apply {
    maxLines = 1
    ellipsize = android.text.TextUtils.TruncateAt.END
    contentDescription = "Show ${title.ifBlank { "Untitled" }}"
}
