package studio.folio.tablet

import android.app.UiAutomation
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Test

/** Milestone C on the synthetic sample workspace in a disposable profile. No network, no provider. */
class CitationFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val support = "[Folio 2026, p. 1](folio://excerpt/sample-support)"

    private fun launch(): ActivityScenario<DeskFixtureActivity> {
        val intent = Intent(context, DeskFixtureActivity::class.java).putExtra("fixture", uid())
            .putExtra("sample", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val scenario = ActivityScenario.launch<DeskFixtureActivity>(intent)
        // The sample workspace opens its notes first; open its draft as a writer would.
        waitFor(scenario) { it.pageReady && it.doc.id.startsWith("sample") }
        scenario.onActivity { a -> if (a.doc.id != "sample-draft") a.open(a.store.get("sample-draft")!!) }
        waitFor(scenario) { it.doc.id == "sample-draft" && it.editor != null }
        return scenario
    }

    private fun waitFor(scenario: ActivityScenario<DeskFixtureActivity>, condition: (DeskFixtureActivity) -> Boolean) {
        repeat(200) {
            instrumentation.waitForIdleSync()
            var ok = false
            scenario.onActivity { ok = condition(it) }
            if (ok) return
            SystemClock.sleep(50)
        }
        throw AssertionError("Condition not reached")
    }

    private fun nodes(text: String): List<Node> {
        val root = automation.rootInActiveWindow ?: return emptyList()
        if (root.packageName != context.packageName) return emptyList()
        return root.findAccessibilityNodeInfosByText(text)
    }

    private fun find(text: String, exact: Boolean = true, clickable: Boolean = !exact): Node {
        repeat(160) {
            nodes(text).firstOrNull { n ->
                val shown = (n.text ?: n.contentDescription)?.toString().orEmpty()
                (if (exact) shown == text else shown.contains(text, true)) && (!clickable || n.isClickable)
            }?.let { return it }
            SystemClock.sleep(50)
        }
        throw AssertionError("Missing $text")
    }

    private fun tap(text: String, exact: Boolean = true) = assertTrue(find(text, exact).performAction(Node.ACTION_CLICK))

    private fun count(text: String, part: String) = text.windowed(part.length).count { it == part }

    @Test fun pickerInsertsOnceAtTheCaretWithoutRebuildingTheEditorAndUndoes() {
        launch().use { scenario ->
            lateinit var before: String
            lateinit var editor: android.widget.EditText
            var caret = 0
            scenario.onActivity { a ->
                before = a.doc.text
                editor = a.editor!!
                caret = before.indexOf("## Counting")
                editor.setSelection(caret)
                a.insert()
            }
            val row = find("Insert Citation only", exact = false)
            assertTrue(row.performAction(Node.ACTION_CLICK))
            // A second tap on the same row must not insert again.
            row.performAction(Node.ACTION_CLICK)
            instrumentation.waitForIdleSync()
            scenario.onActivity { a ->
                assertSame(editor, a.editor)
                val fitted = folio.research.fitInsertion(before.substring(0, caret), before.substring(caret), support)
                assertEquals(before.replaceRange(caret, caret, fitted), a.doc.text)
                assertEquals(count(before, support) + 1, count(a.doc.text, support))
                assertEquals(caret + fitted.length, a.editor!!.selectionStart)
                assertEquals("sample-support", a.prefs.getString("cite.recent", "")!!.lineSequence().first())
                a.undo()
                assertEquals(before, a.doc.text)
            }
        }
    }

    @Test fun selectionIsReplacedOnlyWhenChosen() {
        launch().use { scenario ->
            val question = "What changed during the watch?"
            lateinit var before: String
            scenario.onActivity { a ->
                before = a.doc.text
                val at = before.indexOf(question)
                a.editor!!.setSelection(at, at + question.length)
                a.insert()
            }
            tap("Replace the selected text")
            tap("Insert Citation only", exact = false)
            instrumentation.waitForIdleSync()
            scenario.onActivity { a -> assertEquals(before.replace(question, support), a.doc.text) }
        }
    }

    @Test fun changedDraftCancelsTheInsertion() {
        launch().use { scenario ->
            lateinit var changed: String
            scenario.onActivity { a ->
                a.editor!!.setSelection(0)
                a.insert()
            }
            val row = find("Insert Citation only", exact = false)
            scenario.onActivity { a ->
                a.editor!!.text.append("\nTyped meanwhile.")
                changed = a.doc.text
            }
            assertTrue(row.performAction(Node.ACTION_CLICK))
            instrumentation.waitForIdleSync()
            scenario.onActivity { a -> assertEquals(changed, a.doc.text) }
        }
    }

    @Test fun privateSourcesStayOutOfASharedDraft() {
        launch().use { scenario ->
            val secret = "Unpublished private count of fourteen visits."
            scenario.onActivity { a ->
                val paper = a.store.get("sample-paper")!!
                a.store.save(Doc(title = "Private lab notebook", kind = Kind.PDF, project = paper.project, localOnly = true,
                    pdfHash = paper.pdfHash, pages = paper.pages, excerpts = listOf(paper.excerpts.first().copy(
                        id = "private-passage", quote = secret))))
                a.insert()
            }
            find("private items hidden", exact = false, clickable = false)
            assertTrue(nodes(secret).isEmpty())
            assertTrue(nodes("Private lab notebook").isEmpty())
        }
    }

    @Test fun referencePaneInsertionKeepsThePaneAndCaret() {
        launch().use { scenario ->
            var pane: InkPage? = null
            var caret = 0
            lateinit var before: String
            scenario.onActivity { a ->
                val paper = a.store.get("sample-paper")!!
                a.open(a.doc, withPaper = paper, at = 1)
            }
            waitFor(scenario) { it.editor != null }
            scenario.onActivity { a ->
                pane = a.referencePane
                before = a.doc.text
                caret = before.indexOf("The pause")
                a.editor!!.setSelection(caret)
                val paper = a.store.get("sample-paper")!!
                a.passageDetails(paper, paper.excerpts.first { it.id == "sample-support" })
            }
            tap("Insert citation only")
            instrumentation.waitForIdleSync()
            scenario.onActivity { a ->
                val fitted = folio.research.fitInsertion(before.substring(0, caret), before.substring(caret), support)
                assertEquals(before.replaceRange(caret, caret, fitted), a.doc.text)
                // No rebuild: the same reference pane keeps its page and zoom.
                assertSame(pane, a.referencePane)
                assertEquals(1, a.splitNumber)
            }
        }
    }

    @Test fun citedPassageOpensAndBackReturnsToTheWritingPoint() {
        launch().use { scenario ->
            var caret = 0
            var wide = false
            scenario.onActivity { a ->
                wide = a.resources.configuration.screenWidthDp >= 650
                caret = a.doc.text.indexOf("No bird landed")
                a.editor!!.setSelection(caret, caret + 4)
                a.follow("folio://excerpt/sample-counter")
            }
            waitFor(scenario) { if (wide) it.split?.id == "sample-paper" else it.doc.id == "sample-paper" }
            if (wide) scenario.onActivity { a ->
                assertEquals("sample-draft", a.doc.id)
                assertEquals(1, a.splitNumber)
                assertEquals(caret, a.editor!!.selectionStart)
            }
            scenario.onActivity { it.leaveSurface() }
            waitFor(scenario) { it.doc.id == "sample-draft" && it.split == null && it.editor != null }
            scenario.onActivity { a ->
                assertEquals(caret, a.editor!!.selectionStart)
                assertEquals(caret + 4, a.editor!!.selectionEnd)
            }
        }
    }

    @Test fun sourceReviewKeepsChecksSeparateWithoutAProvider() {
        launch().use { scenario ->
            scenario.onActivity { it.sourceReview() }
            find("Needs attention")
            find("Support · for you to judge")
            find("Link · Anchor valid")
            assertTrue(nodes("Supported").none { Regex("(?i)(^|[^n])supported").containsMatchIn(it.text?.toString().orEmpty()) })
        }
    }

    @Test fun portablePreviewListsReferencesAndLeavesTheDraftUnchanged() {
        launch().use { scenario ->
            lateinit var before: String
            scenario.onActivity { a ->
                before = a.doc.text
                a.portableExport(a.doc)
            }
            find("1 numbered reference from cited sources")
            find("Export")
            scenario.onActivity { a -> assertEquals(before, a.doc.text) }
        }
    }

    @Test fun offlineComparisonNamesWhatWouldLeaveAndLabelsEachParagraph() {
        launch().use { scenario ->
            scenario.onActivity { it.projectAssistant() }
            tap("Find and compare passages")
            tap("Find")
            tap(" · 1 · Support", exact = false)
            tap("Review")
            find("Leaves this tablet only if you choose a provider on your Mac:")
            find("p. 1 · Support", exact = false, clickable = false)
            tap("Ask")
            // The offline provider is labelled as an example, never as a live answer.
            find("Offline example · generated")
            find("Sources to review · [sample-support]", exact = false, clickable = false)
            assertTrue(nodes("Supported").none { Regex("(?i)(^|[^n])supported").containsMatchIn(it.text?.toString().orEmpty()) })
        }
    }
}
