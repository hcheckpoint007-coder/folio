package studio.folio.tablet

import androidx.core.content.edit
import android.widget.*
import folio.*
import folio.research.ownTag

internal const val QUEUE_TAG = "reading-queue"

internal fun MainActivity.protectWorkspace() = saved {
    val project = doc.project
    work({ store.isProtected(project) }) { protected ->
        if (protected) {
            notice("This project is already local only.")
            return@work
        }
        dialog("Keep “$project” on this tablet?",
            label("This permanent setting applies to all current and future documents in the project, including their history and moved items. It blocks future sync and paired AI. Existing copies elsewhere and manual archives remain readable."),
            "Keep local") {
            saved {
                work({ store.protectProject(project) }) {
                    notice("Project protected on this tablet")
                    refresh()
                }
            }
        }
    }
}

/** About the selection when there is one, otherwise everything AI can do here. */
internal fun MainActivity.askAi() {
    if(textMode && editor?.let { it.selectionStart!=it.selectionEnd }==true) askText(true)
    else if(!textMode && sheet.selected.isNotEmpty()) askSelection(doc.strokes.filter { it.id in sheet.selected })
    else aiStudio()
}

internal fun MainActivity.more() {
    val actions = mutableListOf<Pair<String, () -> Unit>>()
    actions.add("Settings" to { folioSettings() })
    actions.add("Ask Folio" to { askAi() })
    actions.add("Library and search" to { library() })
    actions.add("Home" to { home() })
    if(!textMode) {
        actions.add((if(doc.kind==Kind.CANVAS) "Frames" else getString(R.string.page_control,page+1,doc.pages)) to { if(doc.kind==Kind.CANVAS) frames() else pagePicker() })
        actions.add("Writing tools" to { toolMenu() })
        actions.add("Focus mode" to { toggleFocus() })
        if (doc.kind != Kind.PDF && doc.pdfHash == null)
            actions.add((if (focusStrip != null) "Close focus writing" else "Focus writing · enlarged line") to {
                if (focusStrip != null) closeFocusStrip() else openFocusStrip()
            })
        actions.add("Share" to { sharePage() })
        actions.add((if (markupOn) "Read only" else "Write again") to { setMarkup(!markupOn); say(if (markupOn) "The pen writes again" else "Read only. The pen marks nothing.") })
        actions.add("Attach a PDF" to { pick(false) })
    }
    actions.add("Quick note" to { quickCreate() })
    actions.add("Document details" to { metadata() })
    if (!textMode) actions.add("Write text" to { toggleText() })
    if (!textMode || !wideToolbar() || resources.configuration.screenWidthDp <= 860) actions.add("Split view" to { splitView() })
    // The header and the tray have both. Where there is no room for them, they are here.
    val away = rooms.at != Room.WRITE
    if (undoButton?.isShown != true && !away) {
        actions.add("Undo" to { undo() })
        actions.add("Redo" to { undo(true) })
    }
    if (doc.kind != Kind.CANVAS && doc.pages > 1) actions.add("Continuous view" to { continuousView() })
    if (!textMode) actions.add("Page actions" to { pageMenu(sheet) })
    actions.add("New document" to { creationPalette(overflowAnchor ?: panel) })
    actions.add("Find in document" to { find() })
    actions.add("Export" to { exports() })
    actions.add("Writing and appearance" to { writingSettings() })
    val research = mutableListOf<Pair<String, () -> Unit>>()
    val workspace = mutableListOf<Pair<String, () -> Unit>>()
    workspace.add("Keyboard shortcuts" to { shortcuts() })
    research.add((if (QUEUE_TAG in doc.tags) "Remove from reading queue" else "Add to reading queue") to {
        val queued = QUEUE_TAG !in doc.tags
        edit(doc.copy(tags = if (queued) doc.tags + QUEUE_TAG else doc.tags - QUEUE_TAG))
        notice(if (queued) "Added to reading queue" else "Removed from reading queue")
    })
    workspace.add("Keep project local only" to { protectWorkspace() })
    if (doc.strokes.any { it.link != null }) research.add("Notes linked to ink" to { inkLinks(doc.strokes) })
    workspace.add("Import PDF" to { pick(false) })
    workspace.add("Import Folio archive" to { pick(true) }); workspace.add("Import a note from iPad" to { pick(true) }); workspace.add("Bring back a backup" to { chooseBackup() })
    if (!doc.localOnly) research.add("Project assistant" to { projectAssistant() })
    research.add("Sources and evidence" to { evidence() })
    if (textMode && doc.text.isNotBlank()) research.add("Review sources" to { sourceReview() })
    research.add("Backlinks" to { backlinks() })
    if (doc.kind == Kind.PDF) research.add("Versions of this paper" to { paperVersions() })
    research.add("Review queue" to { reviewQueuePanel() })
    actions.add("Resume a project" to { resumeProject() })
    if (textMode && editor != null) actions.add("How this sentence changed" to { sentencePast() })
    actions.add("History and recovery" to { history() })
    workspace.add("Pair and sync" to { saved { services.sync() } })
    actions.add("Research and links" to { choices("Research and links", research) })
    actions.add("Library tools" to { choices("Library tools", workspace) })
    workspace.add("Open a sample study" to { samples() })
    actions.add("Move to Trash" to {
        dialog("Move to Trash?", label("You can restore this document from Library."), "Move") {
            saved {
                val active = doc
                work({ store.save(active.copy(deleted = true), active)
                    store.firstActive() ?: blankNote().doc
                }) { open(it) }
            }
        }
    })
    // What is done to the page is done where the page is to be seen.
    val onPage = listOf("Page ", "Frames", "Writing tools", "Focus", "Close focus", "Read only", "Write again", "Write text", "Split view", "Find in document", "Continuous view", "Page actions")
    val left = actions.distinctBy { it.first }.map { (n, f) -> if (away && onPage.any { n.startsWith(it) }) n to { rooms.go(Room.WRITE); f() } else n to f }.toMutableList()
    fun take(vararg names: String) = names.mapNotNull { n -> left.firstOrNull { it.first.startsWith(n) }?.also { left.remove(it) } }
    val quick = take("Settings", "Find in document", if (textMode) "Export" else "Share", "Focus mode").toMutableList()
    if (quick.size < 4) quick += take("Split view")
    val trash = take("Move to Trash"); left.removeAll { it.first == "Ask Folio" }; val app = take("Home", "Library and search", "New document", "Resume a project", "Library tools", "Writing and appearance")
    val about = take("Document details", "Research and links", "How this sentence changed", "History and recovery", "Export")
    groupedMenu(doc.title, quick, listOf((if (textMode) "Draft" else "Page") to left, "Document" to about, "Folio" to app, "" to trash), near = overflowAnchor)
}

