import folio.*;
import java.io.*;
import java.lang.reflect.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;

/** Seeds a synthetic tablet library with an older Folio and compares it after an upgrade. Never a real profile. */
class CheckTabletUpgrade {
    /** Kotlin's copy() without naming every argument. Data class fields are in constructor order. */
    @SuppressWarnings("unchecked")
    static <T> T with(T value, Object... changes) throws Exception {
        var fields = Arrays.stream(value.getClass().getDeclaredFields())
            .filter(f -> !Modifier.isStatic(f.getModifiers())).toList();
        var args = new Object[fields.size()];
        for (int i = 0; i < args.length; i++) {
            fields.get(i).setAccessible(true);
            args[i] = fields.get(i).get(value);
            for (int c = 0; c < changes.length; c += 2)
                if (fields.get(i).getName().equals(changes[c])) args[i] = changes[c + 1];
        }
        for (var method : value.getClass().getDeclaredMethods())
            if (method.getName().equals("copy") && method.getParameterCount() == args.length)
                return (T) method.invoke(value, args);
        throw new NoSuchMethodException("copy");
    }

    static void seed(File root) throws Exception {
        try (var store = new Store(root)) {
            store.sample();
            var sample = store.get("sample-notes");
            for (int n = 0; n < 40; n++) {
                int pages = 1 + n % 5;
                var ink = new ArrayList<Stroke>();
                for (int page = pages - 1; page >= 0; page--) for (var stroke : sample.getStrokes())
                    ink.add(with(stroke, "id", "ink-" + n + "-" + page + "-" + stroke.getOrder(), "page", page,
                        "color", n % 2 == 0 ? stroke.getColor() : 0xff2457a6, "dx", n * .5f, "dy", page * 2f));
                var note = with(sample, "id", "note-" + n, "title", "Upgrade note " + n, "strokes", ink, "pages", pages,
                    "project", n % 3 == 0 ? "Inbox" : "Project " + n % 4, "notebook", "Notebook " + n % 6,
                    "pinned", n % 10 == 0, "localOnly", n % 9 == 4, "deleted", n % 13 == 12,
                    "bookmarks", n % 4 == 0 ? List.of(pages - 1) : List.of(), "text", "Typed text " + n + " — ünïcode ∑ ✓");
                store.save(note);
                // A second revision, so history is exercised as well as the newest copy.
                store.save(with(note, "text", note.getText() + "\nRevised"), note);
            }
        }
        System.out.println("Seeded " + root);
    }

    static Map<String, Doc> documents(Store store) {
        var map = new TreeMap<String, Doc>();
        for (var doc : store.list(true)) map.put(doc.getId(), doc);
        return map;
    }

    static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }

    static void compare(File before, File after) throws Exception {
        try (var old = new Store(before); var now = new Store(after)) {
            var expected = documents(old);
            var actual = documents(now);
            int strokes = 0, pages = 0, revisions = 0, files = 0;
            require(expected.size() > 40, "The older library is incomplete: " + expected.size());
            for (var entry : expected.entrySet()) {
                var doc = entry.getValue();
                require(doc.equals(actual.get(entry.getKey())), "Changed or missing: " + entry.getKey());
                var history = new HashSet<String>();
                for (var revision : now.history(entry.getKey())) history.add(revision.getId());
                for (var revision : old.history(entry.getKey())) { require(history.contains(revision.getId()), "Lost history"); revisions++; }
                strokes += doc.getStrokes().size(); pages += doc.getPages();
                if (doc.getPdfHash() != null) {
                    var bytes = Files.readAllBytes(now.blob(doc.getPdfHash()).toPath());
                    require(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).equals(doc.getPdfHash()), "Damaged PDF");
                    files++;
                }
            }
            require(now.inventory().containsAll(old.inventory()), "Lost stored objects");
            System.out.printf("Matched %d notes, %d pages, %d strokes, %d revisions, %d PDF, %d notes added since.%n",
                expected.size(), pages, strokes, revisions, files, actual.size() - expected.size());
        }
    }

    static int strokes(File root) throws Exception {
        try (var store = new Store(root)) { return store.list(true).stream().mapToInt(d -> d.getStrokes().size()).sum(); }
    }

    static void restore(File archive, File source, File empty) throws Exception {
        require(!empty.exists(), "Restore into an empty folder");
        try (var target = new Store(empty); var input = new FileInputStream(archive)) { target.importArchive(input, false, null); }
        compare(source, empty);
    }

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "seed" -> seed(new File(args[1]));
            case "compare" -> compare(new File(args[1]), new File(args[2]));
            case "grew" -> {
                int first = strokes(new File(args[1])), second = strokes(new File(args[2]));
                require(second > first, "Nothing written in the app was saved: " + first + " then " + second);
                System.out.println("The app saved " + (second - first) + " new strokes.");
            }
            case "restore" -> restore(new File(args[1]), new File(args[2]), new File(args[3]));
            default -> throw new IllegalArgumentException(args[0]);
        }
    }
}
