package studio.folio.tablet;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/** A plain folder behind Android's document API. Java, because it runs in the test package's own process without Kotlin. */
public class TestFolderProvider extends DocumentsProvider {
    private static final String[] COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_LAST_MODIFIED};
    private File root() { File f = new File(getContext().getFilesDir(), "folder"); f.mkdirs(); return f; }
    private File file(String id) throws FileNotFoundException {
        File f = id.equals("root") ? root() : new File(root(), id.substring("root/".length()));
        try { if (!f.getCanonicalPath().startsWith(root().getCanonicalPath())) throw new FileNotFoundException(id); }
        catch (FileNotFoundException e) { throw e; } catch (IOException e) { throw new FileNotFoundException(id); }
        return f;
    }
    private String id(File f) { String p = f.getPath().substring(root().getPath().length()); return "root" + p; }
    private void put(MatrixCursor c, File f) {
        c.newRow().add(Document.COLUMN_DOCUMENT_ID, id(f)).add(Document.COLUMN_DISPLAY_NAME, f.getName()).add(Document.COLUMN_SIZE, f.length())
            .add(Document.COLUMN_MIME_TYPE, f.isDirectory() ? Document.MIME_TYPE_DIR : "application/octet-stream")
            .add(Document.COLUMN_FLAGS, Document.FLAG_SUPPORTS_WRITE | Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME | Document.FLAG_DIR_SUPPORTS_CREATE)
            .add(Document.COLUMN_LAST_MODIFIED, f.lastModified());
    }
    private static void need(boolean ok, String what) throws FileNotFoundException { if (!ok) throw new FileNotFoundException(what); }
    private static boolean remove(File f) { File[] all = f.listFiles(); if (all != null) for (File c : all) remove(c); return f.delete(); }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor queryRoots(String[] projection) { return new MatrixCursor(new String[]{Root.COLUMN_ROOT_ID}); }
    @Override public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        File f = file(documentId); need(f.exists(), documentId);
        MatrixCursor c = new MatrixCursor(projection != null ? projection : COLUMNS); put(c, f); return c;
    }
    @Override public Cursor queryChildDocuments(String parent, String[] projection, String sort) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : COLUMNS);
        File[] all = file(parent).listFiles(); if (all != null) for (File f : all) put(c, f);
        return c;
    }
    @Override public boolean isChildDocument(String parent, String child) { return child.equals(parent) || child.startsWith(parent + "/"); }
    @Override public String createDocument(String parent, String mime, String name) throws FileNotFoundException {
        File f = new File(file(parent), name);
        try { need(Document.MIME_TYPE_DIR.equals(mime) ? f.mkdir() : f.createNewFile(), name); } catch (FileNotFoundException e) { throw e; } catch (IOException e) { throw new FileNotFoundException(name); }
        return id(f);
    }
    @Override public String renameDocument(String documentId, String name) throws FileNotFoundException {
        File f = file(documentId), to = new File(f.getParentFile(), name); need(f.renameTo(to), name); return id(to);
    }
    @Override public void deleteDocument(String documentId) throws FileNotFoundException { need(remove(file(documentId)), documentId); }
    @Override public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal) throws FileNotFoundException {
        return ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode));
    }
}
