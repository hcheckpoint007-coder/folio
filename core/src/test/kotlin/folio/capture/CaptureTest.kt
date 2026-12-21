package folio.capture

import folio.capture.Capture.Incoming
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CaptureTest {
    private val noon = 1_797_595_200_000L // 18 Dec 2026, 12:00 UTC

    @Test fun onlyHttpLinksWithAHostAreSources() {
        assertEquals("https://example.org/a?b=1", Capture.safeLink(" https://example.org/a?b=1 "))
        for (bad in listOf("javascript:alert(1)", "file:///sdcard/x.pdf", "content://media/1", "intent://x#Intent;end",
                "data:text/html,hi", "https:///nohost", "https://user:pw@example.org", "https://exa mple.org", "example.org", ""))
            assertNull(Capture.safeLink(bad), bad)
        assertNull(Capture.safeLink("https://example.org/" + "a".repeat(Capture.MAX_URL)))
    }

    @Test fun aPassageSharedWithItsPageKeepsBothApart() {
        val p = Capture.parts(Incoming("Retrieval practice beats rereading.\nIt also lasts longer.\n\nhttps://example.org/study", "A study"))
        assertEquals("A study", p.title)
        assertEquals("Retrieval practice beats rereading.\nIt also lasts longer.", p.quote)
        assertEquals("https://example.org/study", p.url)
    }

    @Test fun aLinkInsideThePassageIsNotInventedAsTheSource() {
        val p = Capture.parts(Incoming("See https://example.org/x for the data, then decide."))
        assertNull(p.url)
        assertEquals("See https://example.org/x for the data, then decide.", p.quote)
    }

    @Test fun aBareLinkIsALinkCaptureTitledByItsHostUntilTheSenderNamesIt() {
        val bare = Capture.parts(Incoming("https://www.example.org/paper"))
        assertTrue(bare.isLinkOnly); assertEquals("example.org", bare.title)
        assertEquals("Paper page", Capture.parts(Incoming("https://www.example.org/paper", "Paper page")).title)
        val unsafe = Capture.parts(Incoming("javascript:alert(1)"))
        assertNull(unsafe.url); assertEquals("javascript:alert(1)", unsafe.quote, "kept as plain quoted text, never as a link")
    }

    @Test fun theNoteQuotesTheSourceAndKeepsMyWordsSeparate() {
        val p = Capture.parts(Incoming("Line one\n\nLine two\nhttps://example.org/s"))
        val doc = Capture.note(p, "My thought about it.", now = noon, zone = ZoneOffset.UTC)
        assertEquals("Captured 18 Dec 2026, 12:00\nSource: https://example.org/s\n\n> Line one\n>\n> Line two\n\nMy thought about it.\n", doc.text)
        assertEquals("Inbox", doc.project); assertEquals("https://example.org/s", doc.source.url)
        val none = Capture.note(Capture.parts(Incoming("Just text")), now = noon, zone = ZoneOffset.UTC)
        assertEquals("", none.source.url, "no source is invented")
        assertEquals("Captured 18 Dec 2026, 12:00\n\n> Just text\n", none.text)
    }

    @Test fun privateDestinationsStayLocalAndTitlesAreBounded() {
        val doc = Capture.note(Capture.parts(Incoming("x".repeat(500))), project = "Lab notes", local = true, now = noon)
        assertTrue(doc.localOnly); assertEquals("Lab notes", doc.project)
        assertEquals(Capture.MAX_TITLE, doc.title.length)
    }

    @Test fun malformedAndOversizedSharesAreRefusedWithAReason() {
        assertFailsWith<Capture.Refused> { Capture.parts(Incoming(null)) }
        assertFailsWith<Capture.Refused> { Capture.parts(Incoming(" \n\u0000\n ")) }
        assertFailsWith<Capture.Refused> { Capture.parts(Incoming("a".repeat(Capture.MAX_TEXT + 1))) }
        assertEquals("ab", Capture.parts(Incoming("a\u0007b")).quote, "control characters are dropped")
    }

    @Test fun imagesAreCheckedBeforeDecodingAndScaledDownInSteps() {
        Capture.checkImage(1_000_000, 4000, 3000)
        assertFailsWith<Capture.Refused> { Capture.checkImage(Capture.MAX_IMAGE_BYTES + 1, 10, 10) }
        assertFailsWith<Capture.Refused> { Capture.checkImage(null, -1, 10) }
        assertFailsWith<Capture.Refused> { Capture.checkImage(null, 10_000, 10_000) }
        assertEquals(1, Capture.sampleSize(4096, 3000)); assertEquals(2, Capture.sampleSize(6000, 4000)); assertEquals(4, Capture.sampleSize(9000, 100))
    }

    @Test fun fileTitlesNeverCarryAPath() {
        assertEquals("Field notes", Capture.fileTitle("/storage/emulated/0/Download/Field notes.pdf", "Shared PDF"))
        assertEquals("Shared image", Capture.fileTitle(null, "Shared image"))
        assertEquals("scan", Capture.fileTitle("C:\\Users\\me\\scan.jpg", "Shared image"))
    }

    @Test fun theInboxIsGroupedByTheDayEachItemArrivedNewestFirst() {
        val day = 86_400_000L
        val groups = Capture.byDay(mapOf("a" to noon - 2 * 3_600_000, "b" to noon - day, "c" to noon - 3 * day, "d" to noon - 400 * day, "e" to noon - 60_000),
            now = noon, zone = ZoneOffset.UTC)
        assertEquals(listOf("Today" to listOf("e", "a"), "Yesterday" to listOf("b"), "Tuesday 15 December" to listOf("c"), "13 November 2025" to listOf("d")), groups)
    }

    @Test fun anItemArrivesWhenItIsFirstSavedNotWhenItIsLastChanged() = folio.profiles { home ->
        folio.Store(java.io.File(home, "inbox")).use { store ->
            val first = store.save(Capture.note(Capture.parts(Incoming("A passage")), now = noon)).doc
            Thread.sleep(5)
            store.save(first.copy(title = "Renamed"))
            val added = store.addedAt(listOf(first.id, "missing"))
            assertEquals(setOf(first.id), added.keys)
            assertTrue(added.getValue(first.id) < System.currentTimeMillis())
        }
    }
}
