package folio.store

import folio.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Counts what a search reads instead of timing it, so a slow or busy machine changes nothing here. */
class SearchWorkTest {
    @Test fun searchingAgainDoesNotDecodeHandwrittenNotesAgain() = profiles { home ->
        val root = File(home, "lib")
        Store(root).use { store ->
            repeat(80) { store.save(Doc(id = "typed-$it", title = "Typed $it", text = "attention in passing")) }
            repeat(20) { store.save(Doc(id = "ink-$it", title = "Ink $it", text = "attention by hand",
                strokes = listOf(Stroke(id = "s-$it", samples = listOf(Sample(1f, 1f), Sample(2f, 2f)))))) }
        }
        Store(root).use { store ->
            fun reads(work: () -> Unit): Long { val before = store.payloadReads; work(); return store.payloadReads - before }
            var first = emptyList<Hit>(); var second = emptyList<Hit>()
            assertTrue(reads { first = store.search("attention", 100) } in 20L..100L, "Each note is decoded at most once")
            assertEquals(100, first.size)
            assertEquals(20, first.count { it.doc.strokes.isNotEmpty() })
            assertEquals(0L, reads { second = store.search("attention", 100) }, "Nothing changed, so nothing is decoded")
            assertEquals(first, second)

            val old = store.get("ink-3")!!
            store.save(old.copy(text = "attention, corrected"), old)
            store.search("attention", 100).single { it.doc.id == "ink-3" }.let { assertEquals("attention, corrected", it.doc.text) }
        }
    }

    @Test fun aHitOpensWhereTheWordsReallyStand() = profiles { root -> Store(root).use { store ->
        store.save(Doc(id = "art", title = "Notes", kind = Kind.NOTE, text = "A party started.\n" + "x ".repeat(200) + "Modern art here."))
        store.search("art").single().let { assertTrue("Modern art here" in it.snippet, it.snippet); assertEquals(it.doc.text.indexOf("art here"), it.offset) }
        val pages = List(10) { when (it) { 0 -> "A neural view of part of it"; 8 -> "Neural pruning of large nets"; else -> "Nothing" } }
        assertEquals(8, Doc(id = "p", title = "P", kind = Kind.PDF, pages = 10, pageText = pages).hit(listOf("neural", "pruning")).page)
        assertEquals(0, Doc(id = "p", title = "Pruning", kind = Kind.PDF, pages = 10, pageText = pages.take(3)).hit(listOf("neural", "pruning")).page, "the most of them, when no place has all")
    } }

    @Test fun wordsInsideASentenceWithoutSpacesAreFound() = profiles { root -> Store(root).use { store ->
        store.save(Doc(id = "zh", title = "A", text = "\u673a\u5668\u5b66\u4e60\u5f88\u6709\u8da3")); store.save(Doc(id = "ja", title = "B", text = "\u4eca\u65e5\u306f\u6a5f\u68b0\u5b66\u7fd2\u3092\u52c9\u5f37\u3057\u305f notes")); store.save(Doc(id = "en", title = "C", text = "relearning notes"))
        assertEquals(listOf("zh"), store.search("\u5b66\u4e60").map { it.doc.id }); assertEquals(listOf("ja"), store.search("\u5b66\u7fd2 notes").map { it.doc.id })
        assertTrue(store.search("learning").isEmpty(), "words with spaces are still found from their start")
        assertTrue("\u5b66\u4e60" in store.search("\u5b66\u4e60").single().snippet)
    } }
}
