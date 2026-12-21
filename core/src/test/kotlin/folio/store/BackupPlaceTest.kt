package folio.store

import folio.*
import folio.fixtures.ResearchFixture as F
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** F4: copies into a folder the person chose. The folder may be slow, full, unable to rename, or hold other files. */
class BackupPlaceTest {
    private val start = 1_797_595_200_000L
    private fun setUp(run: (live: Store, local: File, chosen: File) -> Unit) = profiles { home ->
        Store(File(home, "lib")).use { live -> F.build(live, loseFile = false); run(live, File(home, "backups"), File(home, "chosen/Folio")) }
    }

    @Test fun theCopyInTheChosenFolderRestoresOnItsOwnAndAPreviewWritesNothing() = setUp { live, local, chosen ->
        assertNull(Backups.plan(local, FolderPlace(chosen)), "nothing to copy yet")
        val copy = Backups.write(live, local, now = start)
        val plan = Backups.plan(local, FolderPlace(chosen))!!
        assertTrue(plan.copy == copy.name && plan.files > 1 && plan.bytes > copy.length() && plan.removes.isEmpty(), plan.toString())
        assertTrue(!chosen.exists(), "the preview only looked")
        val done = Backups.mirror(local, FolderPlace(chosen))
        assertEquals(plan.files to plan.bytes, done.files to done.bytes, "it did what the preview said")
        val report = Backups.check(File(chosen, copy.name), File(chosen.parentFile, "scratch"), live)
        assertTrue(report.ok, report.summary)
        assertEquals(0, Backups.mirror(local, FolderPlace(chosen)).files, "the same copy is not sent twice")
        live.save(live.get(F.GRAPH)!!.copy(title = "Later"), live.get(F.GRAPH)!!)
        Backups.write(live, local, now = start + 60_000)
        assertEquals(1, Backups.mirror(local, FolderPlace(chosen)).files, "PDFs already there are not sent again")
    }

    @Test fun rotationKeepsTheNewestAndTouchesOnlyItsOwnFiles() = setUp { live, local, chosen ->
        chosen.mkdirs()
        val mine = listOf("holiday.jpg", "folio-notes.folio", "folio-20200101.folio", "thesis.folio").map { File(chosen, it).apply { writeText("mine") } }
        val names = (0..4).map { i -> Backups.write(live, local, keep = 1, now = start + i * 60_000L).name.also {
            if (i == 4) assertEquals(1, Backups.plan(local, FolderPlace(chosen), keep = 3)!!.removes.size, "the preview names what goes")
            Backups.mirror(local, FolderPlace(chosen), keep = 3) } }
        assertEquals(names.takeLast(3).toSet() + mine.map { it.name }, FolderPlace(chosen).list("").keys)
        assertTrue(mine.all { it.readText() == "mine" })
    }

    @Test fun aFailureAnywhereLeavesEveryEarlierCopyWhole() = setUp { live, local, chosen ->
        val good = FolderPlace(chosen)
        val first = Backups.write(live, local, keep = 1, now = start).name; Backups.mirror(local, good, keep = 1)
        val paper = live.get(F.PAPER_B)!!
        live.save(Doc(id = "new-paper", kind = Kind.PDF, title = "New", pdfHash = live.putBlob("%PDF-1.4 another".byteInputStream())))
        live.save(paper.copy(title = "Changed"), paper)
        val second = Backups.write(live, local, keep = 1, now = start + 60_000).name
        // Full after n bytes; cut short without an error; unreadable afterwards.
        class Failing(val how: String) : BackupPlace by good {
            override fun put(dir: String, name: String, source: File) = when (how) {
                "full" -> { good.put(dir, name, source.cut()); throw IOException("No space left on device") }
                "short" -> good.put(dir, name, source.cut())
                else -> good.put(dir, name, source)
            }
            override fun read(dir: String, name: String) = if (how == "unreadable" && name.endsWith(".partial")) throw IOException("gone") else good.read(dir, name)
            private fun File.cut() = File.createTempFile("cut", null, parentFile).also { it.writeBytes(readBytes().copyOf((length() / 2).toInt())); it.deleteOnExit() }
        }
        for (how in listOf("full", "short", "unreadable")) {
            assertFailsWith<IOException>(how) { Backups.mirror(local, Failing(how), keep = 1) }
            assertEquals(setOf(first), good.list("").keys - ".verified", "$how: only the earlier copy, no partial file")
            assertTrue(good.list("blobs").keys.none { it.endsWith(".partial") }, how)
            assertTrue(Backups.check(File(chosen, first), File(chosen.parentFile, "scratch-$how")).ok, "$how: and it is still whole")
        }
        Backups.mirror(local, good, keep = 1)
        assertEquals(setOf(second), good.list("").keys - ".verified", "it recovers as soon as the folder works again")
        assertTrue(Backups.check(File(chosen, second), File(chosen.parentFile, "scratch-end"), live).ok)
    }

    @Test fun aFolderThatCannotRenameStillGetsACheckedCopy() = setUp { live, local, chosen ->
        val place = object : BackupPlace by FolderPlace(chosen) { override fun rename(dir: String, from: String, to: String) = false }
        val copy = Backups.write(live, local, now = start)
        Backups.mirror(local, place)
        assertEquals(setOf(copy.name), place.list("").keys); assertTrue(place.list("blobs").keys.none { it.endsWith(".partial") })
        assertTrue(Backups.check(File(chosen, copy.name), File(chosen.parentFile, "scratch"), live).ok)
    }
}
