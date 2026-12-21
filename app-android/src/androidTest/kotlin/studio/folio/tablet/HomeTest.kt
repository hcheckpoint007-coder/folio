package studio.folio.tablet

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Test

/** Home shows only what is really in the library, and every way out of it leads where it says. */
class HomeTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private fun all(v: View): List<View> = if (v.visibility != View.VISIBLE) emptyList() else listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun DeskFixtureActivity.shown() = librarySheet?.takeIf { it.isShowing }?.window?.decorView?.let(::all).orEmpty()
    private fun DeskFixtureActivity.words() = shown().filterIsInstance<TextView>().map { it.text.toString() }
    private fun DeskFixtureActivity.named(start: String) = shown().first { it.isClickable && (it.contentDescription?.startsWith(start) == true || (it as? TextView)?.text?.startsWith(start) == true) }
    private fun desk(body: (ActivityScenario<DeskFixtureActivity>) -> Unit) = ActivityScenario.launch<DeskFixtureActivity>(
        Intent(ins.targetContext, DeskFixtureActivity::class.java).putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { run -> until(run, "the app") { it.status != null && it.pageReady }; body(run) }
    private fun until(run: ActivityScenario<DeskFixtureActivity>, what: String, ok: (DeskFixtureActivity) -> Boolean) {
        val end = SystemClock.uptimeMillis() + 12_000; var done = false; var seen = ""
        while (!done && SystemClock.uptimeMillis() < end) { run.onActivity { done = ok(it); if (!done) seen = it.words().toString() }; if (!done) SystemClock.sleep(40) }
        assertTrue("Timed out waiting for $what. Visible: ${seen.take(500)}", done)
    }
    private fun ink(page: Int) = Stroke(id = "i$page", page = page, samples = listOf(Sample(100f, 100f), Sample(300f, 160f, 40)))

    @Test fun anEmptyLibraryIsWelcomedAndNothingIsInvented() = desk { run ->
        run.onActivity { it.home() }
        until(run, "the welcome") { "A quiet place to think" in it.words() }
        run.onActivity { a -> assertTrue(a.words().none { w -> w.startsWith("Continue") || "to review" in w || "open task" in w || w == "Recent pages" }) }
    }

    @Test fun homeLeadsBackToThePageWithTheWorkOnIt() = desk { run ->
        run.onActivity { a ->
            a.prefs.edit { remove("ai.recall") }
            a.store.save(Doc(id = "plan", title = "Plan", kind = Kind.DRAFT, project = "Garden", text = "- [ ] one\n- [x] two\n- [ ] three"))
            a.store.save(Doc(id = "deck", title = "Deck", kind = Kind.DRAFT, project = "Garden", tags = listOf(CARDS), text = "Q: a\nA: b"))
            a.store.save(Doc(id = "gone", title = "Thrown away", kind = Kind.DRAFT, text = "x", deleted = true))
            SystemClock.sleep(5); a.store.save(Doc(id = "big", title = "Attention", project = "Science", pages = 9, strokes = listOf(ink(6))))
            assertEquals("The page that has the writing", 6, a.faceOf(a.store.get("big")!!))
            a.home()
        }
        until(run, "everything") { a -> a.words().containsAll(listOf("Continue", "Attention", "Plan", "Deck", "Recent", "Projects")) }
        run.onActivity { a ->
            val w = a.words()
            assertTrue(w.any { it.startsWith("1 card to review") } && w.any { it.startsWith("2 open tasks") }); assertFalse("Thrown away" in w)
            assertTrue(a.shown().any { it.contentDescription == "Project Garden, 2 documents" })
            for (v in a.shown()) if (v.isClickable) assertTrue("${v.contentDescription ?: (v as? TextView)?.text}", v.height >= a.dp(44) && v.isFocusable && !(v.contentDescription ?: (v as? TextView)?.text).isNullOrBlank())
            a.named("Continue Attention").performClick()
        }
        until(run, "the note, with Home out of the way") { it.doc.id == "big" && it.page == 6 && it.librarySheet?.isShowing != true }
    }

    @Test fun booksOpenTheirProjectAndNewThingsStartAtOnce() = desk { run ->
        run.onActivity { a -> a.store.save(Doc(id = "g", title = "In the garden", kind = Kind.DRAFT, project = "Garden", text = "x")); a.store.save(Doc(id = "s", title = "In science", kind = Kind.DRAFT, project = "Science", text = "y")); a.home() }
        until(run, "the book") { a -> a.shown().any { it.contentDescription == "Project Garden, 1 document" } }
        run.onActivity { it.named("Project Garden").performClick() }
        until(run, "only that project") { a -> "In the garden" in a.words() && "In science" !in a.words() && "1 document" in a.words() }
        run.onActivity { a -> a.librarySheet!!.dismiss(); a.home() }
        until(run, "home again") { a -> a.words().any { it == "Draft" } }
        run.onActivity { it.named("Draft").performClick() }
        until(run, "a new draft") { it.doc.kind == Kind.DRAFT && it.doc.text.isEmpty() && it.librarySheet?.isShowing != true }
    }
}
