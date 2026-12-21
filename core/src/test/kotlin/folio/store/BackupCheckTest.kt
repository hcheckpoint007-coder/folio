package folio.store

import folio.*
import folio.fixtures.ResearchFixture as F
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** F4: a backup is checked by restoring it into an empty folder and comparing it with the library. */
class BackupCheckTest {
    @Test fun aFreshCopyMatchesTheLibraryNamesItsPrivateContentAndOutlivesRotation() = profiles { home ->
        Store(File(home, "lib")).use { live ->
            F.build(live, loseFile = false)
            val folder = File(home, "backups")
            val copy = Backups.write(live, folder)
            val before = live.list(true).size
            val report = Backups.check(copy, File(home, "scratch"), live)
            assertTrue(report.ok, report.summary)
            assertEquals(live.list().size, report.documents)
            assertTrue(report.privateDocuments >= 1 && report.summary.contains("anyone who can open this file"), report.summary)
            assertTrue(report.unchanged == before && report.strokes > 0 && report.passages > 0 && report.citations > 0, report.toString())
            assertFalse(File(home, "scratch").exists(), "the scratch folder is gone")
            assertEquals(before, live.list(true).size, "the library was only read")
            assertEquals(copy.name, Backups.verified(folder))
            repeat(3) { i -> Backups.write(live, folder, keep = 2, now = System.currentTimeMillis() + (i + 1) * 60_000L) }
            assertTrue(copy.isFile, "the last verified copy is never rotated away")
            assertEquals(3, Backups.list(folder).size)
        }
    }

    @Test fun anEditAfterTheBackupIsNotADifferenceButAChangedCopyIs() = profiles { home ->
        Store(File(home, "lib")).use { live ->
            val lib = F.build(live, loseFile = false)
            val copy = Backups.write(live, File(home, "backups"))
            live.save(live.get(F.GRAPH)!!.copy(title = "Edited after the backup"), live.get(F.GRAPH)!!)
            val report = Backups.check(copy, File(home, "scratch"), live)
            assertTrue(report.ok, report.summary); assertEquals(lib.docs.size - 1, report.unchanged)
        }
    }

    @Test fun aTruncatedCopyIsReportedAndChangesNothing() = profiles { home ->
        Store(File(home, "lib")).use { live ->
            F.build(live, loseFile = false)
            val copy = Backups.write(live, File(home, "backups"))
            val cut = File(copy.parentFile, "folio-cut.folio").apply { writeBytes(copy.readBytes().copyOf((copy.length() / 2).toInt())) }
            val before = live.list(true).map { it.id to live.headId(it.id) }
            val report = Backups.check(cut, File(home, "scratch"), live)
            assertNotNull(report.problem); assertFalse(report.ok); assertTrue(report.summary.contains("library was not changed"))
            assertEquals(before, live.list(true).map { it.id to live.headId(it.id) })
            assertFalse(File(home, "scratch").exists())
            assertEquals(copy.name, Backups.check(copy, File(home, "scratch2")).let { if (it.ok) Backups.verified(copy.parentFile) else null })
        }
    }

    @Test fun aMissingPdfIsNamedAndEverythingElseStillRestores() = profiles { home ->
        Store(File(home, "lib")).use { live ->
            val lib = F.build(live, loseFile = false)
            val folder = File(home, "backups")
            val copy = Backups.write(live, folder)
            assertTrue(File(folder, "blobs/" + lib[F.PAPER_B].pdfHash).delete())
            val report = Backups.check(copy, File(home, "scratch"))
            assertEquals(1, report.missingAttachments, report.summary)
            assertNull(report.problem); assertFalse(report.ok)
            assertEquals(live.list().size - 1, report.documents, "only the paper without its PDF is left out")
            assertNull(Backups.verified(folder), "a copy with a missing PDF is not marked verified")
        }
    }

    @Test fun aWriteThatFailsPartWayNeverRemovesEarlierCopies() = profiles { home ->
        Store(File(home, "lib")).use { live ->
            F.build(live, loseFile = false)
            val folder = File(home, "backups")
            val now = 1_797_595_200_000L
            val first = Backups.write(live, folder, keep = 1, now = now)
            // The next copy's file cannot be written, as when the disk is full.
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date(now + 60_000))
            File(folder, "folio-$stamp.folio.partial").mkdirs()
            assertFailsWith<Exception> { Backups.write(live, folder, keep = 1, now = now + 60_000) }
            assertEquals(listOf(first), Backups.list(folder), "the earlier copy is still there")
            assertTrue(Backups.check(first, File(home, "scratch")).ok)
        }
    }

    @Test fun copiesMadeInTheSameSecondKeepTheirOrderAndRotationRemovesTheOldest() = profiles { home ->
        Store(File(home, "lib")).use { live ->
            live.save(Doc(id = "n", text = "one"))
            val folder = File(home, "backups"); val now = 1_797_595_200_000L
            val made = (1..12).map { Backups.write(live, folder, keep = 20, now = now).name }
            assertEquals(made.reversed(), Backups.list(folder).map { it.name }, "newest first, also past -9")
            val last = Backups.write(live, folder, keep = 2, now = now).name
            assertEquals(listOf(last, made.last()), Backups.list(folder).map { it.name })
        }
    }

    @Test fun checkingNeedsAnEmptyScratchFolder() = profiles { home ->
        val busy = File(home, "busy").apply { mkdirs(); File(this, "keep.txt").writeText("mine") }
        assertFailsWith<IllegalArgumentException> { Backups.check(File(home, "none.folio"), busy) }
        assertTrue(File(busy, "keep.txt").isFile, "a folder with anything in it is never used or deleted")
    }
}
