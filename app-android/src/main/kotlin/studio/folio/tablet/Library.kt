package studio.folio.tablet

import androidx.core.content.edit
import android.widget.*
import folio.*

internal const val QUEUE_TAG = "reading-queue"

private fun MainActivity.protectWorkspace() = saved {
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

internal fun MainActivity.more() {
    val actions = mutableListOf<Pair<String, () -> Unit>>()
    actions.add("Settings" to { choices("Settings",listOf(
        "Writing and appearance" to { writingSettings() },
        "AI connections" to { directAI.show() },
        "Handwriting search" to { handwritingSearch() },
        "Pair and sync" to { saved { services.sync() } }
    )) })
    actions.add("Ask AI" to {
        if(textMode) askText(true)
        else if(sheet.selected.isNotEmpty()) askSelection(doc.strokes.filter { it.id in sheet.selected })
        else { chooseMode(Mode.LASSO);notice("Circle the handwriting, then tap Ask AI.") }
    })
    actions.add("Library and search" to { library() })
    if(!textMode) {
        actions.add((if(doc.kind==Kind.CANVAS) "Frames" else getString(R.string.page_control,page+1,doc.pages)) to { if(doc.kind==Kind.CANVAS) frames() else pagePicker() })
        actions.add("Writing tools" to { toolMenu() })
        actions.add("Focus mode" to { toggleFocus() })
        if (doc.kind != Kind.PDF && doc.pdfHash == null)
            actions.add((if (focusStrip != null) "Close focus writing" else "Focus writing · enlarged line") to {
                if (focusStrip != null) closeFocusStrip() else openFocusStrip()
            })
        actions.add("Share" to { sharePage() })
    }
    actions.add("Document details" to { metadata() })
    if (!textMode) actions.add("Write text" to { toggleText() })
    if (!textMode || !wideToolbar() || resources.configuration.screenWidthDp <= 860) actions.add("Split view" to { splitView() })
    if (!textMode || resources.configuration.screenWidthDp < 470) {
        actions.add("Undo" to { undo() })
        actions.add("Redo" to { undo(true) })
    }
    if (!textMode) actions.add("Page actions" to { pageMenu(sheet) })
    actions.add("New document" to { creationPalette(overflowAnchor ?: bar) })
    actions.add("Find in document" to { find() })
    actions.add("Export" to { exports() })
    actions.add("Writing and appearance" to { writingSettings() })
    val research = mutableListOf<Pair<String, () -> Unit>>()
    val workspace = mutableListOf<Pair<String, () -> Unit>>()
    workspace.add("Keyboard shortcuts" to {
        dialog("Keyboard shortcuts", label(
            "Ctrl + N    Quick note\nCtrl + P    Library\nCtrl + T    Switch ink and text\nCtrl + F    Find\nCtrl + Shift + F    Search library\nCtrl + K    More actions\n" +
            "Ctrl + S    Save\nCtrl + Z    Undo\nCtrl + Y or Ctrl + Shift + Z    Redo\nCtrl + C / V    Copy or paste selected ink\nEsc    Exit focus or clear selection\n\n" +
            "You can also use the Meta key instead of Ctrl.\n\nOn a writing page\nPage Up or Down    Turn page\nCtrl + arrows    Pan\n" +
            "Ctrl + plus or minus    Zoom\nCtrl + 0    Reset zoom\nCtrl + A    Select visible ink\n" +
            "Enter    Page actions\n\nOn a split divider\nShift + left or right    Resize panes"
        ))
    })
    research.add((if (QUEUE_TAG in doc.tags) "Remove from reading queue" else "Add to reading queue") to {
        val queued = QUEUE_TAG !in doc.tags
        edit(doc.copy(tags = if (queued) doc.tags + QUEUE_TAG else doc.tags - QUEUE_TAG))
        notice(if (queued) "Added to reading queue" else "Removed from reading queue")
    })
    workspace.add("Keep project local only" to { protectWorkspace() })
    if (doc.strokes.any { it.link != null }) research.add("Notes linked to ink" to { inkLinks(doc.strokes) })
    workspace.add("Import PDF" to { pick(false) })
    workspace.add("Import Folio archive" to { pick(true) })
    if (!doc.localOnly) research.add("Project assistant" to { projectAssistant() })
    research.add("Sources and evidence" to { evidence() })
    if (textMode && doc.text.isNotBlank()) research.add("Review sources" to { sourceReview() })
    research.add("Backlinks" to { backlinks() })
    actions.add("History and recovery" to { history() })
    workspace.add("Pair and sync" to { saved { services.sync() } })
    actions.add("Research and links" to { choices("Research and links", research) })
    actions.add("Library tools" to { choices("Library tools", workspace) })
    workspace.add("Open sample workspace" to { sample() })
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
    choices(doc.title, actions)
}

internal fun MainActivity.writingSettings() {
    choices("Writing and appearance", listOf(
        "Pen and hand" to { penSettings() },
        "Paper · ${settings.paperTone.name.lowercase()}, ${settings.paperRule.name.lowercase()}" to {
            paperSettings(overflowAnchor ?: bar)
        },
        (if (scribbleErase) "Scribble to erase · on" else "Scribble to erase · off") to { toggleScribbleErase() },
        "Pen check · find missed pen touches" to { penCheck() },
        (if (settings.night) "Switch to light" else "Switch to dark") to {
            settings.night = !settings.night
            prefs.edit { putBoolean("night", settings.night) }
            render()
        }
    ))
}

internal fun MainActivity.sample() = saved {
    work({ store.sample() }) { open(it) }
}

internal fun MainActivity.metadata() {
    val before = doc
    work({ store.isProtected(before.project) }) { protected ->
        if (doc === before) editMetadata(protected)
    }
}

private fun MainActivity.editMetadata(protected: Boolean) {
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
    val tags = input("Tags, comma separated", doc.tags.joinToString(", "))
    val pinned = CheckBox(this).apply {
        setText(R.string.pin)
        minHeight = dp(48)
        isChecked = doc.pinned
        setTextColor(colors.ink)
    }
    val restricted = CheckBox(this).apply {
        setText(R.string.local_only)
        minHeight = dp(48)
        isChecked = doc.localOnly || protected
        isEnabled = !protected
        setTextColor(colors.ink)
    }
    box.mount(pinned)
    box.mount(restricted)
    if (protected) box.mount(label("Protected project. Moving this document keeps its history private.", 13, colors.accent))
    box.mount(label("Excludes future sync and paired AI. Previous copies stay on other devices. Manual library archives include private notes.", 13, colors.soft), FILL)
    val author = input("Author", doc.source.author)
    val date = input("Date", doc.source.date)
    val key = input("Cite key", doc.source.citeKey)
    val doi = input("DOI", doc.source.doi)
    val url = input("URL", doc.source.url)
    dialog("Document details", box, "Save") {
        if (doc !== previous) { notice("The document changed. Open details again."); return@dialog }
        val target = doc.copy(
            title = name.text.toString().ifBlank { doc.title },
            project = project.text.toString().ifBlank { "Inbox" }, notebook = notebook.text.toString(),
            tags = tags.text.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() },
            pinned = pinned.isChecked, localOnly = restricted.isChecked,
            source = Source(author.text.toString(), date.text.toString(), doi.text.toString(), url.text.toString(), key.text.toString())
        )
        work({ store.isProtected(target.project) }) { local ->
            if (previous === doc) edit(if (local) target.copy(localOnly = true) else target)
            else notice("The document changed. Open details again.")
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
