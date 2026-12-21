package studio.folio.tablet

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.view.View
import folio.Doc
import folio.Kind
import folio.capture.Capture
import java.io.File
import java.io.FileOutputStream

/** What another app shared with Folio, as far as the intent says. Nothing is read from it yet. */
internal sealed class Shared {
    data class Pdf(val uri: Uri) : Shared()
    data class Image(val uri: Uri) : Shared()
    data class Text(val incoming: Capture.Incoming) : Shared()
}

private val imageTypes = setOf("image/png", "image/jpeg", "image/webp", "image/heic", "image/heif", "image/gif")

/** The item in a user-initiated share, or null for anything else, including files from outside a content provider. */
internal fun sharedItem(intent: Intent): Shared? {
    if (intent.action != Intent.ACTION_SEND) return null
    val type = intent.type?.lowercase() ?: return null
    fun stream(): Uri? = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.takeIf { it.scheme == "content" }
    return when {
        type == "application/pdf" -> stream()?.let { Shared.Pdf(it) }
        type in imageTypes -> stream()?.let { Shared.Image(it) }
        type == "text/plain" -> {
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            if (text.isNullOrBlank()) null
            else Shared.Text(Capture.Incoming(text.take(Capture.MAX_TEXT + 1), intent.getStringExtra(Intent.EXTRA_SUBJECT)?.take(1000)))
        }
        else -> null
    }
}

internal fun MainActivity.receiveShared(item: Shared) = when (item) {
    is Shared.Pdf -> previewPdf(item.uri)
    is Shared.Text -> previewText(item.incoming)
    is Shared.Image -> previewImage(item.uri)
}

/** The destination row every capture shows: a project, and whether what is saved there leaves this tablet. */
private fun MainActivity.destination(box: android.widget.LinearLayout, initial: String = Capture.INBOX): () -> Pair<String, Boolean> {
    val project = field("Project", initial).apply { contentDescription = "Save in project" }
    val privacy = label("", 13, colors.soft).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    fun chosen() = project.text.toString().trim().ifBlank { Capture.INBOX }
    fun describe() { privacy.text = if (store.isProtected(chosen())) "Private project: stays on this tablet, out of sync and shared exports."
        else "Syncs to your paired devices like your other notes." }
    project.addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: android.text.Editable?) = describe()
    })
    describe()
    box.mount(label("Save in", 13, colors.soft), FILL); box.mount(project, FILL); box.mount(privacy, FILL)
    return { chosen().let { it to store.isProtected(it) } }
}

private fun MainActivity.previewText(incoming: Capture.Incoming) {
    val parts = try { Capture.parts(incoming) } catch (e: Capture.Refused) { notice(e.message ?: "Nothing to save."); return }
    val box = column()
    val title = field("Title", parts.title).apply { contentDescription = "Title" }
    box.mount(title, FILL)
    if (parts.quote.isNotEmpty()) box.mount(label(parts.quote.take(600) + if (parts.quote.length > 600) "…" else "", 15, colors.ink, serif = true)
        .apply { setPadding(dp(12), dp(8), 0, dp(8)); contentDescription = "Quoted: ${parts.quote.take(600)}" }, FILL)
    box.mount(label(parts.url?.let { "Source: $it" } ?: "No source link was shared.", 13, colors.soft).apply {
        // Shown as text only: nothing is opened or fetched from here.
        setTextIsSelectable(true)
    }, FILL)
    val own = field("Your observation (optional)", multi = true).apply { contentDescription = "Your observation" }
    box.mount(own, FILL)
    val where = destination(box)
    dialog(if (parts.isLinkOnly) "Save Link" else "Save Passage", box, "Save") {
        val (project, local) = where()
        val doc = Capture.note(parts, own.text.toString(), project, local, title = title.text.toString())
        work({ store.save(doc).doc }, failure = { notice("Could not save. Nothing was added.") }) { saved -> captured(saved) }
    }
}