internal fun MainActivity.writingSettings() {
    choices("Writing and appearance", listOf(
        "Pen and hand" to { penSettings() },
        "Paper · ${settings.paperTone.name.lowercase()}, ${settings.paperRule.name.lowercase()}" to {
            paperSettings(overflowAnchor ?: panel)
        },
        (if (scribbleErase) "Scribble to erase · on" else "Scribble to erase · off") to { toggleScribbleErase() },
        "Pen check · find missed pen touches" to { penCheck() },
        (if (settings.night) "Switch to light" else "Switch to dark") to {
            shade(if (settings.night) Shade.LIGHT else Shade.DARK)
        }
    ))
}

/** Invented projects to try things on. Nothing here touches anyone's own notes. */
internal fun MainActivity.samples() = choices("Sample studies", listOf(
    "Memory study · link, compare, test an idea" to { study() },
    "School record · what two totals cannot show" to { school() },
    "Seed for the winter · handwriting that works itself out" to { saved { work({ store.season() }) { open(it) } } },
    "A postponed report · a reason nobody recorded" to { saved { work({ store.report() }) { open(it) } } },
    "Garden feeder · a paper, a note and a draft" to { sample() }
))

internal fun MainActivity.school() = saved {
    work({ store.get("school-notes")?.takeIf { !it.deleted } to store.list().any { it.id == "school-matched" } }) { (notes, arrived) ->
        if (notes == null) work({ store.school() }) { open(it) }
        else choices("School record", listOfNotNull("Open the notes" to { open(notes) },
            if (arrived) null else "Bring in the matched results" to { work({ store.schoolMatched() }) { it?.let { paper -> notice("“${paper.title}” arrived in ${paper.project}"); evidence?.load() } } }))
    }
}

