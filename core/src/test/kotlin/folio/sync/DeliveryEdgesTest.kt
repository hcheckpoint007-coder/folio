package folio.sync

import folio.*
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** C4 cases the other sync tests do not cover: wrong clocks, and a stale backup brought back. */
class DeliveryEdgesTest {
    private val day = 86_400_000L

    @Test fun aClockDaysAheadOrBehindNeverDecidesWhichEditIsNewest() = profiles { home ->
        Store(File(home, "mac")).use { mac -> Store(File(home, "tab")).use { tab ->
            mac.clock = { System.currentTimeMillis() + 3 * day }   // the Mac thinks it is three days later
            tab.clock = { System.currentTimeMillis() - 2 * day }   // the tablet thinks it is two days earlier
            mac.save(Doc(id = "n", title = "Plan", text = "Mac wrote this first"))
            mac.deliver(tab)
            // The tablet edits after it received the Mac's text, with a clock five days behind it.
            tab.save(tab.get("n")!!.copy(text = "Tablet wrote this second"), tab.get("n")!!)
            tab.deliver(mac)
            mac.save(mac.get("n")!!.copy(text = "Mac wrote this third"), mac.get("n")!!)
            mac.deliver(tab)
            for (s in listOf(mac, tab)) {
                assertEquals("Mac wrote this third", s.get("n")!!.text, "the latest edit in the history wins, whatever the clocks say")
                assertTrue(s.conflicts().isEmpty(), "edits made one after another are not a conflict")
            }
            assertEquals(mac.history("n").map { it.id }.toSet(), tab.history("n").map { it.id }.toSet())
        } }
    }

    @Test fun aStaleBackupRestoredAndSyncedCannotBringBackWhatWasTrashed() = profiles { home ->
        Store(File(home, "live")).use { live ->
            live.save(Doc(id = "keep", title = "Keep", text = "still here"))
            live.save(Doc(id = "gone", title = "Gone", text = "trashed later"))
            val copy = Backups.write(live, File(home, "backups"))
            live.save(live.get("gone")!!.copy(deleted = true), live.get("gone")!!)
            live.save(live.get("keep")!!.copy(text = "still here, edited"), live.get("keep")!!)
            val restored = File(home, "restored")
            Backups.restore(copy, restored)
            Store(restored).use { stale ->
                assertEquals(false, stale.get("gone")!!.deleted, "the old copy predates the trash")
                stale.deliver(live)
                assertEquals(true, live.get("gone")!!.deleted, "the stale copy does not resurrect it")
                assertEquals("still here, edited", live.get("keep")!!.text, "nor roll back a newer edit")
                live.deliver(stale)
                assertEquals(true, stale.get("gone")!!.deleted, "and the stale device catches up")
                assertEquals("still here, edited", stale.get("keep")!!.text)
                assertTrue(live.conflicts().isEmpty() && stale.conflicts().isEmpty())
            }
        }
    }
}
