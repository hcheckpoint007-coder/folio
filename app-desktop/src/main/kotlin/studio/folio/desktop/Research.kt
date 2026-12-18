package studio.folio.desktop

import folio.*
import java.awt.*
import java.text.DateFormat
import java.util.Date
import javax.swing.*

internal fun Desk.insertLink() {
    val target = editor ?: return
    quickOpen(false) { d ->
        if (d.localOnly && doc?.localOnly != true) return@quickOpen alert("Choose a local-only destination for this link.")
        if (editor === target) target.insert("[${d.title.replace(']',')')}](folio://doc/${d.id})")
    }
}

internal fun Desk.bibliography() {
    flush()
    val d = doc ?: return
    val list = referenced(d.text,live).filter { it.pdfHash != null }
    if (list.isEmpty()) return alert("Insert a citation from Sources first.")
    if (!d.localOnly && list.any { it.localOnly })
        return alert("A source is now private. Use a local-only draft to insert its metadata.")
    val missing = list.count { it.missing().isNotBlank() }
    if (missing>0 && !confirm("Incomplete sources","$missing sources have missing metadata. Insert the known fields anyway?")) return
    editor?.insert("\n\n## References\n\n"+list.joinToString("\n\n") { it.bibliography() }+"\n")
}

internal fun Desk.insertInDraft(text: String, source: Doc) {
    flush()
    val restricted = source.localOnly || docs[source.id]?.localOnly != false
    fun createDraft() {
        val newDraft = Doc(kind=Kind.DRAFT,text=text,title="New draft",project=source.project,localOnly=restricted)
        change(newDraft)
        open(newDraft.id)
    }
    val recipient = doc
    if (recipient != null && (!restricted || recipient.localOnly) && recipient.kind != Kind.PDF && editor?.mode != Mode.PAGE) {
        editor?.insert(text)
        return
    }
    val choices = live.filter { it.kind == Kind.DRAFT && (!restricted || it.localOnly) }
    if (choices.isEmpty()) { createDraft(); return }
    val picker = JComboBox((listOf("New draft")+choices.indices.map { "Draft ${it+1}" }).toTypedArray())
    val name = label("Create a new draft")
    if (choices.isNotEmpty()) picker.selectedIndex=1
    picker.describe("Destination draft")
    fun show() { name.text=choices.getOrNull(picker.selectedIndex-1)?.title ?: "Create a new draft" }
    picker.addActionListener { show() }
    show()
    if (!confirm("Insert in draft",arrayOf<JComponent>(picker,name))) return
    val target = choices.getOrNull(picker.selectedIndex-1)
    if (target == null) createDraft()
    else if (docs[target.id] != target) alert("The draft changed. Try again.")
    else {
        open(target.id,target.text.length)
        editor?.insert("\n\n$text")
    }
}

private fun note(value: String, readOnly: Boolean = false) = JTextArea(value,4,34).apply {
    lineWrap=true
    wrapStyleWord=true
    font = Design.ui
    background=Design.paper
    foreground=Design.ink
    caretColor=Design.ink
    pad(8,10)
    isEditable=!readOnly
}

internal fun Desk.editExcerpt(original: Doc, e: Excerpt, existing: Boolean) {
    flush()
    val latest = docs[original.id] ?: return
    val quote = note(e.quote,true)
    val claim = textField(e.claim,30)
    val comment = note(e.comment)
    val roles = JComboBox(arrayOf("Support","Conflict","Question")).apply { selectedItem=e.role }
    val style = JComboBox(arrayOf("Highlight","Underline")).apply { selectedItem=e.style }
    quote.describe("Source quotation, page ${e.label}")
    claim.describe("Claim")
    comment.describe("Comment")
    roles.describe("Evidence role")
    style.describe("Mark style")
    val form = column().pad(10,10)
    form.add(label("SOURCE   ·   PAGE ${e.label}",Design.accent))
    if (e.quote.isBlank()) form.add(label("Image region · no extracted quotation"))
    else form.add(scroll(quote).fillRow(78))
    form.add(row(roles,style).fillRow(38))
    form.add(label("Claim"))
    form.add(claim.fillRow(32))
    form.add(label("Your comment"))
    form.add(scroll(comment).fillRow(88))
    if (existing && e.quote.isNotBlank()) {
        form.add(action("Ask about this passage") { services.ask(latest,e.quote) }.fillRow(32))
    }
    val actions = arrayOf("Save","Save & quote","Cancel")
    val decision = JOptionPane.showOptionDialog(frame,form,"Source excerpt",JOptionPane.DEFAULT_OPTION,JOptionPane.PLAIN_MESSAGE,null,actions,actions[0])
    if (decision !in 0..1) return
    if (docs[original.id] != latest) return alert("The source changed. Reopen it before making this edit.")
    val next = e.copy(claim=claim.text,comment=comment.text,role=roles.selectedItem.toString(),style=style.selectedItem.toString())
    change(latest.copy(excerpts=latest.excerpts.filterNot { it.id==next.id }+next))
    inspector=Panel.SOURCES
    rebuild()
    if (decision==1) insertInDraft(latest.citation(next),latest)
}

