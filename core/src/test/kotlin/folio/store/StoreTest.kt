package folio

import folio.research.opening
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

internal fun profiles(run: (File) -> Unit) {
    val work = File("build/tmp").apply { mkdirs() }
    val root = Files.createTempDirectory(work.toPath(), "folio-store-").toFile()
    try {
        run(root)
    } finally {
        root.deleteRecursively()
    }
}

internal fun Store.bundle(known: Set<String> = emptySet(), sync: Boolean = false): ByteArray =
    ByteArrayOutputStream().also { exportArchive(it, known, sync) }.toByteArray()

internal fun Store.deliver(to: Store) = to.importArchive(bundle(to.inventory(), sync = true).inputStream(), sync = true)

class StoreTest {
    @Test fun inkEditsKeepTheSearchProjectionAndTranscriptsInStep() = profiles { home ->
        for (fallback in listOf(false, true)) {
            val root = File(home, fallback.toString())
            val initial = Doc(id = "paper", pages = 2, pageText = listOf("preface", "quartz"),
                strokes = listOf(Stroke(id = "one", transcript = "firstword")))
            val mark = Stroke(id = "second", page = 1)
            val annotated = initial.copy(strokes = initial.strokes + mark)
            val rewritten = annotated.copy(strokes = listOf(initial.strokes.single().copy(
                page = 1, transcript = "replacement"), mark))
            Store(root, fallback).use { store ->
                store.save(initial)
                store.save(annotated, initial)
                assertEquals(annotated, store.search("quartz").single().doc)
                assertEquals(annotated, store.search("type:note").single().doc)
                assertEquals(0, store.search("firstword").single().page)
                store.save(rewritten, annotated)
                assertTrue(store.search("firstword").isEmpty())
                assertEquals(1, store.search("replacement").single().page)
                assertFails { store.save(rewritten.copy(strokes = rewritten.strokes + mark)) }
                assertEquals(rewritten, store.search("").single().doc)
                store.save(rewritten.copy(deleted = true))
                assertTrue(store.search("type:note").isEmpty())
                store.save(rewritten)
            }
            Store(root).use { reopened ->
                assertEquals(rewritten, reopened.search("quartz replacement").single().doc)
                assertEquals(annotated, reopened.history(initial.id)[3].doc)
            }
        }
    }

    @Test fun browsingKeepsHeadsAcrossReplayButNeverServesAnOldPrivacyPolicy() = profiles { home ->
        Store(home).use { store ->
            repeat(98) { store.save(Doc(id = "small-$it")) }
            repeat(2) { i ->
                val big = Doc(id = "large-$i", text = "word ".repeat(1000), pinned = true, project = "sealed")
                repeat(16) { store.save(big.copy(title = "revision-$it")) }
            }
        }
        Store(home).use { store ->
            val first = store.search("")
            assertEquals(100, first.size)
            val second = store.search("type:note")
            first.forEachIndexed { n, hit -> assertSame(hit.doc, second[n].doc) }
            val publicSnapshot = store.inventory()
            assertFails { (publicSnapshot as MutableSet).clear() }
            assertEquals(130, publicSnapshot.size)
            store.protectProject("sealed")
            assertEquals(98, store.inventory().size)
            assertEquals(listOf(true, true), store.search("word").map { it.doc.localOnly })
            val newId = store.save(Doc(id = "new")).id
            assertTrue(newId in store.inventory())
            assertFalse(newId in publicSnapshot)
        }
    }

    @Test fun deltaParentsCannotBeMutatedThroughReturnedLists() = profiles { home ->
        Store(home).use { store ->
            val source = Doc(strokes = sampleInk())
            val saved = store.save(source)
            assertFails { (saved.doc.strokes as MutableList).clear() }
            val cached = store.get(source.id)!!.strokes.first()
            assertFails { (cached.samples as MutableList).clear() }
            val next = store.save(source.copy(title = "Next"))
            assertFails { (next.parents as MutableList).clear() }
            assertEquals(source.strokes, next.doc.strokes)
        }
    }

