package studio.folio.tablet

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.CheckBox
import android.widget.ImageView
import androidx.core.widget.doAfterTextChanged
import folio.*
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Locale

internal const val PICK_PDF = 81
internal const val PICK_ARCHIVE = 82
internal const val EXPORT = 83
internal const val PICK_BACKUP = 84

internal data class PaperDestination(val project: String, val notebook: String, val local: Boolean,
                                     val title: String = "")

@Suppress("DEPRECATION")
internal fun MainActivity.pick(archive: Boolean, destination: PaperDestination? = null) {
    if (!archive) pendingPaper = destination ?: PaperDestination(doc.project, "", doc.localOnly)
    val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
    picker.type = if (archive) "*/*" else "application/pdf"
    startActivityForResult(picker, if (archive) PICK_ARCHIVE else PICK_PDF)
}

@Suppress("DEPRECATION")
internal fun MainActivity.export(type: String, title: String, write: (OutputStream) -> Unit) = saved {
    pendingOutput = write
    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_TITLE, title), EXPORT)
}

/**
 * Write to the place the owner picked. An older backup there is replaced only after the new
 * copy is complete, and a failure never deletes a file that existed before.
 */
internal fun MainActivity.writeExport(uri: Uri, write: (OutputStream) -> Unit) {
    val size = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
        }
    }.getOrNull()
    fun target() = requireNotNull(contentResolver.openOutputStream(uri, "wt"))
    if (size == 0L) {
        try { target().use(write) } catch (error: Exception) {
            // A partial file looks like a backup but cannot be restored.
            val removed = runCatching {
                android.provider.DocumentsContract.deleteDocument(contentResolver, uri)
            }.getOrDefault(false)
            throw IOException(if (removed) "removed" else "partial", error)
        }
        return
    }
    val ready = File.createTempFile("export", null, cacheDir)
    try {
        try { ready.outputStream().use(write) }
        catch (error: Exception) { throw IOException("kept", error) }
        val out = try { target() } catch (error: Exception) { throw IOException("kept", error) }
        try { out.use { to -> ready.inputStream().use { it.copyTo(to) } } }
        catch (error: Exception) { throw IOException("partial", error) }
    } finally { ready.delete() }
}

/** Words, ink or pages of a private note go to a file or another app only after a yes, whatever kind of copy it is. */
internal fun MainActivity.leaving(source: Doc, go: () -> Unit) {
    val now = if (doc.id == source.id) doc else source
    if (!now.localOnly && !store.isProtected(now.project)) return go()
    dialog("This note is private", label("It stays on this device and is never synced. A copy can be read by anyone who has it. Choose carefully where it goes."), "Continue") { go() }
}

