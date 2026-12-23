package folio

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun framed(vararg records: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    DataOutputStream(out).apply {
        writeBytes("FOLIO001")
        writeInt(records.size)
        for (record in records) {
            writeByte(2)
            writeBytes(record.checksum())
            writeInt(record.size)
            write(record)
        }
        write(MessageDigest.getInstance("SHA-256").digest(out.toByteArray()))
    }
    return out.toByteArray()
}

class ArchiveTest {
    @Test fun missingAttachmentRepairsWithoutDuplicatingRevisions() = profiles { root ->
        val dest = File(root, "b")
        Store(File(root, "a")).use { a ->
            a.sample()
            val hash = a.get("sample-paper")!!.pdfHash!!
            Store(dest).use { b ->
                a.deliver(b)
                assertTrue(b.blob(hash).delete())
                assertTrue(hash !in b.inventory())
            }
            val interrupted = File(dest, "folio-transfer-123456.tmp").apply { writeText("interrupted") }
            val unrelated = File(dest, "other.tmp").apply { writeText("untouched") }
            Store(dest).use { b ->
                assertTrue(!interrupted.exists() && unrelated.exists())
                assertEquals(0, a.deliver(b))
                assertEquals(a.inventory(), b.inventory())
                assertContentEquals(a.blob(hash).readBytes(), b.blob(hash).readBytes())
            }
        }
    }

    @Test fun resumesAfterRestartAndVerifiesTheEntireBlob() = profiles { tmp ->
        val sourceDir = File(tmp, "send")
        val sinkDir = File(tmp, "receive")
        val payload = Random(4).nextBytes(300_000)
        Store(sourceDir).use { source ->
            val hash = source.putBlob(payload.inputStream())
            val paper = Doc(title = "Paper", kind = Kind.PDF, pdfHash = hash)
            source.save(paper)
            val full = source.bundle(sync = true)
            val cut = 123_456
            Store(sinkDir).use { sink ->
                assertFails { sink.importArchive(full.copyOf(cut).inputStream(), sync = true) }
                assertTrue(sink.list().isEmpty())
                assertTrue(sink.inventory().single().startsWith("$hash@"))
            }
            Store(sinkDir).use { sink ->
                val delta = source.bundle(sink.inventory(), sync = true)
                assertTrue(delta.size < full.size - 120_000)
                assertEquals(1, sink.importArchive(delta.inputStream(), sync = true))
                assertEquals(source.inventory(), sink.inventory())
                assertEquals(paper, sink.get(paper.id))
                assertContentEquals(payload, sink.blob(hash).readBytes())
                assertEquals(0, source.deliver(sink))
                assertEquals(44, source.bundle(sink.inventory(), sync = true).size)
            }
            Store(File(tmp, "damaged")).use { sink ->
                val broken = full.copyOf(cut).apply { this[lastIndex] = (last() + 1).toByte() }
                assertFails { sink.importArchive(broken.inputStream(), sync = true) }
                assertFails { source.deliver(sink) }
                assertTrue(sink.inventory().isEmpty())
                assertEquals(1, source.deliver(sink))
            }
        }
    }

    @Test fun malformedFramesHashMismatchesAndMissingParentsCannotPartiallyCommit() = profiles { root ->
        Store(root).use { target ->
            val original = target.save(Doc(title = "Before"))
            val one = Change.create(Revision("", Doc(), emptyList(), "a", 1), Edit.CREATE, null).encode()
            val absent = Change.create(Revision("", Doc(), listOf("f".repeat(64)), "b", 2), Edit.WRITE, null).encode()
            val wrongParent = Change.create(Revision("", Doc(), listOf(original.id), "b", 2), Edit.WRITE, null).encode()
            val ok = framed(one)
            val badId = ok.copyOf().apply { "../".encodeToByteArray().copyInto(this, 13) }
            val large = ok.copyOf().apply { this[77] = 0x7f }
            val tooMany = ok.copyOf().apply { this[8] = 0x7f }
            val digest = ok.copyOf().apply { this[99] = (this[99] + 1).toByte() }
            val unknown = ok.copyOf().apply { this[12] = 3 }
            val badTrailer = ok.copyOf().apply { this[lastIndex] = (last() + 1).toByte() }
            val invalidJson = framed("secret-invalid-fragment".encodeToByteArray())
            val malformed = listOf(
                byteArrayOf(), ok.copyOf(10), ok.copyOf(ok.size - 1), ok + byteArrayOf(4),
                badId, large, tooMany, digest, unknown, badTrailer, invalidJson, framed(one, one),
                framed(one, absent), framed(one, wrongParent)
            )
            for (bad in malformed) {
                val error = assertFails { target.importArchive(bad.inputStream()) }
                assertTrue("secret-invalid-fragment" !in error.stackTraceToString())
                assertEquals(listOf(original.doc), target.list())
                assertEquals(setOf(original.id), target.inventory())
            }
            assertFails { target.blob("../notes") }
            assertFails { target.save(Doc(kind = Kind.PDF, pdfHash = "1".repeat(64))) }
            assertEquals(1, target.importArchive(ok.inputStream()))
        }
    }

