import folio.Doc;
import folio.Store;
import java.io.*;
import java.util.*;
import java.util.stream.Collectors;

/** Compile separately against each packaged Folio version. Only synthetic profiles. */
class CheckUpgrade {
    static Map<String, Doc> documents(Store s) {
        return s.list(true).stream().collect(Collectors.toMap(Doc::getId, d -> d));
    }

    public static void main(String[] args) throws Exception {
        var root = new File(args[0]);
        var database = new File(root,"database");
        var archive = new File(root,"old.folio");
        if ("create".equals(args[1])) {
            if (database.exists() || archive.exists()) throw new IOException("Use an empty profile");
            try (var old = new Store(database); var out = new FileOutputStream(archive)) {
                old.sample();
                old.exportArchive(out, Set.of(), false);
            }
            return;
        }
        try (var reopened = new Store(database);
             var restored = new Store(new File(root,"restored"));
             var in = new FileInputStream(archive)) {
            restored.importArchive(in, false);
            var expected = documents(reopened);
            if (expected.isEmpty() || !expected.equals(documents(restored)) ||
                !reopened.inventory().equals(restored.inventory()) ||
                expected.get("sample-notes").getStrokes().isEmpty())
                throw new AssertionError("Upgrade and restore differed");
            System.out.println("Matched prior database and archive, including ink and inventory.");
        }
    }
}