internal fun Desk.properties(id: String) {
    flush()
    val d = docs[id] ?: return
    val name = textField(d.title,32)
    val project = textField(d.project)
    val notebook = textField(d.notebook)
    val tags = textField(d.tags.joinToString(", "))
    val pinned = JCheckBox("Pinned",d.pinned)
    val privacy = JCheckBox("Local only · exclude from sync and cloud AI",d.localOnly)
    submit("Check project privacy",true,{store.isProtected(d.project)}) { protected ->
        if (protected) {
            privacy.isSelected = true
            privacy.isEnabled = false
            privacy.text = "Protected project · this history stays private"
        }
    }
    val author = textField(d.source.author)
    val year = textField(d.source.date)
    val key = textField(d.source.citeKey)
    val doi = textField(d.source.doi)
    val url = textField(d.source.url)
    fun fields() = Source(author.text,year.text,doi.text,url.text,key.text)
    val panel = column().pad(14,16)
    fun add(title: String, field: JTextField) {
        field.describe(title)
        panel.add(box().apply {
            add(label(title).apply { labelFor=field; preferredSize=Dimension(90,31) },BorderLayout.WEST)
            add(field)
        }.fillRow(34))
    }
    add("Title",name)
    add("Project",project)
    add("Notebook",notebook)
    add("Tags",tags)
    panel.add(row(pinned,privacy).fillRow(34))
    panel.add(label("Previously shared copies may still exist on another device.",Design.sub,Design.ui.deriveFont(12f)))
    if (d.kind==Kind.PDF) {
        panel.add(label("Source details",Design.accent,Design.serif(19)).pad(15,0,8,0))
        add("Authors",author); add("Date",year); add("Cite key",key); add("DOI",doi); add("URL",url)
        panel.add(row(
            action("Paste metadata…") {
                val entry = note("")
                if (confirm("Paste one BibTeX or CSL-JSON record",scroll(entry))) {
                    val pair = runCatching { metadata(entry.text) }.getOrNull()
                    if (pair==null) alert("Check that the clipboard contains a single supported citation.")
                    else {
                        if (pair.first.isNotBlank()) name.text=pair.first
                        author.text=pair.second.author; year.text=pair.second.date
                        key.text=pair.second.citeKey; doi.text=pair.second.doi; url.text=pair.second.url
                    }
                }
            },
            action("BibTeX…") {
                val record = d.copy(title=name.text,source=fields())
                export("citation.bib") { it.write(record.bibtex().toByteArray()) }
            },
            action("CSL-JSON…") {
                val record = d.copy(title=name.text,source=fields())
                export("citation.json") { it.write(record.csl().toString().toByteArray()) }
            }
        ).fillRow(36))
    }
    if (!confirm("Document details",panel)) return
    if (docs[id] != d) return alert("The document changed. Reopen its details first.")
    val next = d.copy(title=name.text.ifBlank { "Untitled" },project=project.text.ifBlank { "Inbox" },
        notebook=notebook.text,tags=tags.text.split(",").map { it.trim() }.filter { it.isNotBlank() }.distinct(),
        pinned=pinned.isSelected,localOnly=privacy.isSelected,source=fields())
    change(next)
    tabs[id]?.rename(next.title)
    rebuild()
}

internal fun Desk.evidence() {
    flush()
    val entries = live.flatMap { paper -> paper.excerpts.map { paper to it } }
    if (entries.isEmpty()) return alert("Select a passage in a PDF and add a claim to begin an evidence board.")
    val dialog = JDialog(frame,"Evidence board",true)
    val board = column(Design.desk).pad(20,20)
    val names = arrayOf("Claim","Support","Conflict","Question")
    val head = box(Design.desk,GridLayout(1,4,8,0))
    names.forEach { head.add(label(it,Design.ink,Design.serif(18,Font.BOLD)).pad(8,10)) }
    board.add(head.fillRow(44))
    for ((claim,items) in entries.groupBy { it.second.claim.ifBlank { "Unassigned" } }) {
        val row = box(Design.desk,GridLayout(1,4,8,0))
        row.add(note(claim,true))
        for (type in names.drop(1)) {
            val cell = column().pad(8,8)
            for ((d,e) in items.filter { it.second.role==type }) {
                val excerpt = note(e.comment.ifBlank { e.quote }.take(180),true)
                excerpt.describe("$type, ${d.title}, page ${e.label}")
                excerpt.focusRing()
                excerpt.rows=4; excerpt.columns=12
                cell.add(excerpt)
                cell.add(action("${d.title} · p. ${e.label}",Mark.PDF) {
                    dialog.dispose(); follow("folio://excerpt/${e.id}")
                }.fillRow(34))
                cell.add(rule())
            }
            row.add(cell)
        }
        board.add(row.fillRow(row.preferredSize.height))
        board.add(Box.createVerticalStrut(8))
    }
    dialog.dismissWithEscape()
    dialog.contentPane=scroll(board,true)
    dialog.setSize(minOf(1120,frame.width),minOf(720,frame.height))
    dialog.setLocationRelativeTo(frame)
    dialog.isVisible=true
}