/** The fictional memory study. Once it is there, its corrected paper can be brought in as if it had just arrived. */
internal fun MainActivity.study() = saved {
    work({ store.get("study-notes")?.takeIf { !it.deleted } to store.list().any { it.id == "study-paper-a2" } }) { (notes, arrived) ->
        if (notes == null) work({ store.study() }) { open(it) }
        else choices("Memory study", listOfNotNull(
            "Open the notes" to { open(notes) },
            if (arrived) null else "Bring in the corrected paper" to { work({ store.studyCorrection() }) { it?.let { paper -> notice("“${paper.title}” arrived in ${paper.project}"); evidence?.load() } } }
        ))
    }
}

internal fun MainActivity.sample() = saved {
    work({ store.sample() }) { open(it) }
}

internal fun MainActivity.metadata() {
    val before = doc
    work({ store.isProtected(before.project) to (!before.localOnly && store.staysHere(before.id)) }) { (protected, stays) ->
        if (doc === before) editMetadata(protected, stays)
    }
}

private fun MainActivity.editMetadata(protected: Boolean, stays: Boolean) {
    val previous = doc
    val box = column()
    fun input(name: String, value: String): EditText {
        val title = label(name, 12, colors.soft)
        box.mount(title)
        return field(name, value).also { title.identifyField(it); box.mount(it, FILL) }
    }
    val name = input("Title", doc.title)
    val project = input("Project", doc.project)
    val notebook = input("Notebook", doc.notebook)
    val tags = input("Tags, comma separated", doc.tags.filterNot(::ownTag).joinToString(", "))
    val pinned = switch(getString(R.string.pin), doc.pinned)
    val restricted = switch(getString(R.string.local_only), doc.localOnly || protected).apply { isEnabled = !protected }
    box.mount(pinned, FILL)
    box.mount(restricted, FILL)
    if (protected) box.mount(label("Protected project. Moving this document keeps its history private.", 13, colors.accent))
    // Its history holds what was private, so the note itself never leaves again. Off does not mean synced.
    if (stays && !protected) box.mount(label("This note was local only before, so it still does not sync. To sync what is in it, open History and recovery, choose the newest version and restore it as a separate copy.", 13, colors.accent))
    box.mount(label("Excludes future sync and paired AI. A note that was local only once never syncs again; a copy of it can. Previous copies stay on other devices. Manual library archives include private notes.", 13, colors.soft), FILL)
    val author = input("Author", doc.source.author)
    val date = input("Date", doc.source.date)
    val key = input("Cite key", doc.source.citeKey)
    val doi = input("DOI", doc.source.doi)
    val url = input("URL", doc.source.url)
    dialog("Document details", box, "Save") {
        if (doc.id != previous.id) { notice("Another note is open now. Nothing was changed."); return@dialog }
        // What was changed here is put on the note as it is now: words that arrived from another device meanwhile stay.
        fun <T> now(typed: T, was: T, is_: T) = if (typed == was) is_ else typed
        fun target(): Doc { val d = doc; val p = previous; return d.copy(
            title = now(name.text.toString().ifBlank { p.title }, p.title, d.title),
            project = now(project.text.toString().ifBlank { "Inbox" }, p.project, d.project), notebook = now(notebook.text.toString(), p.notebook, d.notebook),
            tags = now(tags.text.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() }, p.tags.filterNot(::ownTag), d.tags.filterNot(::ownTag)) + d.tags.filter(::ownTag),
            pinned = now(pinned.isChecked, p.pinned, d.pinned), localOnly = now(restricted.isChecked, p.localOnly, d.localOnly),
            source = Source(now(author.text.toString(), p.source.author, d.source.author), now(date.text.toString(), p.source.date, d.source.date), now(doi.text.toString(), p.source.doi, d.source.doi),
                now(url.text.toString(), p.source.url, d.source.url), now(key.text.toString(), p.source.citeKey, d.source.citeKey))) }
        val into = target().project
        work({ store.isProtected(into) }) { local ->
            if (doc.id == previous.id) edit(target().let { if (local) it.copy(localOnly = true) else it }) else notice("Another note is open now. Nothing was changed.")
        }
    }
}

internal fun MainActivity.backlinks() {
    val target = doc
    work({
        val ids = listOf("doc/${target.id}") + target.excerpts.map { "excerpt/${it.id}" } + target.strokes.map { "stroke/${it.id}" }
        store.list().filter { item -> ids.any { "folio://$it" in item.text || item.strokes.any { s -> s.link == "folio://$it" } } }
    }) { items ->
        if (items.isEmpty()) notice("No links to this document yet")
        else choices("Linked from", items.map { item -> item.title to { open(item) } })
    }
}