internal fun MainActivity.exports() {
    val source = doc
    val at = page
    val options = mutableListOf<Pair<String, () -> Unit>>()
    options.add("Entire library · editable archive" to {
        dialog("Export all documents?", label("The archive contains readable documents, private notes, revisions, trash and originals. Choose a secure location."), "Choose location") {
            export("application/octet-stream", "Folio.folio") { exportLacks = store.leftOut(store.exportArchive(it), "Exported") }
        }
    })
    if (source.pdfHash == null) options.add("One note · for iPad and iPhone" to {
        export("application/json", "${source.title}.folio.json") { it.write(folio.store.Handoff(store).write(source.id)) }
    })
    if (source.text.isNotEmpty()) {
        options.add("Markdown source · text only" to {
            export("text/markdown", "${source.title}.md") { it.write(source.text.toByteArray()) }
        })
    }
    if (source.text.contains("folio://")) {
        options.add("Portable Markdown · readable citations" to { portableExport(source) })
        options.add("References · BibTeX" to { bibtexExport(source) })
    }
    if (source.kind == Kind.PDF) {
        options.add("Original PDF" to {
            export("application/pdf", "${source.title}.pdf") { out ->
                store.blob(requireNotNull(source.pdfHash)).inputStream().use { it.copyTo(out) }
            }
        })
    }
    if (source.kind != Kind.CANVAS && (source.strokes.isNotEmpty() || source.kind == Kind.PDF)) {
        options.add(0, "Flatten pages and ink · PDF" to { pdfCopy(source, at) })
    }
    val strokes = source.strokes.filter { it.page == at }
    if (strokes.isNotEmpty()) {
        options.add("Page handwriting · SVG" to { exportInk(strokes, true) })
        options.add("Page handwriting · PNG" to { exportInk(strokes, false) })
    }
    val box = column()
    lateinit var popup: AlertDialog
    val preview = ImageView(this).apply { background = round(colors.desk, 12) }
    val hasPage = source.kind != Kind.CANVAS && (source.kind == Kind.PDF || source.strokes.isNotEmpty())
    if (hasPage) {
        preview.contentDescription = "Page ${at + 1} in original ink colors"
        box.mount(preview, FILL, dp(148))
        box.mount(label("Page ${at + 1}  ·  Original ink colors", 13, colors.soft).apply {
            gravity = Gravity.CENTER
            minHeight = dp(36)
        }, FILL)
    } else if (source.text.isNotBlank()) {
        box.mount(label(source.text.take(240), 15, colors.ink, true).apply {
            maxLines = 4
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = round(colors.desk, 12)
        }, FILL)
    }
    for ((name, action) in options) {
        // The archive has a question of its own.
        val go = if (name.startsWith("Entire library")) action else ({ leaving(source, action) })
        box.mount(button(name) { popup.dismiss(); go() }.apply { gravity = Gravity.CENTER_VERTICAL }, FILL)
    }
    popup = dialog("Save a copy", box)
    if (hasPage) work({ pagePreview(source.pdfHash?.let(store::blob), source, at, null) }) {
        if (popup.isShowing) preview.setImageBitmap(it)
    }
}

private fun MainActivity.pdfCopy(source: Doc, at: Int) {
    val paper = settings.paperSnapshot()
    val includePaper = CheckBox(this).apply {
        setText(R.string.copy_include_paper)
        setTextColor(colors.ink)
        minHeight = dp(48)
    }
    // Keep numeric input free of grouping and compatible with the digits filter.
    fun digits(value: Int) = String.format(Locale.ROOT, "%d", value)
    val first = pageNumber("From", digits(1))
    val last = pageNumber("To", digits(source.pages))
    fun range(start: Int, end: Int) {
        first.setText(digits(start))
        last.setText(digits(end))
    }
    val picture = ImageView(this).apply { background = round(colors.desk, 12) }
    val caption = label("", 13, colors.soft).apply { gravity = Gravity.CENTER; minHeight = dp(32) }
    val box = column().apply {
        mount(picture, FILL, dp(144))
        mount(caption, FILL)
        if (source.pages > 1) {
            mount(row().apply {
                mount(button("Current page") { range(at + 1, at + 1) }, 0, WRAP, 1f)
                mount(button("All pages") { range(1, source.pages) }, 0, WRAP, 1f)
            }, FILL)
            mount(row().apply {
                for (field in listOf(first, last)) {
                    mount(column().apply {
                        setPadding(dp(4), 0, dp(4), 0)
                        mount(label(field.hint.toString(), 13, colors.soft).apply { identifyField(field) })
                        mount(field, FILL)
                    }, 0, WRAP, 1f)
                }
            }, FILL)
        }
        if (source.kind != Kind.PDF) mount(includePaper, FILL)
        val detail = if (source.kind == Kind.PDF) "PDF backgrounds become images. " else ""
        mount(label(detail + "The copy keeps original ink colors and excludes typed notes, comments and links.", 13, colors.soft).apply {
            setPadding(0, dp(8), 0, dp(8))
        }, FILL)
    }
    val popup = dialog("PDF copy", box, "Save a copy")
    var revision = 0
    fun update() {
        val current = ++revision
        val index = first.text.toString().toIntOrNull()
        picture.setImageDrawable(null)
        if (index == null || index !in 1..source.pages) {
            caption.setText(R.string.copy_choose_start)
            return
        }
        val style = if (includePaper.isChecked) paper else null
        caption.text = getString(R.string.copy_preview_page, index)
        picture.postDelayed({
            if (current == revision && popup.isShowing) {
                work({ pagePreview(source.pdfHash?.let(store::blob), source, index - 1, style) },
                    failure = { if (current == revision) caption.setText(R.string.copy_preview_unavailable) }) {
                    if (current == revision && popup.isShowing) picture.setImageBitmap(it)
                }
            }
        }, 120)
    }
    first.doAfterTextChanged { update() }
    includePaper.setOnCheckedChangeListener { _, _ -> update() }
    update()
    popup.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val start = first.pageIndex(source.pages) ?: return@setOnClickListener
        val end = last.pageIndex(source.pages) ?: return@setOnClickListener
        if (end < start) {
            last.error = getString(R.string.copy_page_range, start + 1, source.pages)
            last.requestFocus()
            return@setOnClickListener
        }
        val style = if (includePaper.isChecked) paper else null
        popup.dismiss()
        export("application/pdf", "${source.title} annotated.pdf") {
            flatten(source.pdfHash?.let(store::blob), source, it, start..end, style)
        }
    }
}

