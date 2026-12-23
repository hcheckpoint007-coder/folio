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

/** Kept PDFs that were damaged or lost, and copies with a wrong date. Every time is given, never read from the machine's clock. */
class BackupDamageTest {
    private val start = 1_797_595_200_000L
    private val day = 24 * 60 * 60 * 1000L
    private fun setUp(run: (live: Store, lib: F.Library, folder: File, home: File) -> Unit) = profiles { home ->
        Store(File(home, "lib")).use { live -> run(live, F.build(live, loseFile = false), File(home, "backups"), home) }
    }
    /** Changes one byte and keeps the size, as a failing disk does. */
    private fun File.damage() = writeBytes(readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
    private fun File.whole() = contentsHash() == name

    @Test fun oneDamagedPdfLeavesOutOnlyItsPaperAndTheRestoreSaysWhich() = setUp { live, lib, folder, home ->
        val copy = Backups.write(live, folder, now = start)
        File(folder, "blobs/" + lib[F.PAPER_B].pdfHash).damage()
        val into = File(home, "restored")
        val result = Backups.restoreWhatIsWhole(copy, into)
        assertEquals(mapOf(F.PAPER_B to lib[F.PAPER_B].title), result.left)
        assertFalse(result.complete); assertTrue(result.records > 0)
        Store(into).use { back ->
            assertNull(back.get(F.PAPER_B)); assertTrue(back.missingFiles().isEmpty())
            for (doc in live.list(true)) if (doc.id != F.PAPER_B) assertEquals(live.headId(doc.id), back.headId(doc.id), doc.id)
        }
        // A caller that only counts changes is told too, after everything else was restored.
        val again = File(home, "again")
        val partial = assertFailsWith<Backups.PartialRestore> { Backups.restore(copy, again) }
        assertTrue(lib[F.PAPER_B].title.take(30) in partial.message!! && partial.message!!.length < 200, partial.message)
        Store(again).use { assertNotNull(it.get(F.PAPER_A)) }
    }

    @Test fun aDamagedKeptPdfIsMendedFromTheLibraryWithinAWeekOfDailyBackups() = setUp { live, lib, folder, home ->
        Backups.write(live, folder, now = start)
        val kept = File(folder, "blobs/" + lib[F.PAPER_B].pdfHash)
        kept.damage(); assertFalse(kept.whole()); assertTrue(kept.setLastModified(start))
        for (i in 1..7) Backups.write(live, folder, now = start + i * day)
        assertTrue(kept.whole(), "read again and replaced by the library's good copy")
        assertTrue(Backups.restoreWhatIsWhole(Backups.list(folder, start + 7 * day).first(), File(home, "restored")).complete)
    }

    @Test fun aDamagedLibraryPdfNeverReplacesAGoodKeptOne() = setUp { live, lib, folder, _ ->
        Backups.write(live, folder, now = start)
        val hash = lib[F.PAPER_B].pdfHash!!
        live.blob(hash).damage()
        for (i in 1..7) Backups.write(live, folder, now = start + i * day)
        assertTrue(File(folder, "blobs/$hash").whole())
    }

    @Test fun aPaperWhosePdfLeftTheLibraryStaysInNewBackupsWhileAnEarlierOneKeptIt() = setUp { live, lib, folder, home ->
        Backups.write(live, folder, now = start)
        val hash = lib[F.PAPER_B].pdfHash!!
        assertTrue(live.blob(hash).delete())
        // Enough copies that every one made while the library had the file is rotated away.
        for (i in 1..3) Backups.write(live, folder, keep = 2, now = start + i * day)
        val into = File(home, "restored")
        assertTrue(Backups.restoreWhatIsWhole(Backups.list(folder, start + 3 * day).first(), into).complete)
        Store(into).use { back -> assertEquals(live.get(F.PAPER_B), back.get(F.PAPER_B)); assertTrue(back.blob(hash).whole()) }

        // A kept file that is itself damaged is no reason to promise the paper, and does not stop the backup.
        File(folder, "blobs/$hash").damage()
        val without = File(home, "without")
        assertEquals(setOf(F.PAPER_B), Backups.restoreWhatIsWhole(Backups.write(live, folder, keep = 2, now = start + 4 * day), without).left.keys, "and the restore says what it lacks")
        Store(without).use { back -> assertNull(back.get(F.PAPER_B)); assertNotNull(back.get(F.PAPER_A)) }
    }

    @Test fun aLibraryPdfCutShortDoesNotStopBackupsWhileTheKeptOneIsWhole() = setUp { live, lib, folder, home ->
        Backups.write(live, folder, now = start)
        val file = live.blob(lib[F.PAPER_B].pdfHash!!)
        file.writeBytes(file.readBytes().copyOf(20))
        val copy = Backups.write(live, folder, now = start + day)
        assertTrue(Backups.restoreWhatIsWhole(copy, File(home, "restored")).complete)
    }

    @Test fun aCopyDatedInTheFutureNeitherStopsBackupsNorOutranksNewerOnes() = profiles { home ->
        Store(File(home, "lib")).use { live ->
            live.save(Doc(id = "n", text = "one"))
            val folder = File(home, "backups")
            fun made(at: Long) = Backups.write(live, folder, keep = 2, now = at).also { assertTrue(it.setLastModified(at)) }
            // Two copies written while the clock was a year ahead, which is then put right.
            val wrong = listOf(made(start + 365 * day), made(start + 366 * day))
            assertTrue(Backups.due(folder, now = start), "a copy from the future is not a recent one")
            val first = made(start)
            assertTrue(first.isFile, "the new copy is not rotated away at once")
            assertEquals(listOf(first, wrong[1]), Backups.list(folder, start))
            assertFalse(Backups.due(folder, now = start + day - 1)); assertTrue(Backups.due(folder, now = start + day))
            val second = made(start + day)
            assertEquals(listOf(second, first), Backups.list(folder, start + day))
        }
    }

    /** A name holds local time, so a clock ten hours further west gives the names that a time ten hours earlier gives here. */
    @Test fun travellingWestDoesNotMakeARecentCopyTheFirstToGo() = profiles { home ->
        Store(File(home, "lib")).use { live ->
            live.save(Doc(id = "n", text = "one"))
            val hour = 60 * 60 * 1000L; val west = 10 * hour
            val folder = File(home, "backups")
            val daily = (0..6).map { Backups.write(live, folder, keep = 7, now = start + it * day) }
            // An hour after the last of them, ten time zones further west.
            val there = start + 6 * day + hour - west
            val next = Backups.write(live, folder, keep = 7, now = there)
            assertEquals((daily.drop(1) + next).toSet(), Backups.list(folder, there).toSet(), "the oldest goes, not the one made an hour ago")

            // Even when every copy kept has a later name, the one just written stays.
            val busy = File(home, "busy")
            repeat(7) { Backups.write(live, busy, keep = 7, now = start + it * 60_000L) }
            assertTrue(Backups.write(live, busy, keep = 7, now = start + hour - west).isFile)
        }
    }

    @Test fun aCopyDatedInTheFutureIsNotTheOneSentToTheChosenFolder() = setUp { live, _, folder, home ->
        // Dates far on either side of any clock this can run on.
        val old = 1_000_000_000_000L
        val wrong = Backups.write(live, folder, now = 7_000_000_000_000L)
        val copy = Backups.write(live, folder, now = old)
        val chosen = File(home, "chosen").apply { mkdirs() }
        wrong.copyTo(File(chosen, wrong.name))
        assertEquals(copy.name, Backups.mirror(folder, FolderPlace(chosen), keep = 1).copy)
        assertTrue(File(chosen, copy.name).isFile); assertFalse(File(chosen, wrong.name).exists())
    }

    @Test fun aPaperInTrashIsNotReportedAsLost() = setUp { live, lib, folder, home ->
        live.save(live.get(F.PAPER_B)!!.copy(deleted = true)); val copy = Backups.write(live, folder, now = start); File(folder, "blobs/" + lib[F.PAPER_B].pdfHash).damage()
        assertEquals(emptyMap(), Backups.restoreWhatIsWhole(copy, File(home, "restored")).left)
    }

    /** Spoils one stored change the way a failing disk does. */
    private fun spoil(root: File, id: String) = database(root).use { it.runSql("UPDATE journal SET payload=x'00' WHERE id=?", id) }

    @Test fun aDamagedNoteStopsNeitherTheBackupNorTheOtherNotes() = profiles { home ->
        val root = File(home, "lib"); val folder = File(home, "backups"); lateinit var hurt: String; lateinit var last: String
        val first = Store(root).use { live ->
            live.save(Doc(id = "good", title = "Good", text = "Whole")); val a = live.save(Doc(id = "bad", title = "Bad", text = "One")).doc
            live.save(a.copy(text = "One and two"), a); last = live.headId("bad")!!
            hurt = live.history("bad").first { it.doc.text == "One" }.id
            Backups.write(live, folder, now = start).also { assertTrue(Backups.left(folder).left.none); assertNull(live.leftOut(Backups.left(folder).left)) }
        }
        spoil(root, hurt)
        Store(root).use { live ->
            // A week of daily copies: each is made, says what it lacks, and the last whole one is never rotated away.
            for (i in 1..9) Backups.write(live, folder, now = start + i * day)
            assertEquals(mapOf("bad" to "bad"), Backups.without(Backups.list(folder, start + 9 * day).first()).damaged, "by the words the search still knows"); assertTrue(first.isFile, "the only copy that still has the note whole")
            assertTrue("damaged in" in live.leftOut(LeftOut(damaged = setOf("bad")))!!)
            val second = File(home, "second").apply { mkdirs() }; first.copyTo(File(second, first.name)); for (i in 1..9) File(second, Backups.list(folder, start + 9 * day).first().name.replace("folio-20", "folio-19")).takeIf { !it.exists() }?.writeText("$i")
            assertFalse(first.name in Backups.mirror(folder, FolderPlace(second), keep = 1).removed, "nor in the second place")
            val into = File(home, "restored"); Backups.restoreWhatIsWhole(Backups.list(folder, start + 9 * day).first(), into).let { assertFalse(it.complete); assertEquals(setOf("bad"), it.damaged.keys) }
            Backups.check(Backups.list(folder, start + 9 * day).first(), File(home, "scratch"), live).let { assertFalse(it.ok, "a copy that lacks something is not called whole"); assertTrue("is not in it: bad." in it.summary, it.summary) }
            assertTrue(Backups.check(first, File(home, "scratch"), live).ok)
            Store(into).use { back -> assertEquals("Whole", back.get("good")!!.text); assertNull(back.get("bad"), "nothing is made up from what is left") }
            val whole = File(home, "whole"); Backups.restore(first, whole); Store(whole).use { assertEquals("One and two", it.get("bad")!!.text); assertEquals(last, it.headId("bad")) }
            val out = java.io.ByteArrayOutputStream(); assertEquals(setOf("bad"), live.exportArchive(out).damaged); assertTrue(out.size() > 0)
        }
    }

    @Test fun whatIsWrittenAfterTheDamageIsBackedUpToo() = profiles { home ->
        val root = File(home, "lib"); lateinit var hurt: String; lateinit var before: String
        Store(root).use { live ->
            var d = live.save(Doc(id = "bad", title = "Bad", text = "0")).doc
            for (i in 1..80) { d = live.save(d.copy(text = "$i"), d).doc; if (i == 1) before = live.headId("bad")!!; if (i == 2) hurt = live.headId("bad")!! }
        }
        spoil(root, hurt)
        Store(root).use { live ->
            // The person sees the note as it is and goes on writing in it.
            val now = live.get("bad")!!; assertEquals("80", now.text); live.save(now.copy(text = "Written after the damage"), now)
            val copy = Backups.write(live, File(home, "backups"), now = start); assertEquals(setOf("bad"), Backups.without(copy).left.damaged)
            val into = File(home, "restored"); Backups.restoreWhatIsWhole(copy, into)
            Store(into).use { back ->
                assertEquals("Written after the damage", back.get("bad")!!.text); assertEquals(1, back.headIds("bad").size, "one note, and no copies to choose between")
                assertTrue(back.history("bad").any { it.id == before }, "what came before the damage is there"); assertTrue(back.conflicts().isEmpty())
            }
        }
    }

    /** A note whose present state can no longer be read, beside whole ones. */
    private fun Store.hurtHead(id: String): String { val a = save(Doc(id = id, title = "Bad", text = "One")).doc; save(a.copy(text = "One and two"), a); return history(id).first { it.doc.text == "One" }.id }

    @Test fun oneDamagedNoteLeavesTheLibraryUsable() = profiles { home ->
        val root = File(home, "lib"); lateinit var hurt: String; lateinit var first: File
        Store(root).use { live ->
            live.save(Doc(id = "good", title = "Good", text = "Whole words", project = "Thesis")); live.save(Doc(id = "torn", title = "Torn", text = "Older")).doc.let { live.save(it.copy(text = "Newer"), it) }
            hurt = live.hurtHead("bad"); first = Backups.write(live, File(home, "backups"), now = start)
        }
        spoil(root, hurt)
        Store(root).use { live ->
            assertEquals(setOf("good", "torn"), live.list(true).mapTo(HashSet()) { it.id }); assertEquals(listOf("bad"), live.unreadable()); assertEquals("bad", live.called("bad"), "by the words the search still knows"); assertEquals("Torn", live.called("torn"))
            assertEquals(listOf("good"), live.search("whole").map { it.doc.id }); assertTrue(live.search("two").isEmpty()); assertTrue(live.lastModified("bad") > 0)
            assertEquals(3, live.gallery().entries.size); assertEquals("torn", live.firstActive()!!.id, "the newest that can be read"); assertTrue(live.conflicts().isEmpty())
            live.gallery().entries.single { it.id == "bad" }.let { assertNull(live.galleryHit(it)) }; assertEquals(3, live.gallery(GalleryFilter(alphabetical = true)).entries.size)
            // A project can still be made private, and what is not in it stays as it was.
            live.protectProject("Thesis"); assertTrue(live.get("good")!!.localOnly); assertFalse(live.get("torn")!!.localOnly)
            // The backup made before the damage puts the note right.
            assertTrue(first.inputStream().use { live.importArchive(it) } > 0); assertEquals("One and two", live.get("bad")!!.text); assertTrue(live.unreadable().isEmpty()); assertEquals(2, live.history("bad").size)
        }
    }

    @Test fun theVersionsOfANoteAreListedWithoutTheDamagedOnes() = profiles { home ->
        val root = File(home, "lib"); lateinit var hurt: String
        Store(root).use { live -> var d = live.save(Doc(id = "bad", text = "0")).doc; for (i in 1..80) { d = live.save(d.copy(text = "$i"), d).doc; if (i == 40) hurt = live.headId("bad")!! } }
        spoil(root, hurt)
        Store(root).use { live ->
            live.exportArchive(java.io.ByteArrayOutputStream()); val texts = live.history("bad").map { it.doc.text }
            assertEquals("80", texts.first()); assertEquals("0", texts.last()); assertTrue("39" in texts); assertFalse("40" in texts); assertFalse("41" in texts)
        }
    }

    @Test fun oneDamagedPdfHoldsBackOnlyItsPaper() = setUp { live, lib, folder, home ->
        live.blob(lib[F.PAPER_B].pdfHash!!).damage()
        val copy = Backups.write(live, folder, now = start); assertEquals(setOf(F.PAPER_B), Backups.without(copy).papers.keys); assertEquals(listOf(F.PAPER_B), live.missingFiles())
        val out = java.io.ByteArrayOutputStream(); assertEquals(setOf(F.PAPER_B), live.exportArchive(out).papers)
        Store(File(home, "other")).use { other -> other.importArchive(out.toByteArray().inputStream()); assertNull(other.get(F.PAPER_B)); assertEquals(live.get(F.PAPER_A)!!.pdfHash, other.get(F.PAPER_A)!!.pdfHash) }
        Backups.restoreWhatIsWhole(copy, File(home, "restored")).let { assertFalse(it.complete); assertEquals(setOf(F.PAPER_B), it.left.keys) }
    }

    @Test fun aNoteIsCalledByItsTitleOrItsFirstWordsAndNeverByItsProject() {
        fun kept(title: String, text: String) = "$title\nmy trip\n\n\n\n\nred\n$text\n"
        assertEquals("plan", kept("plan", "one two").words("my trip", listOf("", "red", ""))); assertEquals("one two", kept("", "\none two\nthree").words("my trip", listOf("", "red", "")))
        // An index without full-text search keeps only the words.
        assertEquals(" plan", " plan my trip one two".words("my trip", emptyList())); assertEquals("one two", " my trip one two".words("my trip", emptyList())); assertEquals("", "\nmy trip\n\n\n\n\n\n".words("my trip", emptyList()))
    }

    @Test fun rebuildingTheIndexKeepsADamagedNoteInSight() = profiles { home ->
        val root = File(home, "lib"); lateinit var hurt: String
        Store(root).use { live -> live.save(Doc(id = "good", title = "Good", text = "Whole")); hurt = live.hurtHead("bad") }
        spoil(root, hurt)
        Store(root).use { live ->
            live.rebuildIndex(); assertEquals(listOf("bad"), live.unreadable()); assertEquals("bad", live.called("bad")); assertEquals(setOf("bad", "good"), live.gallery().entries.mapTo(HashSet()) { it.id }); assertEquals(listOf("good"), live.search("whole").map { it.doc.id })
        }
    }

    @Test fun whatIsMendedObeysAProtectionMadeWhileItWasDamaged() = profiles { home ->
        val root = File(home, "lib"); lateinit var hurt: String; val out = java.io.ByteArrayOutputStream()
        Store(root).use { live -> val a = live.save(Doc(id = "bad", title = "Bad", text = "One", project = "Secret")).doc; hurt = live.headId("bad")!!; live.save(a.copy(project = "Open"), a); live.exportArchive(out) }
        spoil(root, hurt)
        Store(root).use { live ->
            live.protectProject("Secret"); live.importArchive(out.toByteArray().inputStream()); assertTrue(live.get("bad")!!.localOnly, "it once stood in a protected project")
            val sent = java.io.ByteArrayOutputStream(); live.exportSync(sent, emptySet()); Store(File(home, "other")).use { it.importArchive(sent.toByteArray().inputStream(), sync = true); assertNull(it.get("bad")) }
        }
    }

    @Test fun aPdfDamagedHereAndInTheBackupIsNotCalledWhole() = setUp { live, lib, folder, home ->
        val hash = lib[F.PAPER_B].pdfHash!!; Backups.write(live, folder, now = start); val whole = Backups.list(folder, start).first().name
        // As long as before, so that only reading them can tell.
        for (f in listOf(live.blob(hash), File(folder, "blobs/$hash"))) { val b = f.readBytes(); b[b.size / 2] = (b[b.size / 2] + 1).toByte(); f.writeBytes(b); if (f.name == hash) f.setLastModified(start - 400 * day) }
        val copy = Backups.write(live, folder, now = start + 60 * day); assertEquals(setOf(F.PAPER_B), Backups.without(copy).papers.keys); assertEquals(whole, Backups.whole(folder))
    }

    @Test fun oneLostPdfDoesNotTakeTheTurnOfTheOthers() = setUp { live, lib, folder, home ->
        Backups.write(live, folder, now = start); val hashes = File(folder, "blobs").listFiles()!!.map { it.name }.sorted(); assertTrue(hashes.size >= 2)
        for (hash in hashes.take(2)) for (f in listOf(live.blob(hash), File(folder, "blobs/$hash"))) f.damage()
        // One backup a day. Each looks for the damage of one more, and none that was found is forgotten.
        val named = (1..hashes.size).map { d -> Backups.without(Backups.write(live, folder, now = start + d * day)).papers.keys }
        val lost = lib.docs.values.filter { it.pdfHash in hashes.take(2) }.mapTo(HashSet()) { it.id }; assertEquals(lost, named.last().toSet(), "$named"); for ((a, b) in named.zipWithNext()) assertTrue(b.containsAll(a), "$named")
    }

    @Test fun pagesKeepWorkingInANotebookWithADamagedPast() = profiles { home ->
        val root = File(home, "lib"); lateinit var hurt: String
        Store(root).use { live -> var d = live.save(Doc(id = "book", text = "0", pages = 3)).doc; for (i in 1..80) { d = live.save(d.copy(text = "$i"), d).doc; if (i == 2) hurt = live.headId("book")!! } }
        database(root).use { db -> db.runSql("UPDATE journal SET payload=x'00' WHERE id=?", hurt) }
        Store(root).use { live -> val now = live.get("book")!!; assertEquals("80", now.text); val names = live.pageIds(now); assertEquals(3, names.toSet().size); assertEquals(names, live.pageIds(now)); assertEquals(4, live.changePages(now, PageEdit.INSERT, 1).pages) }
    }

    @Test fun aPdfCutShortHereNeverReplacesTheWholeOneInTheSecondPlace() = setUp { live, lib, folder, home ->
        val hash = lib[F.PAPER_B].pdfHash!!; val drive = File(home, "drive").apply { mkdirs() }; Backups.write(live, folder, now = start); Backups.mirror(folder, FolderPlace(drive)); assertTrue(File(drive, "blobs/$hash").whole())
        live.blob(hash).delete(); File(folder, "blobs/$hash").writeText("cut"); Backups.write(live, folder, now = start + day); Backups.mirror(folder, FolderPlace(drive)); assertTrue(File(drive, "blobs/$hash").whole())
    }

    @Test fun aBackupBroughtBackToAnotherDeviceBringsNotesAndPdfs() = setUp { live, lib, folder, home ->
        val copy = Backups.write(live, folder, now = start); val place = FolderPlace(folder)
        assertEquals(listOf(copy.name), Backups.copies(place))
        Store(File(home, "new")).use { other ->
            val mine = other.save(Doc(id = "mine", title = "Mine", text = "Written here")).doc
            val back = Backups.bringBack(other, place, copy.name)
            assertTrue(back.complete, back.summary); assertEquals(live.list(true).size, back.documents); assertEquals(lib.present.values.toSet().size, back.pdfs)
            for (doc in live.list(true)) { assertEquals(live.headId(doc.id), other.headId(doc.id), doc.id); doc.pdfHash?.let { assertTrue(other.blob(it).whole(), doc.id) } }
            assertEquals("Written here", other.get(mine.id)!!.text); assertTrue(other.missingFiles().isEmpty())
            val again = Backups.bringBack(other, place, copy.name)
            assertEquals(0, again.documents); assertEquals(0, again.pdfs); assertTrue(again.summary.startsWith("Everything in this backup is already here."), again.summary)
        }
    }

    @Test fun bringingABackupBackMendsWhatIsDamagedAndReplacesNothingNewer() = profiles { home ->
        val root = File(home, "lib"); val folder = File(home, "backups"); lateinit var name: String; lateinit var hurt: String; lateinit var lib: F.Library
        Store(root).use { live ->
            lib = F.build(live, loseFile = false)
            live.save(Doc(id = "bad", title = "Bad", text = "Kept")); hurt = live.headId("bad")!!
            val a = live.save(Doc(id = "newer", title = "Newer", text = "Then")).doc; val t = live.save(Doc(id = "trash", title = "Thrown away")).doc
            name = Backups.write(live, folder, now = start).name
            live.save(a.copy(text = "Now"), a); live.save(t.copy(deleted = true), t)
            live.blob(lib[F.PAPER_A].pdfHash!!).delete(); live.blob(lib[F.PAPER_B].pdfHash!!).damage()
        }
        spoil(root, hurt)
        Store(root).use { live ->
            assertEquals(listOf("bad"), live.unreadable())
            val back = Backups.bringBack(live, FolderPlace(folder), name)
            assertTrue(back.complete, back.summary); assertEquals(1, back.documents, "only the damaged note changed"); assertEquals(2, back.pdfs)
            assertEquals("Kept", live.get("bad")!!.text); assertEquals("Now", live.get("newer")!!.text); assertTrue(live.get("trash")!!.deleted, "what is in Trash stays there")
            assertTrue(live.blob(lib[F.PAPER_A].pdfHash!!).whole()); assertTrue(live.blob(lib[F.PAPER_B].pdfHash!!).whole()); assertTrue(live.missingFiles().isEmpty()); assertTrue(live.conflicts().isEmpty())
        }
    }

    @Test fun aBackupWithGapsBringsTheRestAndNamesThem() = setUp { live, lib, folder, home ->
        val name = Backups.write(live, folder, now = start).name; File(folder, "blobs/" + lib[F.PAPER_B].pdfHash).damage()
        Store(File(home, "new")).use { other ->
            val back = Backups.bringBack(other, FolderPlace(folder), name)
            assertEquals(mapOf(F.PAPER_B to lib[F.PAPER_B].title), back.left); assertFalse(back.complete); assertTrue(lib[F.PAPER_B].title.take(20) in back.summary, back.summary)
            assertNull(other.get(F.PAPER_B)); assertEquals(live.headId(F.PAPER_A), other.headId(F.PAPER_A)); assertTrue(other.missingFiles().isEmpty())
        }
        // One that cannot be read at all, as on a failing card, holds back its own paper only.
        val failing = object : BackupPlace by FolderPlace(folder) { override fun read(dir: String, name: String): java.io.InputStream = if (name == lib[F.PAPER_A].pdfHash) object : java.io.InputStream() { override fun read(): Int = throw java.io.IOException("I/O error") } else FolderPlace(folder).read(dir, name) }
        Store(File(home, "card")).use { other -> val back = Backups.bringBack(other, failing, name); assertEquals(setOf(F.PAPER_A, F.PAPER_B), back.left.keys); assertNull(other.get(F.PAPER_A)); assertTrue(other.list(true).isNotEmpty()) }
        // The same paper is whole here: the gap in the backup takes nothing away.
        assertTrue(Backups.bringBack(live, FolderPlace(folder), name).complete); assertTrue(live.blob(lib[F.PAPER_B].pdfHash!!).whole())
    }

    @Test fun aNoteStillDamagedAfterwardsIsNamed() = profiles { home ->
        val root = File(home, "lib"); val folder = File(home, "backups"); lateinit var name: String; lateinit var hurt: String
        Store(root).use { live -> live.save(Doc(id = "good", title = "Good")); name = Backups.write(live, folder, now = start).name; live.save(Doc(id = "bad", title = "Bad", text = "After")); hurt = live.headId("bad")!! }
        spoil(root, hurt)
        Store(root).use { live -> val back = Backups.bringBack(live, FolderPlace(folder), name); assertFalse(back.complete); assertEquals(setOf("bad"), back.damaged.keys); assertTrue("Still damaged here" in back.summary, back.summary) }
    }

    @Test fun aDamagedBackupChangesNoNote() = setUp { live, _, folder, home ->
        val copy = Backups.write(live, folder, now = start); val whole = copy.readBytes()
        for (bytes in listOf(whole.copyOf(whole.size - 9), whole.clone().also { it[it.size - 40] = (it[it.size - 40] + 1).toByte() })) {
            copy.writeBytes(bytes)
            Store(File(home, "new-" + uid())).use { other -> other.save(Doc(id = "mine", text = "Here")); assertTrue(runCatching { Backups.bringBack(other, FolderPlace(folder), copy.name) }.isFailure); assertEquals(listOf("mine"), other.list(true).map { it.id }) }
        }
        assertFailsWith<IllegalArgumentException> { Backups.bringBack(live, FolderPlace(folder), "../lib/x.folio") }
    }

    @Test fun aNoteThatWasPrivateOnceSaysThatItStaysHereAndACopyOfItDoesSync() = profiles { home ->
        Store(File(home, "lib")).use { live ->
            val a = live.save(Doc(id = "was", title = "Was private", text = "Secret", localOnly = true)).doc; val b = live.save(a.copy(localOnly = false, text = "Open now"), a).doc
            live.save(Doc(id = "open", text = "Always open")); assertTrue(live.staysHere("was")); assertFalse(live.staysHere("open"))
            val copy = live.save(b.restoredCopy(b, "Copy")).doc; assertFalse(live.staysHere(copy.id)); assertFalse(copy.localOnly)
            val sent = java.io.ByteArrayOutputStream(); live.exportSync(sent, emptySet())
            Store(File(home, "other")).use { it.importArchive(sent.toByteArray().inputStream(), sync = true); assertNull(it.get("was")); assertEquals("Open now", it.get(copy.id)!!.text); assertNotNull(it.get("open")) }
        }
    }
}
