package folio.research

import folio.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PageReadingsTest {
    private val scan = Doc(id = "scan", kind = Kind.PDF, title = "Scanned chapter", pdfHash = "a".repeat(64), pages = 3,
        pageText = listOf("", "Embedded words on page two", ""))

    @Test fun onlyPagesWithoutTextOfTheirOwnAreRead() = profiles { home ->
        PageReadings(File(home, "derived/readings.db")).use { r ->
            assertEquals(listOf(0, 2), r.wanted(listOf(scan), "vision-3").map { it.second })
            r.put(scan.pdfHash!!, 0, 0, "vision-3", "Retrieval practice on a scanned page")
            r.put(scan.pdfHash, 2, 0, "vision-3", "")   // a diagram: read, nothing found, never read again
            assertTrue(r.wanted(listOf(scan), "vision-3").isEmpty())
            assertEquals(listOf(0, 2), r.wanted(listOf(scan), "vision-4").map { it.second }, "a newer recognizer reads again")
            assertTrue(r.wanted(listOf(scan.copy(deleted = true)), "vision-4").isEmpty())
        }
    }

    @Test fun filesAreNamedOnlyWhenOnePageHoldsEveryTerm() = profiles { home ->
        PageReadings(File(home, "readings.db")).use { r ->
            r.put(scan.pdfHash!!, 0, 0, "latin", "Retrieval practice"); r.put(scan.pdfHash, 2, 0, "latin", "Spaced sessions"); r.put("b".repeat(64), 0, 0, "other", "Retrieval practice")
            assertEquals(setOf(scan.pdfHash), r.files(listOf("retrieval", "PRACTICE"), "latin"))
            assertTrue(r.files(listOf("retrieval", "spaced"), "latin").isEmpty(), "the words are on different pages")
            assertTrue(r.files(listOf(" "), "latin").isEmpty())
        }
    }

    @Test fun eachPageSaysWhereItsTextCameFrom() = profiles { home ->
        PageReadings(File(home, "readings.db")).use { r ->
            r.put(scan.pdfHash!!, 0, 0, "vision-3", "machine words")
            val reviewed = scan.copy(pageText = listOf("", "", "typed by me"), tags = listOf("ocr-page-3"))
            assertEquals(PageTextSource.MACHINE, r.source(scan, 0, "vision-3"))
            assertEquals(PageTextSource.EMBEDDED, r.source(scan, 1, "vision-3"))
            assertEquals(PageTextSource.NONE, r.source(scan, 2, "vision-3"))
            assertEquals(PageTextSource.REVIEWED, r.source(reviewed, 2, "vision-3"))
            assertEquals(PageTextSource.NONE, r.source(scan, 0, null), "without reading on, machine text is not used")
        }
    }

    @Test fun readingsAreKeyedByFileRotationAndVersionAndSearchedOnlyWhereThePageHasNoText() = profiles { home ->
        PageReadings(File(home, "readings.db")).use { r ->
            r.put(scan.pdfHash!!, 0, 90, "vision-3", "turned page")
            assertNull(r.get(scan.pdfHash, 0, 0, "vision-3"))
            assertEquals("turned page", r.get(scan.pdfHash, 0, -270, "vision-3"))
            r.put(scan.pdfHash, 0, 0, "vision-3", "Spacing and retrieval\nboth help")
            r.put(scan.pdfHash, 1, 0, "vision-3", "retrieval read over embedded text")
            val hits = r.search(listOf(scan), listOf("Retrieval", "help"), "vision-3")
            assertEquals(listOf(0), hits.map { it.page }, "page two is found through its own text, not a reading")
            assertTrue(hits.single().snippet.startsWith("Spacing and retrieval both help"))
            assertTrue(r.search(listOf(scan), listOf("retrieval"), "vision-4").isEmpty())
            r.clear(); assertEquals(0, r.count())
        }
    }

    @Test fun aRotatedScanIsReadOnceFoundAndShownWhereItsWordsAre() = profiles { home ->
        PageReadings(File(home, "readings.db")).use { r ->
            val top = Rect(.1f, .1f, .9f, .15f); val low = Rect(.1f, .6f, .5f, .65f)
            r.put(scan.pdfHash!!, 0, 90, "vision-3", "Spacing helps\nRetrieval helps more", listOf(top, low))
            assertEquals(listOf(2), r.wanted(listOf(scan), "vision-3").map { it.second }, "a turned page is not queued again")
            assertEquals(PageTextSource.MACHINE, r.source(scan, 0, "vision-3"))
            assertEquals(listOf(low), r.search(listOf(scan), listOf("retrieval"), "vision-3").single().rects)
            assertEquals(listOf(top, low), r.search(listOf(scan), listOf("helps"), "vision-3").single().rects)
            // Boxes that do not belong to the lines one by one are never guessed at.
            for (bad in listOf(listOf(top), listOf(top, low.copy(right = .05f)), listOf(top, low.copy(bottom = 1.4f)))) {
                r.put(scan.pdfHash, 0, 90, "vision-3", "Spacing helps\nRetrieval helps more", bad)
                assertTrue(r.search(listOf(scan), listOf("retrieval"), "vision-3").single().rects.isEmpty())
            }
        }
    }

    @Test fun aDamagedFileStartsEmpty() = profiles { home ->
        val file = File(home, "readings.db").apply { writeText("not a database") }
        PageReadings(file).use { r -> assertEquals(0, r.count()); r.put("b".repeat(64), 0, 0, "v", "words"); assertEquals(1, r.count()) }
    }
}
