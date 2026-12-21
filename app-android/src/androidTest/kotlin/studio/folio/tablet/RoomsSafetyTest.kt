package studio.folio.tablet

import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import folio.Doc
import folio.Hand
import folio.Kind
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** What an independent reading of the workspaces found: where one ends up, what is kept, what stays private, and what a key may touch. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class RoomsSafetyTest : WindowWalk() {
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun Walk.rest() { until("rest") { !Motion.moving }; ins.waitForIdleSync() }
    private fun Walk.begin(d: Doc): Doc { on { work({ store.save(d).doc }) { open(it) } }; until(d.title) { doc.title == d.title && (textMode || pageReady && shelf != null) }; rest(); return on { doc } }
    private fun Walk.room() = on { all(rooms.stage(Room.RESEARCH)!!) }
    private fun Walk.word(start: String) = room().first { v -> (v as? TextView)?.text?.startsWith(start) == true && v.hasOnClickListeners() }
    private fun Walk.says(start: String) = on { all(rooms.stage(Room.RESEARCH)!!).any { (it as? TextView)?.text?.startsWith(start) == true } }
    private fun Walk.keep(q: String) { on { research(q) }; until("the passages") { rooms.at == Room.RESEARCH && rooms.inquiry.answer?.found?.isNotEmpty() == true }; rest(); val v = room().first { it.contentDescription?.startsWith("Keep passage 1") == true }; on { v.performClick() }; until("it is kept") { rooms.inquiry.kept.size == 1 } }

    /** Another note opened from Explore or Research is on the page at once, and the pen writes on it. */
    @Test fun aNoteOpenedElsewhereIsOnThePage() = walk {
        begin(Doc(title = "First", strokes = Hand.write("one", 60f, 150f, 3f, "a")))
        for (r in listOf(Room.EXPLORE, Room.RESEARCH)) { on { rooms.go(r) }; rest(); begin(Doc(title = "Second ${r.name}", strokes = Hand.write("two", 60f, 150f, 3f, "b")))
            on { assertEquals(Room.WRITE, rooms.at); assertTrue("The page takes no touch", (panel as Stage).open); assertEquals(View.VISIBLE, panel.visibility); assertEquals(1f, panel.alpha, .001f); assertEquals(0.0, header!!.ways.lensAt, .001); assertNotEquals(View.VISIBLE, rooms.stage(r)?.visibility ?: View.GONE) }
            val n = on { doc.strokes.size }; val p = on { Rect().also { b -> val q = IntArray(2); sheet.getLocationOnScreen(q); b.set(q[0], q[1], q[0] + sheet.width, q[1] + sheet.height) } }; contact(listOf((0..10).map { p.left + p.width() * .4f + it * 4 to p.top + p.height() * .5f })); until("the stroke") { doc.strokes.size == n + 1 } }
    }
    /** Another device changed the open note: one stays where one is, with what one was typing. */
    @Test fun aNewerCopyTakesNothingAway() = walk {
        begin(Doc(title = "Shared", project = "Garden", strokes = Hand.write("one", 60f, 150f, 3f, "a"))); on { rooms.go(Room.RESEARCH) }; rest(); val field = room().first { it is EditText && it.contentDescription == "Your question" } as EditText; on { field.requestFocus(); field.setText("half a quest"); field.setSelection(4) }
        on { val was = doc; work({ store.save(was.copy(title = "Shared, changed elsewhere", strokes = was.strokes + Hand.write("two", 60f, 260f, 3f, "c")), was) }) { refresh() } }; until("the newer copy") { doc.title == "Shared, changed elsewhere" }; rest()
        on { assertEquals(Room.RESEARCH, rooms.at); assertEquals("half a quest", (all(rooms.stage(Room.RESEARCH)!!).first { it is EditText && it.contentDescription == "Your question" } as EditText).text.toString()) }; until("the caret is where it was") { (currentFocus as? EditText)?.let { it.contentDescription == "Your question" && it.selectionEnd == 4 } == true }; on { assertFalse((panel as Stage).open); rooms.go(Room.WRITE) }; rest(); assertEquals("The newer ink is on the page", 2, on { doc.strokes.map { it.id.take(1) }.toSet().size })
    }
    /** Added to the open draft, it says so there and can be taken back there. */
    @Test fun whatIsAddedToTheDraftCanBeTakenBackWhereItWasAdded() = walk {
        on { work({ store.save(Doc(title = "Seeds", kind = Kind.DRAFT, project = "Garden", text = "Beans need nine days to sprout.")) }) {} }; val was = begin(Doc(title = "My draft", kind = Kind.DRAFT, project = "Garden", text = "It begins.")); keep("how many days do beans need"); val add = word("Add to"); on { add.performClick() }
        until("it says so") { rooms.at == Room.RESEARCH && all(rooms.stage(Room.RESEARCH)!!).any { (it as? TextView)?.text?.toString() == "Written down" } }; until("the draft has it") { "nine days" in doc.text }; val undo = word("Undo"); on { undo.performClick() }; until("it is as it was") { doc.text.trim() == was.text }; assertEquals(Room.RESEARCH, on { rooms.at })
    }
    /** Private words never go into something that syncs, whatever was changed since they were found. */
    @Test fun privateWordsStayPrivateAfterAChange() = walk {
        on { work({ store.save(Doc(title = "Diary", kind = Kind.DRAFT, project = "Garden", localOnly = true, text = "Beans need nine secret days.")) }) {} }; begin(Doc(title = "Was private", kind = Kind.DRAFT, project = "Garden", localOnly = true, text = "It begins.")); keep("how many days do beans need")
        on { edit(doc.copy(localOnly = false)) }; until("it is stored") { stored() }; val add = word("Add to"); on { add.performClick() }; SystemClock.sleep(900); until("it has answered") { !Motion.moving }; assertFalse("A private quotation is in a draft that syncs", on { "secret" in doc.text }); assertFalse(on { work({ store.list().filter { !it.localOnly } }) {}; store.list().any { !it.localOnly && "secret" in it.text } })
    }
    @Test fun whatIsMadeOfAPrivateNoteIsPrivate() = walk {
        on { work({ store.save(Doc(title = "Seeds", kind = Kind.DRAFT, project = "Garden", text = "Beans need nine days to sprout.")) }) {} }; begin(Doc(title = "Becomes private", kind = Kind.DRAFT, project = "Garden", text = "It begins.")); keep("how many days do beans need"); on { edit(doc.copy(localOnly = true)) }; until("it is stored") { stored() }
        val make = word("Make a note"); on { make.performClick() }; until("the note") { all(rooms.stage(Room.RESEARCH)!!).any { (it as? TextView)?.text?.toString() == "Written down" } }; assertTrue("The new note syncs", on { store.list() }.first { it.text.startsWith("# how many days") }.localOnly)
    }
    /** Keys that change the page do nothing to it while it is not to be seen. */
    @Test fun keysDoNotReachAPageThatIsNotThere() = walk {
        begin(Doc(title = "Keys", pages = 3)); on { edit(doc.copy(strokes = Hand.write("one", 60f, 150f, 3f, "a"))) }; until("it is stored") { stored() }; val was = on { doc }; val page = on { page }
        fun key(code: Int, meta: Int = 0) = on { val t = SystemClock.uptimeMillis(); for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) dispatchKeyEvent(KeyEvent(t, t, a, code, 0, meta)) }
        for (r in listOf(Room.EXPLORE, Room.RESEARCH)) { on { rooms.go(r) }; rest(); key(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON); key(KeyEvent.KEYCODE_PAGE_DOWN); key(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON); on { assertEquals("$r: the page was changed", was, doc); assertEquals(page, this.page); assertNull(selectionBar) } }
        on { rooms.go(Room.WRITE) }; rest(); key(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON); assertTrue("On the page it undoes", on { doc.strokes.isEmpty() })
    }
    /** A keyboard that goes away while a pen is down changes the size of nothing until the pen lifts, and the stroke is whole. */
    @Test fun theKeyboardLeavingWaitsForThePen() = walk {
        begin(Doc(title = "Keyboard")); fun bars(ime: Int) = on { androidx.core.view.ViewCompat.dispatchApplyWindowInsets(desk, androidx.core.view.WindowInsetsCompat.Builder().setInsets(androidx.core.view.WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.of(0, 0, 0, ime)).build()) }
        bars(420); until("the keyboard takes its room") { desk.paddingBottom == 420 }; ins.waitForIdleSync(); SystemClock.sleep(250); val p = on { IntArray(2).also { sheet.getLocationOnScreen(it) } }; val w = on { sheet.width }; val h = on { sheet.height }; val t = SystemClock.uptimeMillis()
        fun pen(a: Int, dx: Float) { val q = arrayOf(android.view.MotionEvent.PointerProperties().apply { id = 0; toolType = android.view.MotionEvent.TOOL_TYPE_STYLUS }); val c = arrayOf(android.view.MotionEvent.PointerCoords().apply { x = p[0] + w * .4f + dx; y = p[1] + h * .5f; pressure = .6f; size = 1f }); val e = android.view.MotionEvent.obtain(t, SystemClock.uptimeMillis(), a, 1, q, c, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_STYLUS, 0); assertTrue(ins.uiAutomation.injectInputEvent(e, true)); e.recycle() }
        pen(android.view.MotionEvent.ACTION_DOWN, 0f); try { for (i in 1..6) { pen(android.view.MotionEvent.ACTION_MOVE, i * 10f); SystemClock.sleep(8) }; bars(0); SystemClock.sleep(150); assertEquals("The page changed its size under the pen", 420, on { desk.paddingBottom }); for (i in 7..20) { pen(android.view.MotionEvent.ACTION_MOVE, i * 10f); SystemClock.sleep(8) } } finally { pen(android.view.MotionEvent.ACTION_UP, 200f) }
        until("the stroke") { doc.strokes.size == 1 }; on { val box = doc.strokes.extent(); assertTrue("The stroke was cut to ${box.width()}", box.width() * sheet.width / PAGE_WIDTH > 185f) }; until("the room comes back") { desk.paddingBottom == 0 }
    }
    /** Stroke after stroke, and the room changes the moment the pen lifts. The live ink layer once ended the app over this. */
    @Test fun everyStrokeSurvivesARoomThatChangesAtOnce() = walk {
        begin(Doc(title = "Room")); fun bars(ime: Int) = on { androidx.core.view.ViewCompat.dispatchApplyWindowInsets(desk, androidx.core.view.WindowInsetsCompat.Builder().setInsets(androidx.core.view.WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.of(0, 0, 0, ime)).build()) }
        val p = on { IntArray(2).also { sheet.getLocationOnScreen(it) } }; val w = on { sheet.width }; val h = on { sheet.height }
        for (n in 0 until 25) { contact(listOf((0..5).map { i -> p[0] + w * (.15f + .03f * (n % 20)) + i * 4 to p[1] + h * (.2f + .012f * n) + i * 2 })); bars(if (n % 2 == 0) 380 else 0); if (n % 5 == 4) SystemClock.sleep(260) }
        until("every stroke") { doc.strokes.size == 25 && sheet.unsettled == 0 }; until("the room") { desk.paddingBottom == 380 }; bars(0); until("the room is back") { desk.paddingBottom == 0 }
    }
    /** A note beside a paper: the divider is pulled the moment the pen lifts, and while another finger would still be writing. */
    @Test fun everyStrokeSurvivesADividerThatMoves() = walk {
        org.junit.Assume.assumeTrue(on { resources.configuration.screenWidthDp >= TWO_PANES }); on { work({ store.study(); store.get("study-notes")!! to store.get("study-paper-a")!! }) { (n, p) -> open(n, withPaper = p) } }; until("both") { split != null && pageReady && sheet.isLaidOut && shelf != null }; rest()
        val n = on { doc.strokes.size }; val divide = on { all(window.decorView).first { it.contentDescription == "Equalize panes" } }
        for (k in 0 until 16) { val p = IntArray(2); on { sheet.getLocationOnScreen(p) }; val w = on { sheet.width }; val h = on { sheet.height }; contact(listOf((0..5).map { i -> p[0] + w * .3f + i * 4 to p[1] + h * (.3f + .02f * k) + i * 2 })); on { androidx.core.view.ViewCompat.performAccessibilityAction(divide, androidx.core.view.ViewCompat.getAccessibilityDelegate(divide).let { divide.createAccessibilityNodeInfo().actionList.first { a -> a.label == if (k % 4 < 2) "Widen reference" else "Narrow reference" }.id }, null) } }
        until("every stroke") { doc.strokes.size == n + 16 && !sheet.handing }; val before = on { sheet.width }; on { divide.performClick() }; until("the panes are equal") { !sheet.handing && all(window.decorView).filterIsInstance<InkPage>().filter { it.isShown }.let { p -> p.size == 2 && kotlin.math.abs(p[0].width - p[1].width) < dp(16) } }; assertTrue(before > 0)
    }
    /** The screen is made anew, or the tablet is turned, the moment the pen lifts. */
    @Test fun everyStrokeSurvivesAScreenMadeAnewOrTurned() {
        fun shell(c: String) = ins.uiAutomation.executeShellCommand(c).use { java.io.FileInputStream(it.fileDescriptor).readBytes() }
        walk {
            begin(Doc(title = "Anew")); fun stroke(n: Int) { val p = IntArray(2); on { sheet.getLocationOnScreen(p) }; val w = on { sheet.width }; val h = on { sheet.height }; contact(listOf((0..5).map { i -> p[0] + w * (.15f + .03f * (n % 20)) + i * 4 to p[1] + h * (.25f + .015f * n) + i * 2 })) }
            for (n in 0 until 20) { stroke(n); on { render() }; until("the page") { pageReady && sheet.isLaidOut && shelf != null } }; until("every stroke") { doc.strokes.size == 20 && sheet.unsettled == 0 }
            try { for (n in 20 until 26) { stroke(n); shell(if (n % 2 == 0) "wm size 1200x1920" else "wm size reset"); SystemClock.sleep(900); until("the turned page") { pageReady && sheet.isLaidOut && sheet.unsettled == 0 } } } finally { shell("wm size reset"); SystemClock.sleep(700) }
            until("every stroke") { doc.strokes.size == 26 && sheet.unsettled == 0 }
        }
    }
    @Test fun aNewNameIsInTheHeaderAtOnce() = walk { begin(Doc(title = "Old name", project = "Garden", strokes = Hand.write("one", 60f, 150f, 3f, "a"))); on { edit(doc.copy(title = "New name")); assertEquals("New name", titleView!!.text.toString()) } }
    @Test fun theLibraryPanelGoesWhenSomethingIsOpened() = walk { begin(Doc(title = "One")); on { quickLibrary() }; until("the panel") { drawer?.open == true }; rest(); begin(Doc(title = "Two")); on { assertNull(drawer) } }
}