    @Test fun tabletToMacAndBackWithSourceUnavailable() = profiles { home ->
        val tablet = File(home, "tablet")
        val desktop = File(home, "desktop")
        val base = Store(tablet).use { it.sample() }
        val editedInk = base.strokes.mapIndexed { i, s ->
            if (i == 0) s.copy(dx = 18.125f, dy = -2.6f, scale = 1.04f, group = "axes",
                outlines = listOf(listOf(Point(1.2f, 3.3f), Point(1f, 4f), Point(2f, 6.1f)))) else s
        }
        val edited = base.copy(strokes = editedInk)
        val archive = Store(tablet).use { source ->
            assertEquals(base, source.get(base.id))
            val saved = source.save(edited, base)
            assertEquals(edited, saved.doc)
            assertEquals(edited, source.sample())
            source.bundle()
        }
        val sourceGone = File(home, "offline")
        assertTrue(tablet.renameTo(sourceGone))
        val copy = edited.copy(text = edited.text + "\nMac observation · సమయం")
        val result = Store(desktop).use { target ->
            assertEquals(4, target.importArchive(archive.inputStream()))
            assertEquals(3, target.list().size)
            assertEquals(edited, target.get(base.id))
            assertEquals(0, target.importArchive(archive.inputStream()))
            val paper = assertNotNull(target.get("sample-paper"))
            val hash = assertNotNull(paper.pdfHash)
            assertEquals(hash, target.blob(hash).readBytes().checksum())
            assertEquals(2, paper.pages)
            assertTrue(paper.excerpts.all { it.quote in paper.pageText[it.page] && it.hash == hash })
            val draft = assertNotNull(target.get("sample-draft"))
            assertTrue(paper.excerpts.all { "folio://excerpt/${it.id}" in draft.text })
            target.save(copy, edited)
            target.bundle()
        }
        assertTrue(sourceGone.renameTo(tablet))
        Store(tablet).use {
            assertEquals(1, it.importArchive(result.inputStream()))
            assertEquals(copy, it.get(base.id))
            assertEquals(3, it.history(base.id).size)
        }
        Store(tablet).use { assertEquals(copy, it.get(base.id)) }
    }

    /** Handwritten notes are heavy to read, so a short list asks for few. They must be the first of the long one. */
    @Test fun aShortListIsTheTopOfTheLongOne() = profiles { home ->
        for (fallback in listOf(false, true)) Store(File(home, "short-$fallback"), fallback).use { store ->
            for (i in 0 until 20) store.save(Doc(id = "n$i", title = "Quartz $i", pinned = i == 7, strokes = listOf(Stroke(id = "s$i", transcript = "quartz vein $i"))))
            val all = store.search("quartz").map { it.doc.id to it.snippet }
            assertEquals(20, all.size)
            assertEquals(all.take(3), store.search("quartz", 3).map { it.doc.id to it.snippet })
        }
    }

    /** A listing remembers what it has read. It must still be what a store opened afresh would say, after every kind of change. */
    @Test fun aListingThatRemembersSaysWhatAFreshOneSays() = profiles { home ->
        for (fallback in listOf(false, true)) {
            val root = File(home, "listing-$fallback"); var store = Store(root, fallback)
            fun same(what: String) {
                val (now, trash) = store.list() to store.list(true); assertEquals(now, store.list(), what); store.close()
                store = Store(root, fallback); assertEquals(store.list(), now, what); assertEquals(store.list(true), trash, what)
            }
            try {
                for (i in 0 until 30) store.save(Doc(id = "n$i", title = "Note $i", project = "P${i % 3}", strokes = listOf(Stroke(id = "s$i", samples = listOf(Sample(i.toFloat(), 1f), Sample(2f, 3f))))))
                store.list(); same("first")
                store.list(); var d = store.get("n3")!!
                for (k in 0 until 80) { d = store.save(d.copy(strokes = d.strokes + Stroke(id = "more$k", order = k.toLong(), samples = listOf(Sample(k.toFloat(), 1f), Sample(2f, 3f)))), d).doc; if (k % 9 == 0) assertEquals(d, store.list().single { it.id == "n3" }) }
                same("after writing"); store.list()
                store.save(store.get("n4")!!.copy(deleted = true)); same("in the trash"); store.list(); store.list(true)
                store.save(store.get("n4")!!.copy(deleted = false, pinned = true)); same("back again"); store.list()
                store.protectProject("P1"); assertTrue(store.list().filter { it.project == "P1" }.let { l -> l.isNotEmpty() && l.all { it.localOnly } }, "privacy holds at once"); same("protected")
            } finally { store.close() }
        }
    }

    /** What is held back is found from the predictions alone, whatever is saved, opened, moved to the trash or brought back. */
    @Test fun whatIsHeldBackIsTheSameAsFromTheWholeLibrary() = profiles { home ->
        for (fallback in listOf(false, true)) Store(File(home, "held-$fallback"), fallback).use { store ->
            fun same(what: String, some: Boolean) {
                val whole = folio.research.Held(store.list()); val now = store.held()
                assertEquals(some, !now.none, what); assertEquals(whole.none, now.none, what)
                for (id in listOf("a", "b", "c")) { assertEquals(whole.holds(id), now.holds(id), "$what $id"); assertEquals(whole.passage(id), now.passage(id), "$what passage $id") }
            }
            for (i in 0 until 5) store.save(Doc(id = "n$i", tags = listOf("folio-prediction-like"), strokes = listOf(Stroke(id = "s$i"))))
            same("without any", false)
            val day = java.time.LocalDate.of(2026, 12, 20)
            val made = folio.research.prediction("I expect more", "", "", emptyList(), listOf("folio://doc/a" to "A", "folio://excerpt/b" to "B"), null, day, "Inbox", false)
            val told = store.save(made.copy(id = "p", tags = listOf("x") + made.tags + "y")).doc
            same("one", true); assertTrue(store.held().holds("a")); assertTrue(store.held().passage("b"))
            store.save(Doc(id = "n0", text = "more")); same("after another save", true)
            store.save(told.copy(deleted = true)); same("in the trash", false)
            store.save(told.copy(pinned = true)); same("back again", true)
            store.save(told.opening(day, "")); same("opened", false)
        }
    }

