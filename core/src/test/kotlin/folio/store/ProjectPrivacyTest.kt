package folio

import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProjectPrivacyTest {
    @Test fun aDelayedPeerCannotReceiveProtectedHashes() = profiles { home ->
        Store(File(home, "peer")).use { store ->
            store.save(Doc(project="private"))
            val snapshot = folio.transport.PeerInventory(store)
            assertTrue(snapshot.ids.isNotEmpty())
            store.protectProject("private")
            val bytes = ByteArrayOutputStream()
            assertFails { snapshot.send(java.io.DataOutputStream(bytes)) }
            assertEquals(0,bytes.size())
            assertTrue(folio.transport.PeerInventory(store).ids.isEmpty())
        }
    }

    @Test fun failedRestoreRollsBackPolicyAndReopenedHistoryUsesCurrentPrivacy() = profiles { home ->
        val restricted = Doc(project = "old project")
        val incomplete = Store(File(home, "source")).use { source ->
            source.protectProject(restricted.project)
            val parent = source.save(restricted)
            source.save(parent.doc.copy(text = "child"))
            source.bundle(known = setOf(parent.id))
        }
        val profile = File(home, "target")
        val item = Doc(project = restricted.project)
        Store(profile).use { target ->
            repeat(70) { target.save(item.copy(text = "entry-$it")) }
            val ids = target.inventory()
            assertFails { target.importArchive(incomplete.inputStream()) }
            assertFalse(target.isProtected(item.project))
            assertFalse(target.get(item.id)!!.localOnly)
            assertEquals(ids, target.inventory())
        }
        Store(profile).use { target ->
            val prior = target.history(item.id)
            assertFalse(prior.first().doc.localOnly)
            target.protectProject(item.project)
            assertTrue(prior.all { it.doc.localOnly })
        }
    }

    @Test fun existingMovedDeletedAndFutureDocsStayLocalAfterRestart() = profiles { home ->
        val project = "Café"
        val first = Doc(project = project, text = "original")
        val moved = first.copy(project = "Inbox", text = "moved")
        val deleted = Doc(project = project, deleted = true)
        val shared = Doc(title = "public")
        val key = Store(home).use { store ->
            store.save(first)
            store.save(moved)
            store.save(deleted)
            val public = store.save(shared)
            store.protectProject("  CAFE\u0301  ")
            store.protectProject(project)
            assertTrue(store.isProtected("café"))
            assertFalse(store.isProtected("Inbox"))
            assertTrue(store.history(first.id).all { it.doc.localOnly })
            assertEquals(moved.copy(localOnly = true), store.search("moved").single().doc)
            assertTrue(store.list(true).first { it.deleted }.localOnly)
            // An editor may still be showing the pre-policy copy.
            val next = store.save(moved.copy(text = "after"), moved)
            assertTrue(next.doc.localOnly)
            assertTrue(store.conflicts().isEmpty())
            assertEquals(setOf(public.id), store.inventory())
            public.id
        }
        Store(home).use { store ->
            assertTrue(store.isProtected(project))
            assertTrue(store.get(first.id)!!.localOnly)
            assertTrue(store.save(Doc(project = " CAFÉ ", localOnly = false)).doc.localOnly)
            assertTrue(store.save(moved.copy(localOnly = false)).doc.localOnly)
            assertEquals(setOf(key), store.inventory())
            val outbound = store.bundle(sync = true).decodeToString()
            assertTrue(first.id !in outbound && deleted.id !in outbound && "café" !in outbound)
        }
    }

    @Test fun completeBackupsPreservePoliciesIncludingEmptyProjectsButSyncRejectsThem() = profiles { home ->
        val doc = Doc(project = "sealed")
        val bytes = Store(File(home, "a")).use { a ->
            a.save(doc)
            a.protectProject("sealed")
            a.protectProject("empty")
            assertEquals("FOLIO001", a.bundle(sync = true).copyOf(8).decodeToString())
            a.bundle()
        }
        assertEquals("FOLIO002", bytes.copyOf(8).decodeToString())
        Store(File(home, "b")).use { b ->
            assertFails { b.importArchive(bytes.inputStream(), true) }
            val damaged = bytes.copyOf().apply { this[81] = (this[81] + 1).toByte() }
            assertFails { b.importArchive(damaged.inputStream()) }
            assertFalse(b.isProtected("empty"))
            assertEquals(1, b.importArchive(bytes.inputStream()))
            assertEquals(0, b.importArchive(bytes.inputStream()))
            assertTrue(b.isProtected("empty"))
            assertTrue(b.get(doc.id)!!.localOnly)
            assertTrue(b.save(Doc(project = "empty")).doc.localOnly)
            assertTrue(b.inventory().isEmpty())
        }
    }

    @Test fun incomingHistoryCannotBypassPolicyOrBlockOtherDocuments() = profiles { home ->
        Store(File(home, "a")).use { a ->
            Store(File(home, "b")).use { b ->
                b.protectProject("personal")
                val hash = a.putBlob("only there".byteInputStream())
                val doc = Doc(project = "PERSONAL", kind = Kind.PDF, pdfHash = hash)
                a.save(doc)
                a.save(doc.copy(project = "public"))
                val shared = a.save(Doc(project = "public"))
                assertEquals(1, a.deliver(b))
                assertEquals(2, b.deferredSyncChanges())
                assertEquals(setOf(shared.id), b.inventory())
                assertFalse(b.blob(hash).exists())
                assertEquals(null, b.get(doc.id))
                assertEquals(2, a.history(doc.id).size)
                // Manual local restore is explicit. All historical changes remain private.
                assertEquals(2, b.importArchive(a.bundle().inputStream()))
                assertTrue(b.history(doc.id).all { it.doc.localOnly })
                assertTrue(b.blob(hash).isFile)
                assertEquals(setOf(shared.id), b.inventory())
            }
        }
    }

    @Test fun conflictingHeadsRemainRecoverableAndRestricted() = profiles { home ->
        Store(File(home, "a")).use { a ->
            Store(File(home, "b")).use { b ->
                val base = Doc(text = "one")
                a.save(base)
                a.deliver(b)
                a.save(base.copy(project = "new private", text = "A"))
                b.save(base.copy(text = "B"))
                b.deliver(a)
                a.protectProject("new private")
                val heads = a.conflicts()
                assertEquals(setOf("A", "B"), heads.map { it.doc.text }.toSet())
                assertTrue(heads.all { it.doc.localOnly })
                assertTrue(a.resolve(base.copy(text = "resolved")).doc.localOnly)
                assertTrue(a.inventory().isEmpty())
            }
        }
    }

    @Test fun inFlightArchiveStopsOnPrivacyChange() = profiles { home ->
        Store(home).use { store ->
            val doc = Doc(project = "pending", text = "classified")
            store.save(doc)
            val capture = object : ByteArrayOutputStream() {
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    super.write(bytes, offset, length)
                    if (!store.isProtected("pending")) store.protectProject("pending")
                }
            }
            assertFails { store.exportArchive(capture, sync = true) }
            assertFalse("classified" in capture.toString("UTF-8"))
        }
    }

    @Test fun historiesWithMovesAcrossManyCheckpointsRetainEveryVersion() = profiles { home ->
        val random = Random(233)
        val docs = List(12) { Doc(id = "doc-$it") }.toMutableList()
        val expected = docs.associate { it.id to mutableListOf<Doc>() }
        val archive = Store(File(home, "a")).use { store ->
            repeat(1_200) { i ->
                val index = random.nextInt(docs.size)
                val old = docs[index]
                val next = old.copy(
                    project = if (index % 3 == 0 && i % 7 == 0) "Personal" else "Open",
                    text = "observation-$i", deleted = random.nextInt(8) == 0
                )
                store.save(next)
                docs[index] = next
                expected.getValue(next.id).add(next)
            }
            store.protectProject("Personal")
            store.bundle()
        }
        Store(File(home, "b")).use { b ->
            assertEquals(1200, b.importArchive(archive.inputStream()))
            val public = mutableSetOf<String>()
            for ((id, values) in expected) {
                val hidden = values.any { it.project == "Personal" }
                val revisions = b.history(id).toList()
                assertEquals(values.asReversed().map { it.copy(localOnly = hidden) }, revisions.map { it.doc })
                if (!hidden) public.addAll(revisions.map { it.id })
            }
            assertEquals(public, b.inventory())
        }
    }
}
