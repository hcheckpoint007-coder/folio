package folio.fixtures

import folio.*
import folio.fixtures.ResearchFixture as F
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The fixture is only useful if it is exactly what it says it is, every time. */
class ResearchFixtureTest {
    private fun <T> library(loseFile: Boolean = true, block: (Store, F.Library) -> T): T {
        var result: T? = null
        profiles { home -> Store(File(home, "fixture")).use { store -> result = block(store, F.build(store, loseFile)) } }
        @Suppress("UNCHECKED_CAST") return result as T
    }

    @Test fun everyBuildIsTheSameLibraryWithTheSameBytes() {
        val first = library { _, lib -> lib.docs to lib.blobs }
        val second = library { _, lib -> lib.docs to lib.blobs }
        assertEquals(first.second, second.second, "Generated papers have the same content hash on every build")
        assertEquals(first.first, second.first, "Every document, stroke and excerpt is the same")
        assertTrue(F.paperBytes(F.PAPER_A).contentEquals(F.paperBytes(F.PAPER_A)))
    }

    @Test fun thePapersAreWellFormedPdfsWithTheFeaturesTheyClaim() = library { store, lib ->
        for (id in lib.present.keys) {
            val bytes = store.blob(lib.blobs.getValue(id)).readBytes()
            assertTrue(bytes.contentEquals(F.paperBytes(id)), "$id is stored as generated")
            val pdf = String(bytes, Charsets.US_ASCII)
            assertTrue(pdf.startsWith("%PDF-1.4\n") && pdf.endsWith("%%EOF\n"))
            // Every cross-reference entry points at the object it names.
            val xref = pdf.substringAfterLast("startxref\n").substringBefore("\n").toInt()
            val entries = pdf.substring(xref).lines().drop(3).takeWhile { it.matches(Regex("\\d{10} 00000 n ")) }
            assertTrue(entries.isNotEmpty())
            entries.forEachIndexed { i, entry ->
                assertTrue(pdf.startsWith("${i + 1} 0 obj\n", entry.take(10).toInt()), "$id object ${i + 1}")
            }
            assertTrue(pdf.contains("/Count ${lib[id].pages} >>"), "$id has the page count its document records")
        }
        val scan = String(F.paperBytes(F.SCAN), Charsets.US_ASCII)
        assertTrue(scan.contains("/Rotate 90") && scan.contains("BI /W 96 /H 128"), "The scan is a rotated picture")
        assertFalse(scan.contains(") Tj"), "The scan has no text layer")
        assertEquals(listOf(""), lib[F.SCAN].pageText)
        val revised = String(F.paperBytes(F.REVISED_A), Charsets.US_ASCII)
        assertTrue(revised.contains("/PageLabels << /Nums [0 << /S /r /St 1 >> 1 << /S /D /St 101 >>] >>"))
    }

    @Test fun eachPassageIsOnItsPageAndMovesInTheRevisedEdition() = library { _, lib ->
        for (paper in listOf(F.PAPER_A, F.PAPER_B)) for (excerpt in lib[paper].excerpts) {
            assertTrue(excerpt.quote in lib[paper].pageText[excerpt.page], "${excerpt.id} quotes its own page")
            assertEquals(lib[paper].pdfHash, excerpt.hash)
            for (r in excerpt.rects) assertTrue(r.left in 0f..1f && r.right in 0f..1f && r.top in 0f..1f &&
                r.bottom in 0f..1f && r.left < r.right && r.top < r.bottom, "${excerpt.id} has a valid region")
        }
        val a1 = lib[F.PAPER_A].excerpts.first { it.id == "fx-a1" }
        val revised = lib[F.REVISED_A]
        assertEquals(F.DOI_A, revised.source.doi, "Both editions share a DOI")
        assertNotEquals(lib[F.PAPER_A].pdfHash, revised.pdfHash, "but not a file")
        assertEquals(a1.page + 1, revised.pageText.indexOfFirst { a1.quote in it },
            "The passage is one physical page later in the revised edition, where it is printed as page 102")
        val (conflicting, supporting) = listOf(F.PAPER_A, F.PAPER_B).flatMap { lib[it].excerpts }.partition { it.role == "Conflict" }
        assertTrue(conflicting.isNotEmpty() && supporting.isNotEmpty() && (conflicting + supporting).all { it.claim == F.CLAIM },
            "The two papers support and contradict the same claim")
    }

    @Test fun theMissingAttachmentIsMissing() = library { store, lib ->
        val missing = lib[F.MISSING]
        assertEquals(F.missingHash, missing.pdfHash)
        assertTrue(missing.pdfHash!!.matches(Regex("[0-9a-f]{64}")))
        assertFalse(store.blob(missing.pdfHash).exists(), "Its file is gone from the library")
        assertTrue(lib.present.values.none { it == missing.pdfHash })
        assertEquals(missing, store.get(F.MISSING), "while the document itself still opens")
    }

