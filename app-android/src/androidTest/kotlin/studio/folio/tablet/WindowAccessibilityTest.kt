package studio.folio.tablet

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.widget.Button
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.uid
import org.junit.Assert.*
import org.junit.Test

/**
 * Exercise the system accessibility bridge rather than calling the corresponding
 * View methods. All actions are scoped to a fresh, isolated Folio fixture. Do not
 * change global accessibility settings, font scale, orientation or IME.
 */
class WindowAccessibilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val service by lazy {
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    }

    private fun fixture(run: (Int) -> Unit) {
        val launch = Intent(context, DeskFixtureActivity::class.java)
            .putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<DeskFixtureActivity>(launch).use {
            val main = find("writing page") { it.has(R.id.page_zoom_in) }
            run(main.windowId)
        }
    }

    private fun Node.has(action: Int) = actionList.any { it.id == action }
    private val Node.name get() = (contentDescription ?: text)?.toString().orEmpty()
    private val Node.state get() = AccessibilityNodeInfoCompat.wrap(this).stateDescription?.toString().orEmpty()

    private fun Node.walk(): Sequence<Node> = sequence {
        yield(this@walk)
        for (i in 0 until childCount) getChild(i)?.let { yieldAll(it.walk()) }
    }

    // Always reacquire after a dialog transition, configuration change, scroll
    // or action. No dumps of other windows or editable content enter the logs.
    private fun find(description: String, match: (Node) -> Boolean): Node {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < deadline) {
            val root = service.rootInActiveWindow
            if (root != null && root.packageName?.toString() == context.packageName) {
                val node = root.walk().firstOrNull(match)
                if (node != null) {
                    if (node.isVisibleToUser) return node
                    node.performAction(Node.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
                }
            }
            SystemClock.sleep(60)
        }
        throw AssertionError("Missing visible accessibility node: $description")
    }

    private fun button(name: String) = find("button $name") {
        it.className?.toString() == Button::class.java.name && it.name.equals(name, ignoreCase = true)
    }

    private fun field(hint: String) = find("editable with hint $hint") {
        it.isEditable && it.hintText?.toString() == hint
    }

    private fun Node.act(action: Int = Node.ACTION_CLICK, bundle: Bundle? = null) {
        assertTrue("Control is enabled", isEnabled)
        assertTrue("Action $action is exposed", has(action))
        val before = SystemClock.uptimeMillis()
        if (!performAction(action, bundle)) {
            val took = SystemClock.uptimeMillis() - before; val there = refresh(); val bounds = Rect().also { getBoundsInScreen(it) }
            SystemClock.sleep(400); val again = refresh() && performAction(action, bundle)
            throw AssertionError("$name refused action $action after $took ms; still there=$there visible=$isVisibleToUser enabled=$isEnabled clickable=$isClickable at $bounds; a second time, 400 ms later, accepted=$again")
        }
    }

    private fun Node.enter(value: String) {
        act(Node.ACTION_SET_TEXT, Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) })
    }

    private fun dialog(title: String, parent: Int): Int {
        val pane = find("dialog title $title") { it.paneTitle?.toString() == title }
        assertNotEquals("Dialog needs its own window", parent, pane.windowId)
        return pane.windowId
    }

    @Test fun pageActionsChangeZoomAndReturnFromSeparateWindow() = fixture { main ->
        val page = find("page with zoom commands") { it.has(R.id.page_zoom_in) }
        assertTrue(page.actionList.any { it.id == R.id.page_zoom_in && it.label.toString() == "Zoom in" })
        page.act(R.id.page_zoom_in)
        val zoomed = find("zoom state") { it.has(R.id.page_zoom_in) && "125%" in it.state }
        zoomed.act()
        val popup = dialog("Page actions", main)
        val reset = button("Reset zoom")
        assertEquals(popup, reset.windowId)
        reset.act()
        val restored = find("reset page") { it.has(R.id.page_zoom_in) && "100%" in it.state }
        assertEquals(main, restored.windowId)
    }

    @Test fun editLabeledTitleAndObserveSaveAndUndo() = fixture { main ->
        button("Document details. Quick note").act()
        val popup = dialog("Document details", main)
        val title = field("Title")
        assertEquals(popup, title.windowId)
        assertEquals("Quick note", title.text.toString())
        @Suppress("DEPRECATION")
        val labels = if (android.os.Build.VERSION.SDK_INT >= 36) title.labeledByList else listOfNotNull(title.labeledBy)
        assertTrue("Title field has a persistent label", labels.any { it.text?.toString() == "Title" })
        title.enter("Field journal")
        find("new editable value") { it.isEditable && it.text?.toString() == "Field journal" }
        button("Save").act()
        assertEquals(main, button("Document details. Field journal").windowId)
        find("save state") { it.name == "Document details. Field journal" && it.state.startsWith("Saved") }
        button("Undo").act()
        assertEquals(main, button("Document details. Quick note").windowId)
    }

    @Test fun searchExposesResultNamesSelectionAndLiveFeedback() = fixture { main ->
        button("Library and search").act()
        button("Everything").act()
        val popup = dialog("Library", main)
        val result = find("named result") { it.name.startsWith("Quick note.") && "Inbox" in it.name && it.isClickable }
        assertEquals(popup, result.windowId)
        assertTrue(result.isSelected)
        assertTrue(result.isScreenReaderFocusable)
        field("Search notes, passages and ink").enter("nonexistentfixture")
        val status = find("search response") { it.name.startsWith("No matches") }
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, status.liveRegion)
        assertTrue(status.isHeading)
        field("Search notes, passages and ink").enter("Quick")
        find("single search result") { it.name == "1 result" }
        find("open matching document") { it.isClickable && it.name.startsWith("Quick note.") }.act()
        assertEquals(main, button("Library and search").windowId)
    }

    @Test fun pageNumberErrorStaysEditableAndCanBeCorrected() = fixture { main ->
        button("Settings and more actions").act()
        button("Page 1 of 1. Choose page").act()
        val popup = dialog("1 page", main)
        assertTrue(button("Page 1").isSelected)
        field("Go to page").enter("9")
        button("Go").act()
        val invalid = find("page range error") { it.isEditable && !it.error.isNullOrBlank() }
        assertTrue(invalid.isContentInvalid)
        assertEquals(popup, invalid.windowId)
        invalid.enter("1")
        button("Go").act()
        assertEquals(main, button("Settings and more actions").windowId)
    }

    @Test fun favoriteLongPressExposesColorAndWidth() = fixture { main ->
        val favorite = find("first favorite") { it.name.startsWith("Favorite 1.") && it.isSelected }
        assertTrue(favorite.actionList.any { it.id == Node.ACTION_LONG_CLICK && it.label.toString() == "Edit favorite" })
        favorite.act(Node.ACTION_LONG_CLICK)
        dialog("Favorite 1", main)
        assertTrue(button("Ink").isSelected)
        val pine = button("Pine")
        pine.act()
        find("selected color") { it.name == "Pine" && it.isSelected }
        assertTrue("Switching colors keeps the focused node", pine.refresh() && pine.isSelected)
        val slider = find("pen width slider") { it.name == "Pen width" && it.rangeInfo != null }
        slider.act(Node.AccessibilityAction.ACTION_SET_PROGRESS.id, Bundle().apply {
            putFloat(Node.ACTION_ARGUMENT_PROGRESS_VALUE, 25f)
        })
        find("width with units") { it.name == "Pen width" && it.rangeInfo?.current == 25f && "pt" in it.state }
        button("Use pen").act()
        val updated = find("updated favorite") { it.name.startsWith("Favorite 1.") && "Pine" in it.name }
        assertEquals(main, updated.windowId)
    }

    @Test fun displayBoundsAndEditableTextSurviveReadingMode() = fixture { main ->
        val display = Rect().also { service.rootInActiveWindow.getBoundsInScreen(it) }
        for (name in listOf("Library and search", "Settings and more actions", "Ask Folio", "Write", "Research", "Explore")) {
            val target = button(name)
            val bounds = Rect().also { target.getBoundsInScreen(it) }
            assertTrue("$name inside display", display.contains(bounds))
            assertTrue("$name has a usable target", bounds.width() >= context.dp(44) && bounds.height() >= context.dp(44))
        }
        button("Settings and more actions").act()
        // The shelf has a tool of the same name, and its window stays the active one for a moment.
        find("“Write text” in the menu") { it.windowId != main && it.className?.toString() == Button::class.java.name && it.name == "Write text" }.act()
        val source = field("Start writing…")
        source.enter("Field study")
        find("updated text") { it.isEditable && it.text?.toString() == "Field study" }
        button("Reading view").act()
        val preview = find("reading view") { it.name == "Reading view" && it.isSelected }
        assertEquals(main, preview.windowId)
        find("readable document") { !it.isEditable && it.text?.toString() == "Field study" }
        preview.act()
        val editor = field("Start writing…")
        assertEquals("Field study", editor.text.toString())
    }
}