private const val MOST_PAGES = 5_000
private const val MOST_TEXT = 6_000_000

/** "folio-20261222-091500.folio" as a date a person can read. */
internal fun backupDate(name: String): String = runCatching {
    val at = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).parse(name.removePrefix("folio-").take(15))!!
    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(at)
}.getOrDefault(name)

/** The daily copies on this tablet, newest first, or a folder that holds copies, such as those of another tablet. */
internal fun MainActivity.chooseBackup() {
    val here = FolderPlace(services.backupFolder)
    work({ Backups.copies(here) }, failure = { notice("The backups on this tablet could not be listed.") }) { own ->
        choices("Bring back a backup", own.map { name -> "On this tablet \u00b7 ${backupDate(name)}" to { offerBackup(here, name) } } + ("Look in a folder\u2026" to { pickBackup() }))
    }
}

@Suppress("DEPRECATION")
private fun MainActivity.pickBackup() {
    runCatching { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_BACKUP) }.onFailure { notice("This device has no folder picker.") }
}

/** Looks for copies in the folder that was picked and in Folio's own folders right inside it. */
internal fun MainActivity.findBackups(tree: Uri) {
    notice("Looking for backups\u2026")
    work({
        val top = TreePlace(contentResolver, tree, "")
        (listOf("" to top) + top.folders().filter { it.startsWith("Folio Backups") }.map { it to TreePlace(contentResolver, tree, it) })
            .flatMap { (folder, place) -> Backups.copies(place).map { Triple(folder, place, it) } }
    }, failure = { notice("That folder could not be read. Nothing was changed.") }, long = true) { found ->
        if (found.isEmpty()) dialog("No backup in this folder", label("Choose the folder whose name begins with \u201cFolio Backups\u201d, or the one it is in. Nothing was changed."), "Choose again") { pickBackup() }
        else choices("Bring back a backup", found.map { (folder, place, name) -> backupDate(name) + (if (folder.isEmpty()) "" else " \u00b7 $folder") to { offerBackup(place, name) } })
    }
}

private fun MainActivity.offerBackup(place: BackupPlace, name: String) {
    dialog("Bring this backup back?", label("${backupDate(name)}\n\nFolio adds what is missing here and mends what is damaged. Nothing you wrote since is replaced, and what is in Trash stays there."), "Bring back") {
        saved {
            notice("Bringing the backup back\u2026")
            work({ Backups.bringBack(store, place, name) }, failure = { dialog("The backup was not brought back", label("It is damaged, it could not be read to its end, or there is too little free space. Your notes were not changed. Free some space or try another backup.")) }, long = true) { back ->
                refresh()
                dialog(if (back.complete) "The backup is back" else "The backup is back, with gaps", label(back.summary), "Open Library") { library() }
            }
        }
    }
}

