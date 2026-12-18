package folio

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StructuralMergeTest {
    private val first = Stroke(id = "a", page = 0, order = 1)
    private val second = Stroke(id = "b", page = 1, order = 2)
    private val added = Stroke(id = "c", page = 0, order = 3)
    private val base = Doc(id = "note", pages = 2, strokes = listOf(first, second))
    private val writing = base.copy(strokes = base.strokes + added)
    private val deleted = base.copy(pages = 1, strokes = listOf(second.copy(page = 0)))

    private fun conflict(original: Doc, a: Doc, b: Doc) {
        assertNull(mergeDocs(original, a, b))
        assertNull(mergeDocs(original, b, a))
    }

    @Test fun deletingFirstPageKeepsBothHeadsWhenPeerWritesOnThatPage() = profiles { home ->
        Store(File(home, "a")).use { a ->
            Store(File(home, "b")).use { b ->
                a.save(base)
                a.deliver(b)
                val left = a.save(deleted, base)
                val right = b.save(writing, base)
                a.deliver(b)
                b.deliver(a)
                val expected = setOf(left, right)
                assertEquals(expected, a.conflicts().toSet())
                assertEquals(expected, b.conflicts().toSet())
            }
        }
    }

    @Test fun resizingConflictsWithIndependentContentAndOtherInsertions() {
        val inserted = base.copy(pages = 3, strokes = listOf(first, second.copy(page = 2)))
        val duplicated = base.copy(pages = 3, strokes = inserted.strokes + first.copy(id = "d", page = 1))
        conflict(base, inserted, duplicated)
        conflict(base, inserted, writing)
        conflict(base, duplicated, base.copy(text = "draft"))
        conflict(base, deleted, base.copy(bookmarks = listOf(0)))
        conflict(base, deleted, base.copy(pageText = listOf("A", "B")))
    }

    @Test fun movingPagesWithUnchangedCountDoesNotRedirectPeerEdits() {
        val moved = base.copy(strokes = listOf(first.copy(page = 1), second.copy(page = 0)))
        conflict(base, moved, writing)
        conflict(base, moved, base.copy(bookmarks = listOf(0)))
        val marked = base.copy(strokes = emptyList(), bookmarks = listOf(0))
        conflict(marked, marked.copy(bookmarks = listOf(1)), marked.copy(strokes = listOf(added)))
        val typed = marked.copy(bookmarks = emptyList(), pageText = listOf("A", "B"))
        conflict(typed, typed.copy(pageText = listOf("B", "A")), typed.copy(text = "new"))
    }

    @Test fun independentEditsOnStablePagesAndMetadataStillMerge() {
        val annotated = base.copy(text = "draft", bookmarks = listOf(1))
        assertEquals(annotated.copy(strokes = writing.strokes), mergeDocs(base, writing, annotated))
        val movedInk = base.copy(strokes = listOf(first.copy(dx = 2f), second))
        assertEquals(movedInk.copy(strokes = movedInk.strokes + added), mergeDocs(base, movedInk, writing))
        val renamed = base.copy(title = "Title")
        assertEquals(deleted.copy(title = renamed.title), mergeDocs(base, renamed, deleted))
        assertEquals(deleted.copy(pinned = true, title = renamed.title),
            mergeDocs(base, deleted.copy(pinned = true), deleted.copy(title = renamed.title)))
    }
}
