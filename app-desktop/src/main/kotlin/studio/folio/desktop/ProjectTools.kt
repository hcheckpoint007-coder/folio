package studio.folio.desktop

import folio.Doc
import folio.assistant.linkAnswer
import folio.assistant.*
import java.awt.Dimension
import javax.swing.*

internal fun Desk.protect() {
    flush()
    val target = doc ?: return alert("Open a document first.")
    if (!confirm("Keep this project on this Mac?",
        "Permanently exclude “${target.project}” from future pairing transfers, cloud AI and memory.\n" +
            "Existing copies elsewhere remain. Manual backups include this project.")) return
    afterSave {
        submit("Protect project",true,{ store.protectProject(target.project) }) {
            reload()
            alert("Project protected. Prior copies on other devices remain there.")
        }
    }
}

internal fun Desk.toggleReading() {
    flush()
    val d = doc ?: return alert("Open a document first.")
    change(d.copy(tags=if (QUEUE in d.tags) d.tags-QUEUE else d.tags+QUEUE))
    rebuild()
}

internal fun Desk.rememberProject() {
    flush()
    val source = doc ?: return alert("Open a note first.")
    if (source.localOnly) return alert("Private documents are excluded from project memory.")
    val selection = editor?.source?.selectedText.takeIf { editor?.mode == Mode.WRITE }
    val input = JTextArea(selection.orEmpty(),7,44).describe("Project memory").apply { lineWrap = true; wrapStyleWord = true }
    if (!confirm("Remember in ${source.project}", arrayOf(
        "Edit this note before saving. You choose when to include it in a request.", scroll(input)))) return
    if (input.text.isBlank() || docs[source.id] != source) return alert("Check the source and enter a note.")
    val item = Doc(title = input.text.lineSequence().first().take(70).ifBlank { "Project note" },
        text = input.text.trim() + "\n\n[Source](folio://doc/${source.id})",
        project = source.project, notebook = "Memory", tags = listOf(MEMORY))
    change(item)
    open(item.id)
}

internal fun Desk.collection(tag: String) {
    flush()
    val currentDoc = doc
    val queue = tag == QUEUE
    val items = if (queue) live.filter { QUEUE in it.tags } else {
        if (currentDoc == null || currentDoc.localOnly) return alert("Open a non-private document in the project first.")
        projectNotes(currentDoc,live,tag)
    }
    if (items.isEmpty()) return alert(when(tag) {
        QUEUE -> "Use Research → Add or Remove from Reading Queue to save a paper here."
        MEMORY -> "Select text and use Research → Remember in Project to add an editable note."
        else -> "No generated notes in this project."
    })
    val names = items.map { it.title }.toTypedArray()
    val list = JList(names).describe("Project items").apply {
        selectedIndex = 0
        visibleRowCount = minOf(10,items.size)
        fixedCellWidth = 420
        fixedCellHeight = 30
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        accessibleContext.accessibleName = "Documents"
        cellRenderer = ListCellRenderer { _,value,_,selected,_ ->
            label(value,Design.ink).apply { isOpaque=true; background=if(selected) Design.mint else Design.paper }
        }
    }
    val options = when(tag) {
        QUEUE -> arrayOf("Open","Mark read","Cancel")
        MEMORY -> arrayOf("Open","Forget","Forget all","Cancel")
        else -> arrayOf("Open","Move to Trash","Clear history","Cancel")
    }
    val title = when(tag) { QUEUE -> "Reading queue"; MEMORY -> "Project memory"; else -> "Generated notes" }
    val choice = JOptionPane.showOptionDialog(frame,scroll(list),title,JOptionPane.DEFAULT_OPTION,
        JOptionPane.PLAIN_MESSAGE,null,options,options[0])
    val selected = items.getOrNull(list.selectedIndex) ?: return
    if (choice == 0) return open(selected.id)
    if (choice < 1 || choice == options.lastIndex) return
    val targets = if (choice==2) items else listOf(selected)
    if (targets.any { docs[it.id] != it }) return alert("These notes changed. Open the list again.")
    if (!queue && !confirm(options[choice],"Move ${targets.size} notes to recoverable Trash? Previous revisions and backups remain.")) return
    targets.forEach { change(if (queue) it.copy(tags=it.tags-QUEUE) else it.copy(deleted=true)) }
    afterSave { reload() }
}

internal fun Desk.compareSources() {
    flush()
    val origin = doc ?: return alert("Open a project document first.")
    if (origin.localOnly) return alert("Project retrieval is disabled for private material.")
    val query = textField("",32).describe("Compare sources by claim")
    if (!confirm("Search saved passages", arrayOf("Only non-private excerpts in ${origin.project}. Leave blank to browse.",query))) return
    val snapshot = live
    val search = query.text
    submit("Find evidence", work={ sourceChoices(origin,snapshot,search) }) { choices ->
        if (choices.isEmpty()) return@submit alert("No saved passages match. Highlight a source or try another word.")
        val form = column()
        val boxes = choices.map { choice ->
            val e = choice.passage
            val check = JCheckBox().apply { putClientProperty("html.disable",true)
                text = "${choice.source.title} · p. ${e.label} · ${e.role}" }
            form.add(check.fillRow(30))
            form.add(JTextArea(e.quote,3,42).describe("Quotation, page ${e.label}").apply {
                isEditable=false; lineWrap=true; wrapStyleWord=true; font=Design.serif(16)
            }.let { scroll(it).fillRow(76) })
            check
        }
        if (!confirm("Select evidence to review",scroll(form).apply { preferredSize=Dimension(510,360) })) return@submit
        val selected = choices.filterIndexed { i,_ -> boxes[i].isSelected }
        if (selected.isEmpty()) return@submit
        val quotes = selected.joinToString("\n\n") { it.passage.quote }
        if (selected.size > 24 || quotes.length > 12_000) return@submit alert("Choose fewer or shorter passages.")
        if (docs[origin.id] != origin || selected.any { docs[it.source.id] != it.source })
            return@submit alert("The project changed. Select the sources again.")
        services.ask(origin.copy(excerpts=selected.map { it.passage }), quotes, requireSources=true)
    }
}

internal fun Desk.pinResponse(source: Doc, ids: Set<String>, response: Doc): Boolean {
    flush()
    val active = docs[source.id]
    if (active != source) {
        alert("The source changed. Save separately or select the ink again.")
        return false
    }
    val linked = runCatching { active.linkAnswer(ids,response) }.getOrNull()
        ?: run { alert("One of these strokes already has a link. Save the response separately."); return false }
    change(response)
    afterSave {
        if (docs[source.id] != active) alert("The response is saved separately because the page changed.")
        else {
            change(linked)
            inspector=Panel.LINKS
            rebuild()
        }
    }
    return true
}