internal fun MainActivity.importArchive(uri: Uri) = saved {
    notice("Checking archive…")
    work({ requireNotNull(contentResolver.openInputStream(uri)).buffered().use { input ->
            // One note from an iPad or iPhone, or a whole archive: told apart by how the file begins.
            input.mark(64); val first = ByteArray(32).let { b -> b.copyOf(maxOf(0, input.read(b))) }; input.reset()
            if (folio.store.Handoff.looksLikeNote(first)) "“${folio.store.Handoff(store).read(input).title}” is in this library now" else "Imported ${store.importArchive(input)} changes" } },
        failure = {
            // A backup has its PDFs in the folder it lies in, so its file alone is not the whole of it.
            if (it.message == "Missing attachment") dialog("This is a backup", label("Its PDFs are in the folder it lies in. Choose that folder to bring everything back. Nothing was changed yet."), "Choose the folder") { pickBackup() }
            else notice((it as? folio.correct.Said)?.message ?: "Archive could not be imported. Check file integrity and free space.") }, long = true) {
        notice(it)
        refresh()
        library()
    }
}

internal fun MainActivity.receivePaper(uri: Uri,
        destination: PaperDestination = PaperDestination(doc.project, "", doc.localOnly)) {
    val before = doc
    notice("Reading paper…")
    work({
        val hash = requireNotNull(contentResolver.openInputStream(uri)).use { store.putBlob(it) }
        val existing = store.list(true).firstOrNull {
            it.pdfHash == hash && it.project == destination.project && it.localOnly == destination.local &&
                (destination.notebook.isEmpty() || it.notebook == destination.notebook)
        }
        if (existing != null) existing to true else {
            val title = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0)?.substringBeforeLast('.') else null
            }?.take(240)?.takeUnless { it.isBlank() } ?: "Imported paper"
            store.blob(hash).openPaper().use { pdf ->
                require(pdf.pageCount <= MOST_PAGES) { "more than $MOST_PAGES pages" }
                val texts = ArrayList<String>()
                var total = 0
                for (n in 0 until pdf.pageCount) {
                    val text = if (total < MOST_TEXT) pdf.openPage(n).use { p ->
                        runCatching { p.readText() }.getOrDefault("").take(200_000)
                    } else ""
                    texts.add(text)
                    total += text.length
                }
                store.save(Doc(kind = Kind.PDF, title = destination.title.ifBlank { title }, pdfHash = hash, pages = pdf.pageCount,
                    pageText = texts, project = destination.project, notebook = destination.notebook, localOnly = destination.local)).doc to false
            }
        }
    }, failure = { notice(if (it is IllegalArgumentException && "pages" in it.message.orEmpty()) "This PDF has ${it.message}. Divide it and bring in the parts." else "Could not read the PDF. Check access, encryption and free space.") }, long = true) { (paper, duplicate) ->
        // Said, because a search that finds nothing would look like an answer.
        if (!duplicate && paper.pageText.sumOf { it.length } >= MOST_TEXT) notice("The last pages of this long paper cannot be searched.")
        when {
            paper.deleted -> dialog("Already in Trash", label(paper.title), "Restore") { create(paper.copy(deleted = false)) }
            before !== doc -> notice("Paper available in Library")
            else -> {
                if (duplicate) notice("Opened the existing copy")
                open(paper)
            }
        }
    }
}

internal fun MainActivity.splitView() {
    if (split != null) { split = null; render(); return }
    saved {
        work({ store.list() }) { docs ->
            val current = doc
            val menu = mutableListOf<Pair<String, () -> Unit>>()
            if (current.kind == Kind.PDF) {
                val at = page
                menu.add("New notebook beside paper" to {
                    work({ store.save(Doc(title = "Reading notes", project = current.project, localOnly = current.localOnly)).doc }) {
                        open(it, withPaper = current, at = at)
                    }
                })
                for (item in docs.filter { it.kind != Kind.PDF }) menu.add(item.title to { open(item, withPaper = current, at = at) })
            } else {
                for (paper in docs.filter { it.kind == Kind.PDF }) {
                    menu.add(paper.title to {
                        split = paper
                        splitNumber = prefs.getInt("page.${paper.id}", 0).coerceIn(0, paper.pages - 1)
                        render()
                    })
                }
                menu.add("Import a PDF" to { pick(false) })
            }
            choices("Read beside notes", menu)
        }
    }
}
