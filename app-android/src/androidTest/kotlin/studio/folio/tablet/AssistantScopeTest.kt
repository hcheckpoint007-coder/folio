package studio.folio.tablet

import android.app.UiAutomation
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.uid
import org.junit.Assert.*
import org.junit.Test

class AssistantScopeTest {
    @Test fun offlineEditOnlyReplacesReviewedSelectionAndUndoes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val intent = Intent(context, DeskFixtureActivity::class.java)
            .putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        fun find(label: String): Node {
            repeat(160) {
                val root = automation.rootInActiveWindow
                if (root?.packageName == context.packageName) {
                    val match = root.findAccessibilityNodeInfosByText(label).firstOrNull { it.text?.toString() == label || it.contentDescription?.toString() == label }
                    if (match != null) return match
                }
                SystemClock.sleep(50)
            }
            throw AssertionError("Missing $label")
        }
        fun tap(label: String) = assertTrue(find(label).performAction(Node.ACTION_CLICK))
        ActivityScenario.launch<DeskFixtureActivity>(intent).use { scenario ->
            val fragment = "in order to learn"
            val full = "Before $fragment. After"
            find("Research")
            scenario.onActivity { a ->
                a.toggleText()
                a.editor!!.setText(full)
                a.editor!!.setSelection(7, 7 + fragment.length)
                a.askText()
            }
            find(fragment)
            tap("Choose a prompt")
            tap("Tighten prose")
            tap("Ask")
            find("to learn")
            tap("Review edit")
            scenario.onActivity { assertEquals(full, it.doc.text) }
            tap("Replace")
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertEquals("Before to learn. After", it.doc.text)
                it.undo()
                assertEquals(full, it.doc.text)
            }
        }
    }
}
