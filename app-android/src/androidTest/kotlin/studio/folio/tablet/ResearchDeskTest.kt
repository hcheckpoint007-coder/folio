package studio.folio.tablet

import android.view.View
import android.widget.EditText
import folio.*
import folio.research.folioLinks
import org.junit.Assert.*
import org.junit.Test

/** A question, the passages that bear on it, and the note made of the ones that were kept. */
internal class ResearchDeskTest : WindowWalk() {
    private fun under(v: View): List<View> = listOf(v) + if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { under(v.getChildAt(it)) } else emptyList()
    private fun DeskFixtureActivity.desk(): List<View> = android.view.inspector.WindowInspector.getGlobalWindowViews().flatMap(::under).filter { it.isShown }
    private fun Walk.waits(what: String, test: (List<View>) -> Boolean) = until(what) { test(desk()) }
    private fun Walk.press(name: String) { waits(name) { l -> l.any { it.contentDescription?.startsWith(name) == true || (it as? android.widget.TextView)?.text?.toString() == name } }
        // Only what a finger could press: the header has an Undo of its own, which is still fading out when one arrives here quickly.
        on { desk().last { (it.contentDescription?.startsWith(name) == true || (it as? android.widget.TextView)?.text?.toString() == name) && it.hasOnClickListeners() && it.isClickable }.performClick() }; ins.waitForIdleSync() }
    private fun Walk.reads(t: String) = waits(t) { l -> l.any { (it as? android.widget.TextView)?.text?.contains(t) == true } }

    @Test fun aQuestionBecomesANoteWithItsSourcesAndBack() = walk {
        var ready = false; on { if (android.os.Build.VERSION.SDK_INT >= 29 && androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("night") != null) settings.night = true; work({ store.study(); store.get("study-notes")!! }) { open(it); ready = true } }; until("the study") { ready && doc.id == "study-notes" }
        val before = on { store.list().associate { it.id to store.headId(it.id) } }
        on { research("Does retrieval practice help recall?") }; reads("Nothing here".takeIf { false } ?: "passages from"); reads("Where sources differ"); snap("r1-found")
        assertEquals("looking changes nothing", before, on { store.list().associate { it.id to store.headId(it.id) } })
        press("Keep passage 1"); press("Keep passage 2"); reads("2 kept"); on { desk().filterIsInstance<EditText>().last().setText("The gain is large after a day.") }; snap("r2-kept")
        press("Make a note"); reads("Written down"); snap("r3-written")
        val made = on { store.list().single { it.title.startsWith("Does retrieval practice help recall") } }; assertTrue(made.text, "The gain is large after a day." in made.text && folioLinks(made.text).size == 2)
        for (l in folioLinks(made.text).filter { it.kind == folio.research.LinkKind.EXCERPT }) assertTrue("the link leads to a marked passage", on { store.list() }.any { d -> d.excerpts.any { it.id == l.id && it.quote.isNotBlank() && it.rects.isNotEmpty() } })
        press("Undo"); until("all of it is back") { store.list().none { it.id == made.id } && store.list().sumOf { it.excerpts.size } == 1 }
    }
}
