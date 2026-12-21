package studio.folio.tablet

import android.content.Intent
import android.graphics.Color
import android.graphics.RectF
import android.os.SystemClock
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import androidx.core.view.ViewCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.Doc
import folio.Sample
import folio.Stroke
import folio.uid
import org.junit.Assert.*
import org.junit.Test

class AccessibilityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val launch = Intent(context, DeskFixtureActivity::class.java)
        .putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun ActivityScenario<DeskFixtureActivity>.ready() {
        repeat(300) {
            var ready = false
            onActivity { a ->
                ready = a.status?.contentDescription?.startsWith("Saved") == true && a.panel.height > 0
            }
            if (ready) return
            SystemClock.sleep(25)
        }
        fail("Fixture startup or save timed out")
    }

    private fun View.nodes(): Sequence<View> = sequence {
        yield(this@nodes)
        if (this@nodes is ViewGroup && this@nodes !is InkPage) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).nodes())
        }
    }

    private fun InkPage.invokeAction(command: PageAction) {
        val action = createAccessibilityNodeInfo().actionList.single { it.id == command.action }
        assertEquals(command.caption, action.label)
        assertTrue(performAccessibilityAction(action.id, null))
    }

    private fun key(code: Int, ctrl: Boolean = false) =
        KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, code, 0, if (ctrl) KeyEvent.META_CTRL_ON else 0)

    @Test fun pageCommandsRespectBoundsSelectionAndReadOnly() {
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { a ->
                val page = a.page
                val mark = Stroke(samples = listOf(Sample(384f, 100f)), transcript = "6 / 4", link = "folio://doc/test")
                val outside = mark.copy(id = uid(), dx = 20000f, link = null)
                val doc = Doc(title = "Observations", pages = 2, strokes = listOf(mark, outside))
                page.show(doc, 0)
                page.resetView()
                var links = listOf<Stroke>()
                var selected = listOf<Stroke>()
                var requested = -1
                page.onLinks = { links = it }
                page.onSelection = { selected = it }
                page.onPage = { requested = it }
                assertTrue(page.createAccessibilityNodeInfo().contentDescription.contains("6 / 4"))
                assertFalse(page.performAccessibilityAction(R.id.page_prev_page, null))
                page.invokeAction(PageAction.LINKS)
                assertEquals(listOf(mark), links)
                page.invokeAction(PageAction.SELECT)
                assertEquals(listOf(mark), selected)
                assertTrue(ViewCompat.getStateDescription(page).toString().contains("selected"))
                page.readOnly = true
                assertFalse(page.performAccessibilityAction(R.id.page_select_ink, null))
                page.invokeAction(PageAction.NEXT)
                assertEquals(1, requested)
                page.show(doc, 1)
                assertFalse(page.performAccessibilityAction(R.id.page_next_page, null))
                assertFalse(page.performAccessibilityAction(R.id.page_open_links, null))
                page.invokeAction(PageAction.PREVIOUS)
                assertEquals(0, requested)
            }
        }
    }

    @Test fun keyboardAndAccessibilityShareViewport() {
        ActivityScenario.launch<DeskFixtureActivity>(launch).use { scenario ->
            scenario.ready()
            scenario.onActivity { a ->
                val page = a.sheet
                val box = page.visibleBox()
                page.invokeAction(PageAction.ZOOM_IN)
                assertEquals(125, page.zoomPercent)
                assertEquals(box.centerX(), page.visibleBox().centerX(), .1f)
                val left = page.visibleBox().left
                assertTrue(a.dispatchKeyEvent(key(KeyEvent.KEYCODE_DPAD_RIGHT, true)))
                assertTrue(page.visibleBox().left > left)
                assertTrue(a.dispatchKeyEvent(key(KeyEvent.KEYCODE_0, true)))
                assertEquals(100, page.zoomPercent)
                assertEquals(box.left, page.visibleBox().left, .1f)
                assertTrue(a.dispatchKeyEvent(key(KeyEvent.KEYCODE_T, true)))
                assertNotNull(a.editor)
                assertTrue(a.editor!!.createAccessibilityNodeInfo().isEditable)
            }
        }
    }

    @Test fun actionableControlsHaveNamesRolesStatesAndRoomToScale() {
        ActivityScenario.launch<DeskFixtureActivity>(launch).use { scenario ->
            scenario.ready()
            scenario.onActivity { a ->
                val controls = a.desk.nodes().filter { it.isClickable && it !is InkPage }.toList()
                // A narrow window keeps the rest of the tools behind its menu.
                val narrow = a.resources.configuration.screenWidthDp < 600
                assertTrue("Only ${controls.size} controls: ${controls.map { it.contentDescription ?: (it as? android.widget.TextView)?.text }}",
                    controls.size >= if (narrow) 5 else 12)
                assertTrue(controls.any { it.isSelected })
                assertFalse(a.undoButton!!.isEnabled)
                for (view in controls) {
                    val info = view.createAccessibilityNodeInfo()
                    val name = info.contentDescription ?: info.text
                    assertFalse("Missing control name on $view", name.isNullOrBlank())
                    assertEquals("$name role", Button::class.java.name, info.className.toString())
                    assertEquals("$name selected", view.isSelected, info.isSelected)
                    assertEquals("$name enabled", view.isEnabled, info.isEnabled)
                    if (view.isEnabled) assertTrue("$name keyboard access", view.isFocusable)
                    assertTrue("$name height", view.height >= a.dp(48))
                }
                val favorite = a.shelf!!.findViewWithTag<View>("favorite0")
                assertEquals("Edit favorite", favorite.createAccessibilityNodeInfo().actionList
                    .single { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK }.label)
                val title = requireNotNull(a.titleView)
                title.setTextSize(TypedValue.COMPLEX_UNIT_PX, title.textSize * 2)
                a.bar.measure(View.MeasureSpec.makeMeasureSpec(a.bar.width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                assertTrue("Title clipped at 200%: ${title.measuredHeight} of ${title.lineHeight}", title.layout != null && title.layout.height <= title.measuredHeight)
            }
        }
    }

    @Test fun textAndFocusContrastInBothPalettes() {
        for (night in listOf(false, true)) {
            val colors = Colors(night)
            for (background in listOf(colors.paper, colors.desk, colors.selected)) {
                for (text in listOf(colors.ink, colors.soft, colors.accent, colors.warn)) {
                    val a = Color.luminance(text)
                    val b = Color.luminance(background)
                    val ratio = (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
                    assertTrue("Night=$night text=$text background=$background contrast=$ratio", ratio >= 4.5f)
                }
            }
        }
    }

    @Test fun longDraftPreservesIntermediateSnapshotAndReopens() {
        val text = "study ".repeat(50_000)
        ActivityScenario.launch<DeskFixtureActivity>(launch).use { scenario ->
            scenario.ready()
            scenario.onActivity { a ->
                a.toggleText()
                val editor = requireNotNull(a.editor)
                editor.setText(text)
                editor.append("one")
                val snapshot = a.doc
                editor.append(" two")
                editor.append("\nతెలుగు")
                a.flush()
                assertEquals(text + "one", snapshot.text)
                assertEquals(50_003, wordCount(a.doc.text))
            }
            scenario.ready()
        }
        ActivityScenario.launch<DeskFixtureActivity>(launch).use { scenario ->
            scenario.ready()
            scenario.onActivity { a -> assertEquals(text + "one two\nతెలుగు", a.editor!!.text.toString()) }
        }
    }

    @Test fun densePageReusesDrawListWithoutExpandingHitTests() {
        val grid = InkIndex()
        repeat(10_000) { i ->
            grid.add(Stroke(id = "s$i", order = i.toLong(),
                samples = listOf(Sample((i % 100) * 10f, (i / 100) * 10f))))
        }
        val box = RectF(0f, 0f, 720f, 720f)
        val drawn = grid.visible(grid.drawingArea(box))
        box.offset(12f, 30f)
        assertSame(drawn, grid.visible(grid.drawingArea(box)))
        val extra = Stroke(order = 10000L, samples = listOf(Sample(60f, 60f)))
        grid.add(extra)
        assertSame(extra, drawn.last())
        val hits = grid.visible(RectF(58f, 58f, 62f, 62f))
        assertEquals(2, hits.size)
        box.offset(1000f, 1000f)
        assertFalse(extra in grid.visible(grid.drawingArea(box)))
    }
}
