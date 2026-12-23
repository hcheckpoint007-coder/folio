package folio.fixtures

import folio.*
import folio.fixtures.ResearchFixture as F
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** One PDF whose file has gone missing must not stop exports, backups or sync of everything else. */
class MissingFileTest {
    @Test fun aLostPdfHoldsBackOnlyItsDocumentAndIsReported() = profiles { home ->
        Store(File(home, "lost")).use { store ->
            val lib = F.build(store, loseFile = true)
            assertEquals(listOf(F.MISSING), store.missingFiles(), "the document whose file is gone is named")
            val shared = lib.docs.keys.filter { it != F.MISSING && it != F.PRIVATE_NOTE && store.get(it) != null }

            // Sync and the entire-library export both succeed and carry every other document.
            for (sync in listOf(true, false)) {
                val bytes = store.bundle(sync = sync)
                Store(File(home, "peer-$sync")).use { peer ->
                    peer.importArchive(ByteArrayInputStream(bytes), sync = sync)
                    for (id in shared) assertEquals(store.get(id)!!.text, peer.get(id)?.text, "$id arrives intact (sync=$sync)")
                    assertNull(peer.get(F.MISSING), "the document without its file is held back, not sent half")
                    assertTrue(peer.missingFiles().isEmpty())
                }
            }

            // The daily backup succeeds and restores everything else.
            val folder = File(home, "backups")
            val copy = Backups.write(store, folder)
            val restored = File(home, "restored")
            assertEquals(setOf(F.MISSING), Backups.restoreWhatIsWhole(copy, restored).left.keys, "and the restore says what it lacks")
            Store(restored).use { back -> for (id in shared) assertNotNull(back.get(id), "$id restored") }
        }
    }
}