    @Test fun childBeforeParentsAndReplayedBundlesAreSafe() = profiles { root ->
        val base = Doc(text = "One")
        val first = Change.create(Revision("", base, emptyList(), "a", 50), Edit.CREATE, null).encode()
        val second = Change.create(
            Revision("", base.copy(text = "Two"), listOf(first.checksum()), "b", 10),
            Edit.WRITE, base
        ).encode()
        val reversed = framed(second, first)
        Store(root).use { target ->
            assertFails { target.importArchive(framed(second).inputStream()) }
            assertEquals(2, target.importArchive(reversed.inputStream()))
            assertEquals("Two", target.get(base.id)!!.text)
            assertEquals(0, target.importArchive(reversed.inputStream()))
        }
    }

    @Test fun invalidDeltaNeverPublishesItsStagedAttachment() = profiles { root ->
        Store(File(root, "a")).use { source ->
            val draft = Doc()
            val original = source.save(draft)
            val hash = source.putBlob("new attachment".byteInputStream())
            source.save(draft.copy(pdfHash = hash, kind = Kind.PDF))
            val incomplete = source.bundle(known = setOf(original.id))
            Store(File(root, "b")).use { dest ->
                assertFails { dest.importArchive(incomplete.inputStream()) }
                assertTrue(dest.list().isEmpty())
                assertTrue(!dest.blob(hash).exists())
            }
        }
    }

    @Test fun localOnlyHistoryCannotEscapeOrBeChangedThroughSync() = profiles { root ->
        Store(File(root, "a")).use { a ->
            val hash = a.putBlob("private-attachment".byteInputStream())
            val hidden = Doc(title = "private-title", localOnly = true, kind = Kind.PDF, pdfHash = hash)
            val public = Doc(title = "Shared")
            a.save(hidden)
            a.save(hidden.copy(localOnly = false))
            val sharedId = a.save(public).id
            assertEquals(setOf(sharedId), a.inventory())
            val data = a.bundle(sync = true).decodeToString()
            assertTrue("private-title" !in data && "private-attachment" !in data && hash !in data)
            Store(File(root, "b")).use { b ->
                assertEquals(1, a.deliver(b))
                assertEquals(listOf(public), b.list())
                b.save(Doc(id = hidden.id, text = "inbound"))
                assertEquals(0, b.deliver(a))
                assertEquals(1, a.deferredSyncChanges())
                assertEquals(hidden.copy(localOnly = false), a.get(hidden.id))
            }
            Store(File(root, "backup")).use { backup ->
                val archive = a.bundle()
                assertFails { backup.importArchive(archive.inputStream(), sync = true) }
                assertTrue(backup.list().isEmpty())
                backup.importArchive(archive.inputStream())
                assertEquals(a.list(), backup.list())
                assertEquals(a.inventory(), backup.inventory())
                assertEquals(2, backup.history(hidden.id).size)
            }
        }
    }

    @Test fun newlyPrivateEditDefersOnlyThatDocumentsRemoteChanges() = profiles { root ->
        val aDir = File(root, "local")
        Store(File(root, "remote")).use { b ->
            val initial = Doc(text = "Previously shared")
            val hidden = initial.copy(text = "Private work", localOnly = true)
            val elsewhere = initial.copy(text = "Other device")
            val unrelated = Doc(text = "An independent update")
            Store(aDir).use { a ->
                a.save(initial)
                a.deliver(b)
                a.save(hidden)
                b.save(elsewhere)
                b.save(unrelated)
                assertTrue(a.inventory().isEmpty())
                assertEquals(1, b.deliver(a))
                assertEquals(0, b.deliver(a))
                assertEquals(hidden, a.get(initial.id))
                assertEquals(unrelated, a.get(unrelated.id))
                assertEquals(0, a.deliver(b))
                assertEquals(elsewhere, b.get(initial.id))
            }
            Store(aDir).use { a ->
                assertEquals(1, a.deferredSyncChanges())
                val export = a.bundle(sync = true).decodeToString()
                assertTrue(initial.id !in export && hidden.text !in export)
                assertEquals(setOf(b.history(unrelated.id).single().id), a.inventory())
            }
        }
    }

    @Test fun untrustedReferenceCannotPublishAnExistingPrivateAttachment() = profiles { root ->
        Store(root).use { target ->
            val hash = target.putBlob("secret".byteInputStream())
            target.save(Doc(kind = Kind.PDF, pdfHash = hash, localOnly = true))
            val request = Change.create(
                Revision("", Doc(kind = Kind.PDF, pdfHash = hash), emptyList(), "remote", 1), Edit.CREATE, null
            ).encode()
            assertFails { target.importArchive(framed(request).inputStream(), sync = true) }
            assertTrue(target.inventory().isEmpty())
        }
    }

    /** The next change of a paper cannot be taken without the one before it, so neither is sent, and every other note still arrives. */
    @Test fun aPaperWithoutItsPdfHoldsBackAllItsChangesAndNothingElse() = profiles { root ->
        Store(File(root, "a")).use { a -> Store(File(root, "b")).use { b ->
            val hash = a.putBlob("%PDF-1.7 synthetic".byteInputStream()); a.save(Doc(id = "paper", title = "Paper", kind = Kind.PDF, pdfHash = hash)); assertTrue(a.blob(hash).delete())
            val paper = a.get("paper")!!; a.save(paper.copy(kind = Kind.NOTE, pdfHash = null, text = "Now a note"), paper); a.save(Doc(id = "note", text = "Travels anyway"))
            a.deliver(b); assertEquals("Travels anyway", b.get("note")!!.text); assertNull(b.get("paper"))
            a.putBlob("%PDF-1.7 synthetic".byteInputStream()); a.deliver(b); assertEquals("Now a note", b.get("paper")!!.text); assertEquals(a.inventory(), b.inventory())
        } }
    }
}
