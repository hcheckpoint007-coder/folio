package studio.folio.tablet

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import folio.BackupPlace
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * F4: a folder the person picked in Android's own picker. Folio keeps to one subfolder it makes there.
 * Everything goes through the provider, so it also works for a card, a USB drive or a cloud folder.
 */
internal class TreePlace(private val resolver: ContentResolver, private val tree: Uri, private val folder: String) : BackupPlace {
    private class Entry(val id: String, val name: String, val size: Long, val directory: Boolean)

    private fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)
    private fun children(id: String): List<Entry> {
        val out = ArrayList<Entry>()
        val cursor = resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id),
            arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE, Document.COLUMN_MIME_TYPE), null, null, null)
            ?: throw IOException("The folder is not available")
        cursor.use { while (it.moveToNext()) out += Entry(it.getString(0), it.getString(1).orEmpty(), if (it.isNull(2)) -1 else it.getLong(2),
            it.getString(3) == Document.MIME_TYPE_DIR) }
        return out
    }
    /** The id of this copy's folder, or of its `dir`; null when it is not there and `make` is false. */
    private fun at(dir: String, make: Boolean): String? {
        var id = DocumentsContract.getTreeDocumentId(tree)
        for (name in listOf(folder, dir).filter { it.isNotEmpty() }) {
            id = children(id).firstOrNull { it.directory && it.name == name }?.id ?: if (!make) return null
                else DocumentsContract.createDocument(resolver, uri(id), Document.MIME_TYPE_DIR, name)?.let(DocumentsContract::getDocumentId)
                    ?: throw IOException("The folder cannot be written to")
        }
        return id
    }
    private fun find(dir: String, name: String) = at(dir, false)?.let { id -> children(id).firstOrNull { !it.directory && it.name == name } }

    /** The folders right inside the one that was picked. */
    fun folders(): List<String> = children(DocumentsContract.getTreeDocumentId(tree)).filter { it.directory }.map { it.name }

    override fun list(dir: String) = at(dir, false)?.let { id -> children(id).filter { !it.directory }.associate { it.name to it.size } }.orEmpty()
    override fun read(dir: String, name: String): InputStream =
        find(dir, name)?.let { resolver.openInputStream(uri(it.id)) } ?: throw IOException("$name is not there")

    override fun put(dir: String, name: String, source: File) {
        val parent = at(dir, true)!!
        children(parent).filter { !it.directory && it.name == name }.forEach { DocumentsContract.deleteDocument(resolver, uri(it.id)) }
        val made = DocumentsContract.createDocument(resolver, uri(parent), "application/octet-stream", name) ?: throw IOException("The folder cannot be written to")
        try {
            val file = resolver.openFileDescriptor(made, "w") ?: throw IOException("The folder cannot be written to")
            file.use { f -> FileOutputStream(f.fileDescriptor).use { out -> source.inputStream().use { it.copyTo(out, 64 * 1024) }
                out.flush(); runCatching { f.fileDescriptor.sync() } } }
            // Some providers change a name they are given; this copy would then never be found again.
            if (find(dir, name) == null) throw IOException("The folder changed the name of $name")
        } catch (e: Exception) { runCatching { DocumentsContract.deleteDocument(resolver, made) }; throw e }
    }
    override fun rename(dir: String, from: String, to: String): Boolean {
        val entry = find(dir, from) ?: return false
        find(dir, to)?.let { DocumentsContract.deleteDocument(resolver, uri(it.id)) }
        return runCatching { DocumentsContract.renameDocument(resolver, uri(entry.id), to) }.isSuccess && find(dir, to) != null
    }
    override fun delete(dir: String, name: String) { find(dir, name)?.let { DocumentsContract.deleteDocument(resolver, uri(it.id)) } }
}
