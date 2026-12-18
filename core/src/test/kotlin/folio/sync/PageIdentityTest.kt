package folio

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The first milestone of the sync brief: an edit follows the sheet it was made on, not the position. */
class PageIdentityTest {
    private val blank = Doc(id = "notebook", pages = 2)
    private val quote = Excerpt(id = "x1", sourceId = "paper", hash = "a".repeat(64), page = 3, label = "p. 4",
        rects = listOf(Rect(0f, 0f, 1f, 1f)))

    @Test fun anEditFollowsTheOriginalSecondPageAfterTheOtherDeviceReordersTwoBlankPages() = profiles { home ->
        Store(File(home, "mac")).use { mac ->
            Store(File(home, "tab")).use { tab ->
                mac.save(blank)
                mac.deliver(tab)
                val shared = tab.get("notebook")!!
                // Offline: the Mac moves the second sheet in front of the first.
                mac.save(mac.changePages(mac.get("notebook")!!, PageEdit.MOVE, 1, 0))
                // Offline: the tablet writes on the original second sheet, bookmarks it and links an excerpt.
                tab.save(shared.copy(strokes = listOf(Stroke(id = "ink", page = 1, order = 1)), bookmarks = listOf(1),
                    excerpts = listOf(quote)), shared)
                mac.deliver(tab); tab.deliver(mac); mac.deliver(tab)
                for (store in listOf(mac, tab)) {
                    assertTrue(store.conflicts().isEmpty(), "No conflict is needed: the edits are independent")
                    val merged = store.get("notebook")!!
                    assertEquals(0, merged.strokes.single().page, "The stroke stays on the sheet that moved to the front")
                    assertEquals(listOf(0), merged.bookmarks)
                    assertEquals(listOf(quote), merged.excerpts)
                }
                assertEquals(mac.get("notebook"), tab.get("notebook"))
            }
        }
    }
}