    @Test fun thePrivateMarkerNeverLeavesBySyncButAManualArchiveKeepsIt() = library(loseFile = false) { store, _ ->
        assertTrue(store.isProtected(F.PRIVATE))
        fun Store.marked() = list().filter { doc ->
            F.MARKER in doc.text || doc.strokes.any { F.MARKER in it.transcript }
        }.map { it.id }
        assertEquals(listOf(F.PRIVATE_NOTE), store.marked(), "Only the private note carries the marker")
        profiles { home ->
            Store(File(home, "peer")).use { peer ->
                peer.importArchive(ByteArrayInputStream(store.bundle(sync = true)), sync = true)
                assertTrue(peer.get(F.DRAFT) != null, "Sync carried the shared project")
                assertEquals(emptyList(), peer.marked(), "and nothing from the private one")
            }
            Store(File(home, "restore")).use { restore ->
                val archive = ByteArrayOutputStream().also { store.exportArchive(it) }.toByteArray()
                restore.importArchive(ByteArrayInputStream(archive))
                assertEquals(listOf(F.PRIVATE_NOTE), restore.marked(),
                    "A full archive is the owner's complete backup, private notes included, as PRIVACY.md says")
            }
        }
    }

    @Test fun theBlankSheetsLookAlikeAndOnlyTheOracleTellsThemApart() = library { store, lib ->
        val blanks = store.get(F.BLANKS)!!
        assertEquals(2, blanks.pages)
        assertTrue(blanks.strokes.isEmpty() && blanks.bookmarks.isEmpty() && blanks.excerpts.isEmpty())
        val sheets = lib.sheets
        assertNotEquals(sheets.a, sheets.b)
        assertEquals(0, sheets.where(store, sheets.a)); assertEquals(1, sheets.where(store, sheets.b))
        store.save(store.changePages(blanks, PageEdit.MOVE, 1, 0))
        assertEquals(0, sheets.where(store, sheets.b), "After the move, original sheet B is first")
        assertEquals(1, sheets.where(store, sheets.a))
        assertEquals(blanks.copy(pageIds = emptyList()), store.get(F.BLANKS)!!.copy(pageIds = emptyList()),
            "and nothing visible changed")
    }

    @Test fun theEnglishAndTeluguDraftComesBackExactlyAndIsFound() = library { store, lib ->
        val draft = store.get(F.DRAFT)!!
        assertEquals(lib[F.DRAFT].text, draft.text)
        assertTrue("ఉదయం పక్షుల సందర్శనలు పెరుగుతాయా?" in draft.text)
        assertTrue(store.search("sunrise").any { it.doc.id == F.DRAFT }, "English words are found")
        assertTrue(store.search("పక్షుల").any { it.doc.id == F.DRAFT }, "Telugu words are found")
        assertTrue(store.search("visits by hour").any { it.doc.id == F.GRAPH }, "The reviewed caption is found")
    }

    @Test fun aTwoHundredPageNotebookSavesAndReopensWhole() = profiles { home ->
        val notebook = F.largeNotebook()
        val started = System.nanoTime()
        Store(File(home, "large")).use { it.save(notebook) }
        val saved = (System.nanoTime() - started) / 1_000_000
        val reopened = System.nanoTime()
        Store(File(home, "large")).use { store ->
            val doc = store.get(F.LARGE)!!
            val read = (System.nanoTime() - reopened) / 1_000_000
            assertEquals(200, doc.pages)
            assertEquals((0 until 200).toSet(), doc.strokes.map { it.page }.toSet(), "Every page has writing")
            assertEquals(800, doc.strokes.size)
            assertEquals(notebook.strokes, doc.strokes)
            assertEquals(200, store.pageIds(doc).toSet().size)
            println("FIXTURE 200 pages, ${doc.strokes.size} strokes, ${doc.strokes.sumOf { it.samples.size }} samples: " +
                "saved in $saved ms, reopened and read in $read ms")
        }
    }

    /** Opt in with FOLIO_FIXTURE_PDFS=<folder> to write the papers out, to open them in another reader. */
    @Test fun writeThePapersForAnotherReader() {
        val folder = System.getenv("FOLIO_FIXTURE_PDFS")
        org.junit.Assume.assumeTrue("Set FOLIO_FIXTURE_PDFS to a folder to write the fixture papers", folder != null)
        val out = File(folder!!).apply { mkdirs() }
        for (id in listOf(F.PAPER_A, F.PAPER_B, F.REVISED_A, F.SCAN, F.MISSING)) File(out, "$id.pdf").writeBytes(F.paperBytes(id))
    }
}