/** A shared PDF shows its name, size and destination like anything else that is shared. It is read only after Save. */
private fun MainActivity.previewPdf(uri: Uri) {
    val (name, size) = runCatching { contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) to (if (it.isNull(1)) -1L else it.getLong(1)) else null } }.getOrNull() ?: (null to -1L)
    val box = column()
    val title = field("Title", Capture.fileTitle(name, "Shared paper")).apply { contentDescription = "Title" }
    box.mount(title, FILL)
    box.mount(label("PDF" + (if (size >= 0) ", ${android.text.format.Formatter.formatShortFileSize(this, size)}" else "") +
        ". A copy is kept in Folio; the original is not changed. If this PDF is already here, that copy opens.", 13, colors.soft), FILL)
    val where = destination(box)
    dialog("Save Paper", box, "Save") {
        val (project, local) = where()
        receivePaper(uri, PaperDestination(project, "", local, title.text.toString().trim()))
    }
}

private fun MainActivity.previewImage(uri: Uri) {
    val name = runCatching { contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
    val box = column()
    val title = field("Title", Capture.fileTitle(name, "Shared image")).apply { contentDescription = "Title" }
    box.mount(title, FILL)
    box.mount(label("Saved as a one-page paper. Location and camera details in the file are not kept.", 13, colors.soft), FILL)
    val where = destination(box)
    dialog("Save Image", box, "Save") {
        val (project, local) = where()
        notice("Saving image…")
        work({ imagePaper(uri, title.text.toString().trim().ifBlank { "Shared image" }, project, local) }, failure = { e ->
            notice(when (e) {
                is Capture.Refused -> e.message ?: "This image cannot be saved."
                is SecurityException -> "Folio can no longer read this image. Share it again."
                else -> "Could not read the image. Nothing was added."
            })
        }) { saved -> captured(saved) }
    }
}

/**
 * Decodes the image within the limits, places it on a single PDF page in a private staging file, stores
 * that, and only then records the note, so a failure at any step leaves no note behind. Re-encoding the
 * pixels drops EXIF, so no location or device details travel with it.
 */
private fun MainActivity.imagePaper(uri: Uri, title: String, project: String, local: Boolean): Doc {
    val declared = contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
        if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
    }
    Capture.checkImage(declared, 1, 1)
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
        Capture.checkImage(declared, info.size.width, info.size.height)
        decoder.setTargetSampleSize(Capture.sampleSize(info.size.width, info.size.height))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    val staging = File(cacheDir, "capture").apply { mkdirs() }
    val file = File.createTempFile("image", ".pdf", staging)
    try {
        val long = 842f; val scale = long / maxOf(bitmap.width, bitmap.height)
        val pdf = PdfDocument()
        try {
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(maxOf(1, (bitmap.width * scale).toInt()), maxOf(1, (bitmap.height * scale).toInt()), 1).create())
            page.canvas.drawBitmap(bitmap, null, RectF(0f, 0f, page.info.pageWidth.toFloat(), page.info.pageHeight.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
            pdf.finishPage(page)
            FileOutputStream(file).use { out -> pdf.writeTo(out); out.fd.sync() }
        } finally { pdf.close(); bitmap.recycle() }
        val hash = file.inputStream().use { store.putBlob(it) }
        return store.save(Doc(title = title, kind = Kind.PDF, pdfHash = hash, pages = 1, pageText = listOf(""),
            project = project, localOnly = local)).doc
    } finally { file.delete() }
}

private fun MainActivity.captured(saved: Doc) {
    refresh()
    notice("Saved to ${saved.project}")
}

/** The launcher shortcut's action: one step to a new quick note, without reading the clipboard. */
internal const val QUICK_NOTE = "studio.folio.tablet.QUICK_NOTE"

/** Offers "Quick note" on the launcher icon. It opens a new note and reads nothing in the background. */
internal fun MainActivity.offerQuickNoteShortcut() {
    val manager = getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
    if (manager.dynamicShortcuts.any { it.id == "quick_note" }) return
    val shortcut = android.content.pm.ShortcutInfo.Builder(this, "quick_note")
        .setShortLabel("Quick note").setLongLabel("New quick note in Inbox")
        .setIcon(android.graphics.drawable.Icon.createWithResource(this, R.drawable.icon))
        .setIntent(Intent(this, MainActivity::class.java).setAction(QUICK_NOTE).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        .build()
    runCatching { manager.addDynamicShortcuts(listOf(shortcut)) }
}

/**
 * The Capture Inbox: what arrived in Inbox, grouped by the day it arrived. Each item can be filed into a
 * project, cited in the open note or draft, or put in Trash, and the last of those can be undone.
 */
internal fun MainActivity.captureInbox() {
    val box = column()
    val undoRow = row()
    val list = column()
    box.mount(undoRow, FILL); box.mount(list, FILL)
    var dialogRef: android.app.AlertDialog? = null
    fun refill() {
        list.removeAllViews()
        work({
            val items = store.list(false).filter { it.project.equals(Capture.INBOX, ignoreCase = true) && !it.deleted }
            val byId = items.associateBy { it.id }
            Capture.byDay(store.addedAt(byId.keys)).map { (day, ids) -> day to ids.mapNotNull(byId::get) }
        }, failure = { list.mount(label("The Inbox could not be read.", 14, colors.soft), FILL) }) { groups ->
            if (groups.isEmpty()) list.mount(label("Nothing in Inbox. Shared text, links and images arrive here.", 14, colors.soft), FILL)
            for ((day, docs) in groups) {
                list.mount(label(day, 13, colors.soft).apply { isAccessibilityHeading = true; setPadding(0, dp(14), 0, dp(4)) }, FILL)
                for (item in docs) list.mount(inboxRow(item, onChange = { before, done ->
                    undoRow.removeAllViews()
                    undoRow.mount(label(done, 13, colors.soft).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, 0, WRAP, 1f)
                    undoRow.mount(button("Undo") {
                        work({ store.save(before) }, failure = { notice("Could not undo.") }) { undoRow.removeAllViews(); refresh(); refill() }
                    })
                    refresh(); refill()
                }, onOpen = { dialogRef?.dismiss(); open(it) }), FILL)
            }
        }
    }
    refill()
    dialogRef = dialog("Inbox", box)
}

private fun MainActivity.inboxRow(item: Doc, onChange: (before: Doc, done: String) -> Unit, onOpen: (Doc) -> Unit): View {
    val entry = column().apply { setPadding(0, dp(6), 0, dp(6)) }
    val title = label(item.title, 16).apply { minHeight = dp(48); gravity = android.view.Gravity.CENTER_VERTICAL; setOnClickListener { onOpen(item) }; contentDescription = "Open ${item.title}" }
    entry.mount(title, FILL)
    val detail = when {
        item.kind == Kind.PDF -> "Paper, ${item.pages} page${if (item.pages == 1) "" else "s"}"
        item.source.url.isNotEmpty() -> item.source.url
        else -> item.text.lineSequence().firstOrNull { it.startsWith("> ") }?.removePrefix("> ")?.take(120) ?: "Note"
    }
    entry.mount(label(detail, 13, colors.soft).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, FILL)
    val actions = row()
    actions.mount(button("File…") {
        val box = column()
        val where = field("Project", "").apply { contentDescription = "Project to file into" }
        box.mount(where, FILL)
        val known = store.gallery(folio.GalleryFilter()).projects.filterNot { it.equals(Capture.INBOX, true) }
        if (known.isNotEmpty()) box.mount(label("Projects: " + known.take(12).joinToString(", "), 13, colors.soft), FILL)
        box.mount(label("Filing into a protected project keeps the item on this tablet.", 13, colors.soft), FILL)
        dialog("File “${item.title}”", box, "File") {
            val project = where.text.toString().trim().ifBlank { return@dialog }
            val match = known.firstOrNull { it.equals(project, true) } ?: project
            work({ store.save(item.copy(project = match)) }, failure = { notice("Could not file it.") }) { onChange(item, "Filed in $match.") }
        }
    })
    actions.mount(button("Cite") {
        val target = editor
        if (target == null || doc.id == item.id) { notice("Open a note or draft to cite this in."); return@button }
        val link = if (item.source.url.isNotEmpty()) "[${folio.research.linkText(item.title).ifBlank { "Source" }}](${item.source.url})" else folio.research.docLink(item)
        val at = target.selectionEnd.coerceIn(0, target.text.length)
        val text = target.text.toString()
        val fitted = folio.research.fitInsertion(text.substring(0, at), text.substring(at), link)
        target.text.insert(at, fitted)
        target.setSelection(at + fitted.length)
        notice("Cited in “${doc.title}”")
    })
    actions.mount(button("Remove") {
        work({ store.save(item.copy(deleted = true)) }, failure = { notice("Could not remove it.") }) { onChange(item, "Moved “${item.title}” to Trash.") }
    })
    entry.mount(actions, FILL)
    return entry
}