internal fun Desk.duplicate() {
    flush()
    val d = doc ?: return
    val nextId = uid()
    val copy = d.copy(id=nextId,title=d.title+" copy",pinned=false,
        strokes=d.strokes.map { it.copy(id=uid()) },
        excerpts=d.excerpts.map { it.copy(id=uid(),sourceId=nextId) })
    change(copy); open(copy.id)
}

internal fun Desk.remove() {
    flush()
    val d = doc ?: return
    if (!confirm("Move to Trash","Move this document to Trash? You can restore it later.")) return
    change(d.copy(deleted=true))
    closeTab()
}

internal fun Desk.trash() {
    val deleted = docs.values.filter { it.deleted }
    if (deleted.isEmpty()) return alert("Trash is empty.")
    val dialog = JDialog(frame,"Restore from Trash",true)
    dialog.dismissWithEscape()
    val body = column().pad(12,12)
    for (d in deleted) body.add(action(d.title,d.mark()) {
        dialog.dispose()
        if (docs[d.id]==d) { change(d.copy(deleted=false)); open(d.id) }
    }.fillRow(36))
    dialog.contentPane=scroll(body)
    dialog.setSize(420,320)
    dialog.setLocationRelativeTo(frame)
    dialog.isVisible=true
}

private fun revisionLabel(r: Revision) =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(Date(r.timestamp))+"  ·  "+r.device.take(9)

private fun revisionBody(r: Revision): String {
    val d = r.doc
    val details = "${d.strokes.size} strokes    ·    ${d.excerpts.size} excerpts"
    return (if (d.deleted) "In Trash\n" else "") + d.title+"\n"+details+"\n\n"+d.text
}

internal fun Desk.history() {
    val id = current ?: return
    afterSave {
        submit("Read history",true,{ store.history(id).take(150) }) { history ->
            if (history.isEmpty()) return@submit
            val entries = JComboBox(history.map(::revisionLabel).toTypedArray()).describe("Saved revision")
            val preview = note(revisionBody(history.first()),true)
            entries.addActionListener { preview.text=revisionBody(history[entries.selectedIndex]); preview.caretPosition=0 }
            val form = box().pad(12,12).apply {
                preferredSize=Dimension(524,400)
                add(entries,BorderLayout.NORTH)
                add(scroll(preview))
            }
            val options = arrayOf("Restore as new version","Cancel")
            val index = JOptionPane.showOptionDialog(frame,form,"Latest 150 versions",0,JOptionPane.PLAIN_MESSAGE,null,options,options[1])
            if (index == 0) {
                flush()
                val previous = history[entries.selectedIndex].doc
                change(previous.copy(deleted=false,localOnly=previous.localOnly || docs[id]?.localOnly==true))
                tabs.remove(id)
                open(id)
            }
        }
    }
}

internal fun Desk.reviewConflicts() = afterSave {
    submit("Read conflicts",true,{store.conflicts()}) { versions ->
        if (versions.isEmpty()) { conflicts=emptyList(); updateStatus(); alert("No unresolved conflicts."); return@submit }
        val d = versions.first().doc
        val heads = versions.filter { it.doc.id==d.id }
        val panel = box(Design.desk,GridLayout(1,heads.size,8,0))
        heads.forEachIndexed { i,r ->
            val cell = box().pad(12,12)
            cell.add(label("${i+1} · ${revisionLabel(r)}"),BorderLayout.NORTH)
            cell.add(scroll(note(revisionBody(r),true)))
            panel.add(cell)
        }
        val choices = heads.indices.map { "Keep ${it+1}" }+"Cancel"
        val view = scroll(panel,true).apply { preferredSize=Dimension(minOf(frame.width-100,890),390) }
        val chosen = JOptionPane.showOptionDialog(frame,arrayOf("Earlier versions remain in history.",view),"Review conflicting versions",0,
            JOptionPane.PLAIN_MESSAGE,null,choices.toTypedArray(),choices.last())
        if (chosen in heads.indices) {
            val result = heads[chosen].doc
            submit("Resolve versions · review again if versions changed",true,
                { store.resolve(result,heads.map { it.id }.toSet()) }) { reload(result.id) }
        }
    }
}
