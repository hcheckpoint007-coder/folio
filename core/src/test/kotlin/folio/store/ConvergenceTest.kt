package folio

import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private fun withPeers(block: (Store, Store) -> Unit) = profiles { root ->
    Store(File(root, "a")).use { a -> Store(File(root, "b")).use { b -> block(a, b) } }
}

private fun exchange(a: Store, b: Store) {
    // Both archives are constructed before either device receives the other's changes.
    val one = a.bundle(b.inventory(), true)
    val two = b.bundle(a.inventory(), true)
    a.importArchive(two.inputStream(), true)
    b.importArchive(one.inputStream(), true)
    assertEquals(0, a.importArchive(two.inputStream(), true))
    assertEquals(0, b.importArchive(one.inputStream(), true))
    assertEquals(a.inventory(), b.inventory())
    assertEquals(a.list(true), b.list(true))
    assertEquals(a.conflicts(), b.conflicts())
}

class ConvergenceTest {
    @Test fun overlappingLinesForkUntilExplicitResolution() = withPeers { a, b ->
        val base = Doc(text = "one\nsecond\nthree\n")
        a.save(base)
        a.deliver(b)
        val first = a.save(base.copy(text = "one\n1\nthree\n"), base)
        val second = b.save(base.copy(text = "one\n2\nthree\n"), base)
        exchange(a, b)
        val expected = setOf(first.id, second.id)
        assertEquals(expected, a.conflicts().map { it.id }.toSet())
        val shown = assertNotNull(a.get(base.id))
        a.save(shown.copy(title = "Updated"))
        assertEquals(2, a.conflicts().size)
        assertFails { a.resolve(base, expected) }
        exchange(a, b)
        val decided = base.copy(text = "one\n1\n2\nthree\n")
        val heads = b.conflicts().map { it.id }.toSet()
        val resolved = b.resolve(decided, heads)
        assertEquals(heads, resolved.parents.toSet())
        exchange(a, b)
        assertEquals(decided, a.get(base.id))
        assertTrue(a.conflicts().isEmpty())
        assertTrue(a.history(base.id).containsAll(listOf(first, second, resolved)))
    }

    @Test fun tombstoneNeverHidesTheOtherPeersEdit() = withPeers { a, b ->
        val note = Doc(text = "initial")
        a.save(note)
        a.deliver(b)
        val trash = a.save(note.copy(deleted = true))
        val edited = b.save(note.copy(text = "hold on"))
        exchange(a, b)
        assertEquals(edited.doc, a.list().single())
        assertEquals(setOf(trash, edited), b.conflicts().toSet())
        a.resolve(trash.doc)
        exchange(a, b)
        assertTrue(b.list().isEmpty())
        assertTrue(b.history(note.id).contains(edited))
        b.save(edited.doc)
        exchange(a, b)
        assertEquals(edited.doc, a.list().single())
    }

    @Test fun divergentStrokeRemovalMovementAndDuplicateIdsAreConflicts() = withPeers { a, b ->
        val dot = Stroke(samples = listOf(Sample(1f, 2f)))
        val doc = Doc(strokes = listOf(dot))
        a.save(doc)
        a.deliver(b)
        a.save(doc.copy(strokes = emptyList()))
        b.save(doc.copy(strokes = listOf(dot.copy(dx = 1f))))
        exchange(a, b)
        assertEquals(2, b.conflicts().size)
        b.resolve(doc.copy(strokes = emptyList()))
        b.deliver(a)
        a.save(doc.copy(strokes = listOf(dot.copy(dx = -1f))))
        b.save(doc.copy(strokes = listOf(dot.copy(dx = 1f))))
        exchange(a, b)
        assertEquals(2, a.conflicts().size)
    }

    @Test fun concurrentPenAndTextEditsConvergeDeterministically() = withPeers { a, b ->
        val random = Random(72)
        val original = Doc(text = "A\r\nM\r\nB\r\n")
        a.save(original)
        a.deliver(b)
        repeat(25) { i ->
            val shared = assertNotNull(a.get(original.id))
            val order = random.nextLong()
            fun stroke(id: String) = Stroke(
                id = id, order = order, width = random.nextFloat() + 1,
                samples = List(4) { Sample(random.nextFloat(), random.nextFloat(), it * 9L, random.nextFloat()) }
            )
            val first = stroke("a-$i")
            val second = stroke("b-$i")
            val left = shared.copy(text = shared.text.replaceFirst("A", "Ax"), strokes = shared.strokes + first)
            val right = shared.copy(text = shared.text.replaceFirst("B", "By"), strokes = shared.strokes + second)
            a.save(left)
            b.save(right)
            exchange(a, b)
            val combined = shared.copy(
                text = left.text.replaceFirst("B", "By"),
                strokes = (shared.strokes + first + second).sortedWith(compareBy(Stroke::order, Stroke::id))
            )
            assertEquals(combined, a.get(shared.id))
            assertTrue(b.conflicts().isEmpty())
        }
    }

    @Test fun staleEditorAfterSyncNeverOverwritesRemoteInk() = withPeers { a, b ->
        val untouched = Doc()
        a.save(untouched)
        a.deliver(b)
        val ink = listOf(Stroke(samples = listOf(Sample(2f, 3f))))
        a.save(untouched.copy(strokes = ink))
        a.deliver(b)
        val result = b.save(untouched.copy(text = "Counterexample"), untouched)
        assertEquals(untouched.copy(strokes = ink, text = "Counterexample"), result.doc)
        exchange(a, b)
        val prior = result.doc
        b.save(prior.copy(text = "Mac"))
        b.deliver(a)
        a.save(prior.copy(text = "Tablet"), prior)
        exchange(a, b)
        assertEquals(setOf("Mac", "Tablet"), a.conflicts().map { it.doc.text }.toSet())
    }

    @Test fun independentlyLoadedSampleConvergesWithoutDuplicates() = withPeers { a, b ->
        a.sample()
        b.sample()
        assertEquals(a.inventory(), b.inventory())
        assertEquals(0, a.deliver(b))
        assertTrue(a.conflicts().isEmpty())
    }
}
