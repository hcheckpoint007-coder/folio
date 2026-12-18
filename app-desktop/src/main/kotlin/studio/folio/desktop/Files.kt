package studio.folio.desktop

import folio.Kind
import java.awt.FileDialog
import java.awt.Graphics2D
import java.awt.datatransfer.DataFlavor
import java.awt.print.Printable
import java.awt.print.PrinterJob
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import javax.swing.TransferHandler

internal fun Desk.fileDrop() = object : TransferHandler() {
    override fun canImport(info: TransferSupport) = info.isDataFlavorSupported(DataFlavor.javaFileListFlavor)
    override fun importData(info: TransferSupport): Boolean {
        if (!canImport(info)) return false
        val files = info.transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<*> ?: return false
        files.filterIsInstance<File>().take(10).forEach { importFile(it) }
        return true
    }
}

internal fun Desk.chooseImport() {
    val dialog = FileDialog(frame,"Import a PDF or Folio archive",FileDialog.LOAD)
    dialog.isVisible=true
    dialog.files.firstOrNull()?.let { importFile(it) }
    dialog.dispose()
}

private fun Desk.importFile(file: File) {
    when (file.extension.lowercase()) {
        "folio" -> afterSave {
            submit("Import archive",work = { file.inputStream().use { store.importArchive(it) } }) { n ->
                reload()
                alert("The archive merged into this library. $n new records. Review any conflicts in Research.")
            }
        }
        "pdf" -> submit("Import PDF",work = {
            val hash = file.inputStream().use { store.putBlob(it) }
            pdfDoc(store.blob(hash),hash,file.nameWithoutExtension)
        }) { d ->
            val previous = docs.values.find { it.pdfHash == d.pdfHash }
            if (previous == null) {
                flush()
                val next = d.copy(project=doc?.project ?: "Inbox")
                change(next)
                open(next.id)
            } else {
                if (previous.deleted && !confirm("Restore paper","This paper is in Trash. Restore it?")) return@submit
                if (previous.deleted) change(previous.copy(deleted=false))
                open(previous.id)
                alert("This PDF is already in your library. Opened its existing annotations.")
            }
        }
        "md","txt" -> submit("Import text",work = {
            require(file.length()<=16L*1024*1024)
            file.readText()
        }) { newDoc(Kind.DRAFT,it,file.nameWithoutExtension) }
        else -> alert("Choose a .pdf, .folio, .md or .txt file.")
    }
}

internal fun Desk.loadSample() = afterSave {
    submit("Add sample workspace",true,{ store.sample() }) { reload(it.id) }
}

internal fun Desk.export(suggested: String, write: (OutputStream) -> Unit) {
    val dialog = FileDialog(frame,"Export",FileDialog.SAVE)
    dialog.file=suggested.replace(Regex("""[/\\:\r\n]"""),"-").take(220)
    dialog.isVisible=true
    val target = dialog.files.firstOrNull()
    dialog.dispose()
    if (target == null) return
    submit("Export",work = {
        val temp = File.createTempFile(".folio-",".part",target.parentFile)
        try {
            temp.outputStream().buffered().use { write(it) }
            Files.move(temp.toPath(),target.toPath(),ATOMIC_MOVE,REPLACE_EXISTING)
        } finally { temp.delete() }
    }) { alert("Export complete.") }
}

internal fun Desk.archive() = afterSave {
    if (confirm("Export workspace","Include every local document, local-only notes, history, trash and original attachments in an unencrypted archive?"))
        export("Workspace.folio") { store.exportArchive(it) }
}

internal fun Desk.exportDraft(bundle: Boolean) {
    flush()
    val d = doc ?: return
    val items = live
    val linked = referenced(d.text,items)
    if (bundle) {
        val unresolved = reference.findAll(d.text).count { items.target(it.groupValues[2]) == null }
        val privateCount = linked.count { it.localOnly }
        val info = "Include ${linked.size} linked documents and their original PDFs?\n$privateCount local-only · $unresolved unresolved links."
        if (!confirm("Export a ZIP with sources",info)) return
        export("${d.title}.zip") { draftBundle(d,items,store::blob,it) }
    } else export("${d.title}.md") { it.write(d.text.toByteArray()) }
}

/** Markdown that reads without Folio: numbered references from cited sources, nothing private or local. */
internal fun Desk.exportPortable() {
    flush()
    val d = doc ?: return
    val result = folio.research.portableMarkdown(d, docs.values.toList())
    val missing = result.issues.filter { it.problem.unresolved }
    val info = buildString {
        append("${result.references.size} numbered references from cited sources.")
        if (missing.isNotEmpty()) append("\n${missing.size} citations have no reference and will be marked: ")
            .append(missing.joinToString("; ") { "${it.problem.title} · ${it.caption}" })
        append("\nThe draft is not changed. Private sources, local paths, internal links and PDFs are left out.")
    }
    if (!confirm("Export Portable Markdown", info)) return
    val bytes = result.markdown.toByteArray()
    export("${d.title} (portable).md") { it.write(bytes) }
}

internal fun Desk.exportPages() {
    flush()
    val d = doc ?: return
    if (d.pdfHash == null && d.strokes.isEmpty()) return alert("Use Print or Save as PDF for a text document.")
    if (d.excerpts.any { !d.resolves(it) }) return alert("Reattach unresolved excerpts in Sources before exporting this paper.")
    export("${d.title} · flattened.pdf") { flattened(d,d.pdfHash?.let(store::blob),it) }
}

internal fun Desk.printCurrent() {
    flush()
    val tab = editor ?: return
    val d = tab.d
    if (tab.mode != Mode.PAGE) {
        val component = if (tab.mode==Mode.READ) tab.reader else tab.source
        runCatching { component.print() }.onFailure { alert("The print job could not start.") }
    } else {
        if (d.excerpts.any { !d.resolves(it) }) return alert("Reattach unresolved excerpts in Sources before printing this paper.")
        val job = PrinterJob.getPrinterJob()
        job.jobName = d.title
        job.setPrintable { raw,format,index ->
            if (index !in 0 until d.pages) Printable.NO_SUCH_PAGE else {
                val p = loadPage(d,index,d.pdfHash?.let(store::blob))
                val g = raw.create() as Graphics2D
                val scale = minOf(format.imageableWidth/PAGE_WIDTH, format.imageableHeight/p.height)
                g.translate(format.imageableX,format.imageableY)
                g.scale(scale,scale)
                p.render(g,d.attached(index))
                g.dispose()
                Printable.PAGE_EXISTS
            }
        }
        if (job.printDialog()) submit("Print pages",work = { job.print() }) {}
    }
}
