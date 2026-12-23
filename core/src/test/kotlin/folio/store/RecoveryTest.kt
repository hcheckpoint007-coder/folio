package folio

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

// Test-only access to the single live connection for genuine SQLite error injection.
private fun Store.connection() = Store::class.java.getDeclaredField("db").apply {
    isAccessible = true
}.get(this) as SQLiteConnection

object CrashFixture {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.single().endsWith("-crash-profile"))
        val store = Store(File(args.single()))
        store.save(Doc(id = "checkpoint", text = "Committed", strokes = sampleInk()))
        val db = store.connection()
        db.runSql("BEGIN IMMEDIATE")
        db.runSql("DELETE FROM heads")
        db.runSql("DELETE FROM library")
        // No close, shutdown hook or rollback. Only this disposable child exits.
        Runtime.getRuntime().halt(23)
    }
}

class RecoveryTest {
    @Test fun processDeathAfterSaveAndMidTransaction() = profiles { temp ->
        val profile = File(temp, "writer-crash-profile")
        val java = File(System.getProperty("java.home"), "bin/java")
        val classes = listOf(CrashFixture::class.java, Store::class.java, Unit::class.java, SQLiteConnection::class.java,
            BundledSQLiteDriver::class.java, Json::class.java, KSerializer::class.java)
        val cp = classes.map { File(it.protectionDomain.codeSource.location.toURI()) }
            .distinct().joinToString(File.pathSeparator)
        val process = ProcessBuilder(java.absolutePath, "-cp", cp, CrashFixture::class.java.name, profile.absolutePath)
            .redirectErrorStream(true).start()
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS))
            assertEquals(23, process.exitValue(), process.inputStream.bufferedReader().readText())
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
        Store(profile).use {
            val saved = it.list().single()
            assertEquals("Committed", saved.text)
            assertEquals(sampleInk(), saved.strokes)
            assertEquals(1, it.history(saved.id).size)
            assertEquals(listOf("ok"), it.connection().strings("PRAGMA integrity_check"))
            it.save(saved.copy(text = "Writable after restart"))
        }
    }

    @Test fun diskFullRollsBackJournalIndexAndHeads() = profiles { root ->
        val doc = Doc(text = "saved")
        Store(root).use { store ->
            val original = store.save(doc)
            val db = store.connection()
            assertEquals("exclusive", db.strings("PRAGMA locking_mode").single())
            assertEquals("wal", db.strings("PRAGMA journal_mode").single())
            assertEquals(2, db.rows("PRAGMA synchronous") { getInt(0) }.single())
            val pages = db.rows("PRAGMA page_count") { getInt(0) }.single()
            db.runSql("PRAGMA max_page_count=$pages")
            val failure = assertFails { store.save(doc.copy(text = "failed ".repeat(100_000))) }
            assertTrue(failure.message.orEmpty().contains("full", ignoreCase = true), failure.toString())
            assertEquals(listOf(original), store.history(doc.id))
            assertEquals(doc, store.get(doc.id))
            assertEquals(doc, store.search("saved").single().doc)
            assertTrue(store.search("failed").isEmpty())
            db.runSql("PRAGMA max_page_count=1000000")
            store.save(doc.copy(text = "retry"))
        }
        Store(root).use { assertEquals("retry", it.get(doc.id)!!.text) }
    }

    @Test fun permissionDeniedDoesNotInstallPartialBlob() = profiles { root ->
        Store(root).use { store ->
            val contents = "attachment".encodeToByteArray()
            val dir = File(root, "blobs")
            assertTrue(dir.mkdir())
            val permissions = Files.getPosixFilePermissions(dir.toPath())
            try {
                Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("r-x------"))
                if (!dir.canWrite()) {
                    assertFails { store.putBlob(contents.inputStream()) }
                    assertTrue(dir.listFiles().orEmpty().isEmpty())
                } else {
                    // A privileged test runner can ignore POSIX permissions. Force
                    // an unusable attachment destination even for that runner.
                    assertTrue(dir.delete())
                    assertTrue(dir.createNewFile())
                    assertFails { store.putBlob(contents.inputStream()) }
                    assertTrue(dir.delete())
                    assertTrue(dir.mkdir())
                }
            } finally {
                Files.setPosixFilePermissions(dir.toPath(), permissions)
            }
            assertEquals(contents.checksum(), store.putBlob(contents.inputStream()))
            assertTrue(root.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
        }
    }

    @Test fun failedMigrationRollsBackThenReindexesAllOldHeads() = profiles { root ->
        val sample = Store(root).use { it.sample() }
        database(root).use { db ->
            db.write {
                db.runSql("DROP TABLE words")
                db.runSql("DROP TABLE library")
                db.runSql("DELETE FROM settings WHERE name='index'")
                // Undo format 3 as well, so this is the database a first release left behind.
                db.runSql("DROP TABLE delivery")
                db.runSql("DROP TABLE peers")
                db.runSql("ALTER TABLE journal DROP COLUMN paged")
                db.runSql("PRAGMA user_version=1")
            }
            val before = db.strings("SELECT id FROM heads ORDER BY id")
            assertFails { db.migrate(false) { error("Injected reindex failure") } }
            assertEquals(1, db.rows("PRAGMA user_version") { getInt(0) }.single())
            assertTrue(db.strings("SELECT name FROM sqlite_master WHERE name='library'").isEmpty())
            assertEquals(before, db.strings("SELECT id FROM heads ORDER BY id"))
        }
        Store(root).use { upgraded ->
            assertEquals(3, upgraded.list().size)
            assertEquals(sample, upgraded.search("counterexample").single().doc)
            assertEquals(3, upgraded.connection().rows("PRAGMA user_version") { getInt(0) }.single())
            assertEquals("before-format-3.sqlite", upgraded.upgradeBackup)
            upgraded.connection().runSql("PRAGMA user_version=999")
        }
        assertFails { Store(root) }
        database(root).use { db ->
            assertEquals(999, db.rows("PRAGMA user_version") { getInt(0) }.single())
            assertEquals(3, db.strings("SELECT id FROM journal").size)
        }
    }

    @Test fun damagedJournalOrAttachmentFailsClosed() = profiles { root ->
        val paper = Store(root).use { store ->
            store.sample()
            val source = store.get("sample-paper")!!
            store.blob(source.pdfHash!!).writeText("Damaged")
            // Damaged bytes never leave as if they were good: the paper is held back and named, and the rest goes.
            val out = java.io.ByteArrayOutputStream(); assertEquals(setOf(source.id), store.exportArchive(out).papers)
            Store(File(root, "elsewhere")).use { it.importArchive(out.toByteArray().inputStream()); kotlin.test.assertNull(it.get(source.id)); assertTrue(it.get("sample-notes") != null) }
            source
        }
        database(root).use { it.runSql("UPDATE journal SET payload=x'00' WHERE doc=?", paper.id) }
        Store(root).use { store ->
            assertFails { store.get(paper.id) }
            assertTrue(store.get("sample-notes")!!.strokes.isNotEmpty())
        }
    }
}