    @Test fun bothSearchEnginesFindUnicodeMetadataAnchorsAndReindex() = profiles { home ->
        for (fallback in listOf(false, true)) {
            val root = File(home, fallback.toString())
            Store(root, fallback).use { store ->
                val notes = store.sample()
                val typed = "A first sentence.\nతెలుగు పదం   Δx + x²\n```\nval s = 1\n```"
                store.save(notes.copy(text = typed))
                assertEquals(typed.indexOf("తెలుగు"), store.search("తెలుగు").single().offset)
                assertEquals("sample-paper", store.search("type:pdf project:\"Field study\" tag:sample author:folio").single().doc.id)
                assertEquals(1, store.search("type:pdf extra").single().page)
                assertEquals(1, store.search("type:pdf halves").single().page)
                assertEquals(0, store.search("type:note minute").single().page)
                assertEquals(1, store.search("type:pdf after:2025-01-01 before:2027-01-01").size)
                assertTrue(store.search("before:2020-01-01").isEmpty())
                assertTrue(store.search("before:bad-date").isEmpty())
                assertTrue(store.search("%%' OR 1=1 --").isEmpty())
                assertTrue(store.search("tag:sam").isEmpty())
                store.rebuildIndex()
                assertEquals(typed, store.search("తెలుగు").single().doc.text)
                store.save(notes.copy(deleted = true))
                assertFalse(store.list().any { it.id == notes.id })
                assertTrue(store.list(true).any { it.id == notes.id })
                assertTrue(store.search("type:note").isEmpty())
                store.save(notes)
                assertEquals(notes, store.search("type:note").single().doc)
            }
            database(root).use { db ->
                val engine = db.strings("SELECT value FROM settings WHERE name='index'").single()
                println("SQLite ${db.strings("SELECT sqlite_version()").single()} engine=$engine fallback=$fallback")
                assertEquals(if (fallback) "plain" else "fts5", engine)
            }
        }
    }

    @Test fun editJournalCrossesCheckpointsAndKeepsExactOrder() = profiles { home ->
        val random = Random(42)
        val history = mutableListOf<Doc>()
        Store(home).use { store ->
            var doc = Doc(text = "one\r\ntwo\n", pageText = listOf("page 1"), strokes = sampleInk())
            repeat(140) { i ->
                val strokes = doc.strokes.toMutableList()
                when (i % 7) {
                    0 -> strokes.shuffle(random)
                    1 -> strokes.removeAt(random.nextInt(strokes.size))
                    2 -> strokes.add(strokes.first().copy(id = "new-$i", dx = random.nextFloat() * 17, order = i.toLong()))
                    3 -> strokes[1] = strokes[1].copy(color = random.nextInt(), width = random.nextFloat() + 0.1f)
                    4 -> doc = doc.copy(text = doc.text + "x \n", pageText = listOf("page $i"))
                    5 -> doc = doc.copy(text = "", pageText = emptyList())
                    6 -> doc = doc.copy(title = "version $i")
                }
                doc = doc.copy(strokes = strokes)
                history.add(doc)
                assertEquals(doc, store.save(doc).doc)
            }
        }
        Store(home).use { reopened ->
            assertEquals(history.last(), reopened.list().single())
            assertEquals(history.asReversed(), reopened.history(history.first().id).map { it.doc })
        }
    }

    @Test fun profileIdentityStableAndNeverRestoredFromBackup() = profiles { home ->
        val dir = File(home, "a")
        val id = Store(dir).use { it.sample(); it.device }
        val archive = Store(dir).use { assertEquals(id, it.device); it.bundle() }
        Store(File(home, "b")).use {
            val initial = it.device
            it.importArchive(archive.inputStream())
            assertNotEquals(id, it.device)
            assertEquals(initial, it.device)
            assertFails { it.save(Doc(id = "../escape")) }
            assertFails { it.save(Doc(strokes = listOf(Stroke("same"), Stroke("same")))) }
            assertFails { it.save(Doc(strokes = listOf(Stroke(scale = Float.NaN)))) }
        }
    }
}
