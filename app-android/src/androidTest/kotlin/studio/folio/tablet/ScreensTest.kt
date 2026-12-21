package studio.folio.tablet

import android.view.KeyEvent
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import folio.research.*
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Every main screen on a library that looks as if it had been used for years, always in the same order and under the same
 * names, so that two versions can be laid side by side. Everything in it is invented. Run with -e gallery <any>; -e look dark for night.
 */
internal class ScreensTest : WindowWalk() {
    private val args = InstrumentationRegistry.getArguments()

    private fun years(store: Store) {
        store.study(); store.school(); store.report()
        val shelf = mapOf(
            "Cognitive Science" to listOf("Attention and load" to "What limits us is not storage but attention", "Sleep and memory" to "Two nights, one word list", "Reading Baddeley again" to "The loop is for sounds", "Interview notes" to "She remembers the tune, not the words"),
            "Materials" to listOf("Annealing, week 3" to "480 C for two hours, slow cool", "Grain size by hand" to "Count crossings, not grains", "Questions for the lab" to "Why does the edge oxidise first?"),
            "తెలుగు వ్యాకరణం" to listOf("సంధులు" to "sandhi rules, with examples", "Verb endings" to "past, future and habitual"),
            "House" to listOf("Garden plan" to "Beans on the north fence", "Roof estimate" to "Three quotes by Friday"),
            "Teaching" to listOf("Lecture 4: errors that help" to "Start with the wrong answer", "Seminar list" to "Read before Tuesday", "Marking scheme" to "One idea, one mark"),
            "Reading journal" to listOf("On walking" to "Slow is a way of looking", "The map and the place" to "Scale 1 to 1 is useless", "Letters, winter" to "He never posted them"))
        for ((project, notes) in shelf) for ((i, n) in notes.withIndex()) {
            val (title, line) = n; val ink = Hand.write(line.take(44), 70f, 130f, 1.5f, "y$i-${title.hashCode()}") + Hand.write("see also p. ${12 + i * 7}", 78f, 200f, 1.15f, "z$i-${title.hashCode()}", 900) + Hand.write("but why", 300f, 330f, 1.2f, "w$i-${title.hashCode()}", 1800)
            store.save(Doc(title = title, project = project, notebook = if (i % 2 == 0) "Notes" else "Working", pages = 1 + i * 3, strokes = ink, tags = if (i == 0) listOf("review") else emptyList()))
        }
        store.save(Doc(title = "Why forgetting is useful", project = "Cognitive Science", notebook = "Writing", kind = Kind.DRAFT, text = "# Why forgetting is useful\n\nMost of what we learn is gone by the end of the week. That sounds like a fault, and for a long time it was studied as one.\n\n## A different question\n\nSuppose forgetting is what makes the rest findable. A library that kept every draft of every letter would be complete, and nobody could use it.\n\n> The question is not how much we keep, but what we can still reach.\n\n- [x] Read the two recall papers\n- [ ] Compare with the sleep notes\n- [ ] Ask what “useful” means here\n"))
    }

    @Test fun everyScreen() {
        assumeTrue("photographs only", args.getString("gallery") != null)
        val missed = mutableListOf<String>()
        walk {
            var ready = false
            on { settings.night = args.getString("look") == "dark"; render(); work({ years(store); store.get("study-notes")!! }) { open(it); ready = true } }
            until("the library") { ready && doc.id == "study-notes" && sheet.isLaidOut }
            fun back() { ins.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); ins.waitForIdleSync() }
            /** One screen: opened, photographed, left again. A screen that cannot be reached is named at the end and does not hide the others. */
            fun screen(name: String, leave: Boolean = true, open: () -> Unit) { try { open(); snap(name) } catch (e: Throwable) { missed += "$name: ${e.message?.take(160)}" }; if (leave) back() }
            fun goto(id: String) { var there = false; on { work({ store.get(id)!! }) { open(it); there = true } }; until(id) { there && doc.id == id } }
            screen("s01-writing", false) {}
            screen("s03-selected", false) { lasso(boxOf("study-gap")) }
            screen("s04-ask") { on { askSelection(doc.strokes.filter { it.id.startsWith("study-gap") }) } }
            on { clearSelection(); chooseMode(Mode.WRITE) }
            screen("s02-pen") { on { shelf!!.findViewWithTag<View>("favorite0").performClick() } }
            screen("s05-more") { on { more() } }
            screen("s06-create") { on { creationPalette(creationAnchor ?: overflowAnchor!!) } }
            screen("s07-tools") { on { toolMenu() } }
            screen("s08-history") { on { history() } }
            screen("s09-settings") { on { folioSettings() } }
            screen("s10-library") { on { library() } }
            screen("s11-search") { on { library("memory") } }
            screen("s12-nothing-found") { on { library("impossiblematchZZZ") } }
            screen("s13-ai") { on { askAi() } }
            screen("s14-details") { on { metadata() } }
            screen("s15-evidence", false) { on { openEvidence("study-cited") }; until("the evidence") { evidence != null } }
            on { evidence?.close() }
            goto("school-notes"); on { openEvidence("school-cited") }; screen("s16-passage", false) {}; on { evidence?.close() }
            goto("study-paper-a"); screen("s17-paper", false) {}
            screen("s18-project") { on { projectAssistant() } }
            goto("study-draft"); screen("s19-draft", false) {}
            screen("s20-cite") { on { citePicker() } }
            on { work({ store.list().first { it.title == "Why forgetting is useful" } }) { open(it) } }; until("the essay") { doc.title == "Why forgetting is useful" }
            screen("s21-essay", false) {}
            screen("s22-insert") { on { insert() } }
            screen("s23-inbox") { on { captureInbox() } }
            screen("s24-review") { on { reviewQueuePanel() } }
            screen("s26-research") { on { research("Does retrieval practice help recall?") }; android.os.SystemClock.sleep(700) }
            screen("s25-home", false) { on { home() } }
        }
        assertTrue("not photographed: " + missed.joinToString("\n"), missed.isEmpty())
    }
}
