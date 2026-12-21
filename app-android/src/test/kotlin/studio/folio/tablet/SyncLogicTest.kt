package studio.folio.tablet

import folio.transport.Link
import folio.transport.SyncStatus
import java.net.InetAddress
import java.net.InetSocketAddress
import org.junit.Assert.*
import org.junit.Test

class SyncLogicTest {
    private fun ip(vararg b: Int) = InetAddress.getByAddress(ByteArray(b.size) { b[it].toByte() })
    private val clock: (Long) -> String = { "T$it" }

    @Test fun nearbyKeepsOnlyPrivateIpv4WithValidPort() {
        val hosts = listOf(ip(192, 168, 1, 20), ip(10, 0, 0, 5), ip(8, 8, 8, 8), ip(127, 0, 0, 1),
            ip(169, 254, 1, 1), ip(172, 16, 0, 9), ip(192, 168, 1, 20), null,
            ip(0xfe, 0x80, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1))
        assertEquals(listOf("192.168.1.20", "10.0.0.5", "172.16.0.9"),
            nearbyAddresses(hosts, 8443).map { it.address.hostAddress })
        assertTrue(nearbyAddresses(hosts, 8443).all { it.port == 8443 && !it.isUnresolved })
        assertTrue(nearbyAddresses(hosts, 0).isEmpty())
        assertTrue(nearbyAddresses(hosts, 70000).isEmpty())
    }

    @Test fun nearbyMergeIsDistinctAndBounded() {
        val one = InetSocketAddress(ip(10, 0, 0, 1), 1)
        val many = (1..20).map { InetSocketAddress(ip(10, 0, 1, it), 1) }
        assertEquals(listOf(one), mergeNearby(listOf(listOf(one), listOf(one))))
        assertEquals(NEARBY_LIMIT, mergeNearby(listOf(many)).size)
        assertEquals(NEARBY_LIMIT, nearbyAddresses(many.map { it.address }, 1).size)
    }

    @Test fun caretStaysWithItsTextAfterARemoteChange() {
        // Text added after the caret: the caret does not move.
        assertEquals(5, keepCaret("hello world", "hello world, again", 5))
        // Text added before the caret: it keeps its place in the words after it.
        assertEquals(16, keepCaret("hello world", "Mac: hello world", 11))
        assertEquals(7, keepCaret("abc def", "xyzabc def", 4))
        // Both sides changed: same offset, inside the new text.
        assertEquals(3, keepCaret("abcdef", "xbcdeY", 3))
        assertEquals(2, keepCaret("abcdef", "zz", 5))
        // Out of range carets are clamped.
        assertEquals(0, keepCaret("abc", "abc", -4))
        assertEquals(3, keepCaret("abc", "abc", 99))
        assertEquals(0, keepCaret("", "", 0))
    }

    @Test fun aRemoteChangeNeverLeavesTheCaretInsideATeluguLetter() {
        // The caret followed ల; the Mac added the vowel sign ు to it. The caret stays after the whole letter లు.
        assertEquals(4, keepCaret("తెల", "తెలు", 3))
        // Both sides changed: the same offset would fall between న and its vowel sign ా.
        assertEquals(2, keepCaret("abcdef", "నా తెలుగు", 1))
        // Text typed before the caret on the other device: the caret keeps its place in the words after it.
        assertEquals(12, keepCaret("తెలుగు వ్రాత", "మా తెలుగు వ్రాత", 9))
        // English is unchanged, and an emoji is never split.
        assertEquals(5, keepCaret("hello world", "hello world, again", 5))
        assertEquals(3, wholeLetter("a\uD83D\uDE00b", 2))
        assertEquals(0, wholeLetter("", 0))
    }

    @Test fun theFolderPreviewNamesScopePrivateContentAndRetention() {
        val text = folderPreview(12, 1, folio.MirrorPlan("c", 3, 5_000, listOf("a", "b"), 7)) { "$it B" }
        for (part in listOf("12 documents, 5000 B", "newest 7", "1 private document.", "not encrypted", "2 older copies")) assertTrue(part, part in text)
        val small = folderPreview(1, 0, folio.MirrorPlan("c", 1, 5, emptyList(), 7)) { "$it B" }
        assertTrue("1 document," in small && "not encrypted" in small && "private" !in small && "older cop" !in small)
    }

    @Test fun refreshWaitsForStrokeAndComposition() {
        assertTrue(mayRefresh(stroke = false, composing = false))
        assertFalse(mayRefresh(stroke = true, composing = false))
        assertFalse(mayRefresh(stroke = false, composing = true))
    }

    @Test fun detailsNameStatesInPlainLanguage() {
        val quiet = syncDetails(SyncStatus(Link.SYNCED, confirmed = 5, received = 0), 0, 0, clock).toMap()
        assertEquals("T5", quiet["Last confirmed by Mac"])
        assertEquals("Never", quiet["Last change received"])
        assertEquals("Not connected", quiet["Live updates from Mac"])
        assertEquals("Never", quiet["Last backup"])
        assertFalse("Retry attempts" in quiet || "Problem" in quiet || "Mac version" in quiet || "Held on Mac" in quiet)
        val troubled = syncDetails(SyncStatus(Link.WAITING, pending = 3, conflicts = 1, listening = true, older = true,
            attempts = 4, problem = "The Mac is not reachable on this network."), 2, 9, clock).toMap()
        assertEquals("3", troubled["Changes waiting"])
        assertEquals("1", troubled["Conflicts"])
        assertEquals("Connected", troubled["Live updates from Mac"])
        assertEquals("4", troubled["Retry attempts"])
        assertEquals("The Mac is not reachable on this network.", troubled["Problem"])
        assertEquals("The Mac runs an older Folio", troubled["Mac version"])
        assertEquals("2 because of private history", troubled["Held on Mac"])
        assertEquals("T9", troubled["Last backup"])
    }

    @Test fun diagnosticsHoldNoAddressPinOrCredential() {
        val status = SyncStatus(Link.SYNCING, pending = 2, confirmed = 7, attempts = 1, problem = "Sync was interrupted and will be tried again.")
        val text = diagnosticsText(status, paired = true, paused = false, deferred = 0, nearby = 2, backup = 0, backups = 3,
            app = "0.8.2", android = "16 (API 36)", now = 11, clock = clock)
        assertTrue(text.startsWith("Folio tablet sync diagnostics"))
        for (line in listOf("App version: 0.8.2", "Android: 16 (API 36)", "State: syncing", "Status: Syncing 2 changes",
                "Changes waiting: 2", "Nearby Macs found: 2", "Backups kept: 3", "Retry attempts: 1"))
            assertTrue(line, line in text)
        assertFalse(Regex("""\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}""").containsMatchIn(text))
        assertFalse("pin" in text.lowercase() || "credential" in text.lowercase())
    }

    @Test fun whenTextSaysNeverForZero() {
        assertEquals("Never", whenText(0, clock))
        assertEquals("T3", whenText(3, clock))
    }
}
