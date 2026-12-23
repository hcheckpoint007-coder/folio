package studio.folio.tablet

import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real window input on a throwaway database. No pairing, user library or providers. */
class StudioTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    /** How long the last pen touch lasted. A touch of the long-press time is a hold and not a tap, however short it was meant. */
    private var touch=0L
    private inner class Session(val run:ActivityScenario<DeskFixtureActivity>) {
        fun act(fn: DeskFixtureActivity.()->Unit) { run.onActivity { it.fn() } }
        fun settle(ms:Long=180) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            SystemClock.sleep(ms)
        }
        fun waitFor(check: DeskFixtureActivity.()->Boolean) {
            repeat(100) {
                var ready=false
                act { ready=check.invoke(this) }
                if (ready) return
                settle(60)
            }
            var seen=""
            act { seen="quick strip ${quickInks?.open}, slot ${quickInks?.slot}, settings ${inspector?.isShowing}, strokes ${doc.strokes.size}, ${status?.contentDescription}" }
            fail("Timed out waiting for editor state. Last pen touch: $touch ms, a hold from ${ViewConfiguration.getLongPressTimeout()} ms. $seen")
        }
    }
    private fun launch(id:String=uid(), body: Session.()->Unit) {
        val intent=Intent(ins.targetContext,DeskFixtureActivity::class.java)
            .putExtra("fixture",id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<DeskFixtureActivity>(intent).use { run ->
            val session=Session(run)
            session.waitFor { status!=null && shelf?.isLaidOut == true }
            session.body()
        }
    }
    private fun pen(x:Float,y:Float,dx:Float=0f) {
        val start=SystemClock.uptimeMillis()
        val property=MotionEvent.PointerProperties().apply { id=1;toolType=MotionEvent.TOOL_TYPE_STYLUS }
        for(n in 0..4) {
            val point=MotionEvent.PointerCoords().apply {
                this.x=x+dx*n/4
                this.y=y+dx*n/12
                pressure=.7f
            }
            val action=when(n) { 0->MotionEvent.ACTION_DOWN;4->MotionEvent.ACTION_UP;else->MotionEvent.ACTION_MOVE }
            val event=MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,1,arrayOf(property),arrayOf(point),
                0,0,1f,1f,1,0,InputDevice.SOURCE_STYLUS,0)
            try { assertTrue(ins.uiAutomation.injectInputEvent(event,true)) } finally { event.recycle() }
            SystemClock.sleep(12)
        }
        touch=SystemClock.uptimeMillis()-start
    }
    private fun center(v:View):Pair<Float,Float> {
        val a=IntArray(2)
        v.getLocationOnScreen(a)
        return a[0]+v.width/2f to a[1]+v.height/2f
    }

    @Test fun inspectorDoesNotLeakOrSwallowInkAndRestartsExactly() {
        val profile=uid()
        lateinit var expected:Doc
        launch(profile) {
            val nib=let { session ->
                lateinit var v:View
                session.act { v=shelf!!.findViewWithTag("favorite0") }
                v
            }
            val (x,y)=center(nib)
            // The first tap offers the widths, the next one everything.
            pen(x,y)
            waitFor { quickInks?.open==true }
            pen(x,y)
            waitFor { inspector?.isShowing==true }
            pen(x,y)
            settle()
            act { assertNull(inspector);assertTrue(doc.strokes.isEmpty()) }
            // The first tap offers the widths, the next one everything.
            pen(x,y)
            waitFor { quickInks?.open==true }
            pen(x,y)
            waitFor { inspector?.isShowing==true }
            settle()
            lateinit var popup:View
            lateinit var page:View
            act { popup=inspector!!.contentView;page=sheet }
            val inside=center(popup)
            pen(inside.first,inside.second)
            settle()
            act { assertTrue(doc.strokes.isEmpty());assertTrue(inspector?.isShowing==true) }
            val origin=IntArray(2)
            page.getLocationOnScreen(origin)
            val px=origin[0]+page.width*.68f
            val py=origin[1]+page.height*.54f
            pen(px,py,-98f)
            waitFor { doc.strokes.size==1 && status?.contentDescription?.startsWith("Saved")==true }
            act {
                assertNull(inspector)
                expected=doc
                assertTrue(doc.strokes.single().samples.size>=2)
            }
        }
        launch(profile) { act { assertEquals(expected,doc) } }
    }

    @Test fun dockingFocusAndSelectionKeepViewportAndUndo() = launch {
        act {
            val first=Stroke(samples=listOf(Sample(310f,212f),Sample(350f,230f,40)))
            edit(doc.copy(strokes=listOf(first)))
            assertTrue(sheet.execute(PageAction.ZOOM_IN))
        }
        settle()
        for (side in listOf("top","right","bottom","left","reset")) {
            act { setDock(side) }
            settle()
            act {
                val rail=shelf as ViewGroup
                assertTrue(rail.left>=0 && rail.right<=panel.width && rail.top>=0 && rail.bottom<=panel.height)
                assertEquals(125,sheet.zoomPercent)
                val pen=rail.findViewWithTag<View>("favorite2")
                pen.performClick()
                assertNull(inspector)
                assertEquals(Tool.HIGHLIGHTER,settings.preset.tool)
                rail.findViewWithTag<View>("favorite0").performClick()
                assertTrue(sheet.execute(PageAction.SELECT))
                assertEquals(View.INVISIBLE,rail.visibility)
                toggleFocus()
            }
            settle()
            act {
                assertEquals(1,sheet.selected.size)
                assertEquals(125,sheet.zoomPercent)
                toggleFocus()
            }
            settle()
            act { assertEquals(1,sheet.selected.size); clearSelection() }
        }
        act {
            assertTrue(sheet.execute(PageAction.SELECT))
            copySelection()
            pasteSelection()
            assertEquals(2,doc.strokes.size)
            undo()
            assertEquals(1,doc.strokes.size)
            undo()
            assertTrue(doc.strokes.isEmpty())
        }
    }

    @Test fun changePaperKeepsSurfaceButIsolatesInkHistoryAndViewport() = launch {
        lateinit var first: Doc
        lateinit var attached: InkPage
        var detached = false
        act {
            val mark = Stroke(samples=listOf(Sample(330f,185f),Sample(380f,210f,44)), transcript="old selection")
            edit(doc.copy(title="First",notebook="Tests",pages=2,strokes=listOf(mark)))
            first = doc
        }
        waitFor { sheet.canChangePaper() && status?.contentDescription?.startsWith("Saved")==true }
        act {
            attached = sheet
            sheet.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) { detached = true }
            })
            assertTrue(sheet.execute(PageAction.ZOOM_IN))
            gotoPage(1)
            assertSame(attached, sheet)
            assertEquals(100, sheet.zoomPercent)
            assertFalse(sheet.contentDescription.contains("old selection"))
            gotoPage(0)
            assertEquals(125, sheet.zoomPercent)
            assertTrue(sheet.execute(PageAction.SELECT))
            assertNotNull(selectionBar)
            quickCreate()
        }
        waitFor { doc.id!=first.id && noteTime>0 }
        act {
            assertSame(attached, sheet)
            assertFalse(detached)
            assertEquals(100, sheet.zoomPercent)
            assertEquals(doc.title.ifBlank { "Untitled" }, titleView?.text.toString())
            assertNull(selectionBar)
            assertTrue(sheet.selected.isEmpty())
            assertFalse(sheet.contentDescription.contains("old selection"))
            assertFalse(undoButton!!.isEnabled)
            assertTrue(doc.strokes.isEmpty())
            assertEquals(View.VISIBLE,shelf!!.visibility)
        }
        val (x,y) = center(attached)
        pen(x,y,110f)
        waitFor { doc.strokes.size==1 && sheet.canChangePaper() && status?.contentDescription?.startsWith("Saved")==true }
        act {
            assertTrue(undoButton!!.isEnabled)
            assertNotEquals(first.strokes.single().id,doc.strokes.single().id)
            open(first)
            assertSame(attached, sheet)
            assertFalse(detached)
            assertEquals(125, sheet.zoomPercent)
            assertTrue(sheet.contentDescription.contains("old selection"))
            assertEquals("First", titleView?.text.toString())
            assertFalse(undoButton!!.isEnabled)
            assertEquals(first.strokes,doc.strokes)
        }
    }

    @Test fun repeatedRailRedrawKeepsTheSwatchesOpaque() = launch {
        // Comfortable keeps the two-column rail with its six swatches.
        act { useComfortable(true); setDock("left") }
        settle(450)
        opaqueSwatches { shelf!!.findViewWithTag(it) }
        // The agreed shelf opens them beside its ink.
        act { useComfortable(false) }
        settle(450)
        act { shelf!!.findViewWithTag<View>("colors").performClick() }
        waitFor { quickInks?.open == true }
        settle(260)
        opaqueSwatches(close=4f) { quickInks!!.findViewWithTag(it) }
        act { dismissInspector() }
    }

    private fun Session.opaqueSwatches(count: Int = 6, close: Float = 0f, find: DeskFixtureActivity.(String) -> View) {
        act {
            for (index in 0 until count) {
                val v = find("color$index")
                val image = android.graphics.Bitmap.createBitmap(v.width,v.height,android.graphics.Bitmap.Config.ARGB_8888)
                try {
                    repeat(3) {
                        image.eraseColor(android.graphics.Color.TRANSPARENT)
                        v.draw(android.graphics.Canvas(image))
                        // The samples stand closer together than the keys under them.
                        val shift = ((2.5f-index)*close*v.resources.displayMetrics.density).toInt(); val upright = (v.parent as View).let { it.height > it.width }
                        val center = image.getPixel(v.width/2 + if (upright) 0 else shift, v.height/2 + if (upright) shift else 0)
                        assertEquals("Faded swatch $index",255,android.graphics.Color.alpha(center))
                    }
                } finally { image.recycle() }
            }
        }
    }

    @Test fun pageTurnWaitsForInkHandoff() = launch {
        lateinit var previous: InkPage
        var shown = false
        act { edit(doc.copy(pages=2)) }
        waitFor { sheet.canChangePaper() && status?.contentDescription?.startsWith("Saved")==true }
        act {
            previous = sheet
            val start = SystemClock.uptimeMillis()
            val property = MotionEvent.PointerProperties().apply { id=1; toolType=MotionEvent.TOOL_TYPE_STYLUS }
            for ((i,action) in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP).withIndex()) {
                val point = MotionEvent.PointerCoords().apply { x=previous.width*.4f+20*i; y=previous.height*.4f; pressure=.7f }
                val event = MotionEvent.obtain(start,start+i*8L,action,1,arrayOf(property),arrayOf(point),
                    0,0,1f,1f,1,0,InputDevice.SOURCE_STYLUS,0)
                try { assertTrue(previous.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            assertFalse(previous.writingStroke)
            assertEquals(0,doc.strokes.single().page)
            assertFalse(previous.canChangePaper())
            gotoPage(1) { shown = true }
            assertFalse(shown)
            assertEquals(0,page)
            assertSame(previous,sheet)
        }
        waitFor { shown && sheet.canChangePaper() }
        act {
            assertSame(previous,sheet)
            assertEquals(1,page)
            assertEquals(0,doc.strokes.single().page)
            assertTrue(sheet.selected.isEmpty())
        }
    }

    @Test fun changesFromAnotherDeviceWaitForAnEraserThatIsStillDown() = launch {
        act { edit(doc.copy(text="first")) }
        waitFor { status?.contentDescription?.startsWith("Saved")==true && sheet.canChangePaper() }
        var start = SystemClock.uptimeMillis()
        fun pen(action:Int, step:Int, down:Float=.4f) = act {
            val tool = MotionEvent.PointerProperties().apply { id=1; toolType=MotionEvent.TOOL_TYPE_STYLUS }
            val point = MotionEvent.PointerCoords().apply { x=sheet.width*(.4f+step*.02f); y=sheet.height*down; pressure=.6f }
            val event = MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,1,arrayOf(tool),arrayOf(point),0,0,1f,1f,1,0,InputDevice.SOURCE_STYLUS,0)
            try { assertTrue(sheet.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        pen(MotionEvent.ACTION_DOWN,0); pen(MotionEvent.ACTION_MOVE,2); pen(MotionEvent.ACTION_MOVE,4); pen(MotionEvent.ACTION_UP,6)
        waitFor { doc.strokes.size==1 && sheet.canChangePaper() && status?.contentDescription?.startsWith("Saved")==true }
        act { chooseMode(Mode.ERASE) }
        // The eraser comes down beside the stroke and has not reached it when the other device's change arrives.
        start = SystemClock.uptimeMillis()
        pen(MotionEvent.ACTION_DOWN,3,.3f)
        var synced = false
        act { val mine=doc; work({ store.save(mine.copy(text="first\nadded on the Mac")) }) { synced=true;refresh() } }
        waitFor { synced }
        settle(600)
        act {
            assertTrue("the eraser is still down",sheet.inputActive)
            assertFalse("an eraser is not a stroke being written",sheet.writingStroke)
            assertEquals("the page was not replaced under the eraser","first",doc.text)
        }
        pen(MotionEvent.ACTION_MOVE,3,.4f); pen(MotionEvent.ACTION_MOVE,3,.5f); pen(MotionEvent.ACTION_UP,3,.5f)
        waitFor { doc.text.endsWith("added on the Mac") && doc.strokes.isEmpty() && !sheet.inputActive }
        waitFor { status?.contentDescription?.startsWith("Saved")==true }
        act { val saved=store.get(doc.id)!!; assertEquals("the erasure was kept",0,saved.strokes.size); assertTrue(saved.text.endsWith("added on the Mac")) }
        act { chooseMode(Mode.WRITE) }
    }

    @Test fun changesFromAnotherDeviceWaitForTheStrokeBeingWritten() = launch {
        act { edit(doc.copy(text="first")) }
        waitFor { status?.contentDescription?.startsWith("Saved")==true && sheet.canChangePaper() }
        val start = SystemClock.uptimeMillis()
        fun pen(action:Int, step:Int) = act {
            val tool = MotionEvent.PointerProperties().apply { id=1; toolType=MotionEvent.TOOL_TYPE_STYLUS }
            val point = MotionEvent.PointerCoords().apply { x=sheet.width*(.4f+step*.02f); y=sheet.height*.4f; pressure=.6f }
            val event = MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,1,arrayOf(tool),arrayOf(point),0,0,1f,1f,1,0,InputDevice.SOURCE_STYLUS,0)
            try { assertTrue(sheet.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        pen(MotionEvent.ACTION_DOWN,0); pen(MotionEvent.ACTION_MOVE,1)
        var synced = false
        act { val mine=doc; work({ store.save(mine.copy(text="first\nadded on the Mac")) }) { synced=true;refresh() } }
        waitFor { synced }
        settle(600)
        act { assertTrue("the stroke was interrupted",sheet.writingStroke); assertEquals("first",doc.text) }
        pen(MotionEvent.ACTION_MOVE,2); pen(MotionEvent.ACTION_UP,3)
        waitFor { doc.text.endsWith("added on the Mac") && doc.strokes.size==1 && !sheet.writingStroke }
        waitFor { status?.contentDescription?.startsWith("Saved")==true }
        act { val saved=store.get(doc.id)!!; assertEquals(1,saved.strokes.size); assertTrue(saved.text.endsWith("added on the Mac")) }
    }

    @Test fun aFailedExportKeepsTheOlderBackup() = launch {
        lateinit var file:java.io.File
        act {
            file=java.io.File(cacheDir,"older.folio").apply { writeText("an older and longer backup") }
            val at=android.net.Uri.fromFile(file)
            val error=runCatching { writeExport(at) { it.write(1); throw java.io.IOException("disk full") } }.exceptionOrNull()
            assertEquals("kept",error?.message)
            assertEquals("an older and longer backup",file.readText())
            writeExport(at) { it.write("new".toByteArray()) }
            assertEquals("new",file.readText())
            assertTrue(cacheDir.list()!!.none { it.startsWith("export") })
            file.delete()
        }
    }

    @Test fun leavingTheAppDuringHandoffStillTurnsThePage() = launch {
        act { edit(doc.copy(pages=2)) }
        waitFor { sheet.canChangePaper() && status?.contentDescription?.startsWith("Saved")==true }
        act {
            val start = SystemClock.uptimeMillis()
            val pen = MotionEvent.PointerProperties().apply { id=1; toolType=MotionEvent.TOOL_TYPE_STYLUS }
            for ((i,action) in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP).withIndex()) {
                val point = MotionEvent.PointerCoords().apply { x=sheet.width*(.4f+i*.03f); y=sheet.height*.4f; pressure=.6f }
                val event = MotionEvent.obtain(start,start+i*8,action,1,arrayOf(pen),arrayOf(point),0,0,1f,1f,1,0,InputDevice.SOURCE_STYLUS,0)
                try { assertTrue(sheet.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            assertFalse(sheet.canChangePaper())
            gotoPage(1)
            assertEquals(0,page)
        }
        run.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        run.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        waitFor { page==1 && sheet.canChangePaper() }
        act { assertEquals(0,doc.strokes.single().page) }
    }

    @Test fun newPaperDuringPenContactCannotInheritAnUnfinishedStroke() = launch {
        for (kind in listOf(Kind.NOTE, Kind.CANVAS, Kind.DRAFT)) {
            val next = Doc(title="Replacement", kind=kind)
            lateinit var original: InkPage
            var shown: String? = null
            act {
                original = sheet
                val start = SystemClock.uptimeMillis()
                val property = MotionEvent.PointerProperties().apply { id=1; toolType=MotionEvent.TOOL_TYPE_STYLUS }
                val point = MotionEvent.PointerCoords().apply { x=sheet.width*.5f; y=sheet.height*.45f; pressure=.7f }
                val event = MotionEvent.obtain(start,start,MotionEvent.ACTION_DOWN,1,arrayOf(property),arrayOf(point),
                    0,0,1f,1f,1,0,InputDevice.SOURCE_STYLUS,0)
                try { assertTrue(sheet.dispatchTouchEvent(event)) } finally { event.recycle() }
                assertFalse(sheet.canChangePaper())
                open(next) { shown = doc.id }
                assertNull(shown)
                assertSame(original, sheet)
                assertFalse(original.writingStroke)
                val up = MotionEvent.obtain(start,start+8,MotionEvent.ACTION_UP,1,arrayOf(property),arrayOf(point),
                    0,0,1f,1f,1,0,InputDevice.SOURCE_STYLUS,0)
                try { assertTrue(original.dispatchTouchEvent(up)) } finally { up.recycle() }
                assertTrue(doc.strokes.isEmpty())
            }
            waitFor { shown == next.id && (if (kind == Kind.DRAFT) textMode else sheet.canChangePaper()) }
            act {
                if (kind == Kind.DRAFT) assertNotSame(original, sheet) else assertSame(original, sheet)
                assertTrue(doc.strokes.isEmpty())
                assertFalse(undoButton!!.isEnabled)
            }
        }
    }

    @Test fun inkLinkDuringContactSelectsOnlyTheDestination() = launch {
        val mark = Stroke(samples=listOf(Sample(330f,185f),Sample(380f,210f,44)), transcript="linked ink")
        lateinit var target: Doc
        act { edit(doc.copy(strokes=listOf(mark))); target = doc }
        waitFor { status?.contentDescription?.startsWith("Saved")==true }
        act { open(Doc(title="Outgoing", kind=Kind.CANVAS)) }
        waitFor { sheet.canChangePaper() }
        act {
            val start = SystemClock.uptimeMillis()
            val pen = MotionEvent.PointerProperties().apply { id=1; toolType=MotionEvent.TOOL_TYPE_STYLUS }
            val point = MotionEvent.PointerCoords().apply { x=sheet.width*.5f; y=sheet.height*.45f; pressure=.7f }
            val down = MotionEvent.obtain(start,start,MotionEvent.ACTION_DOWN,1,arrayOf(pen),arrayOf(point),
                0,0,1f,1f,1,0,InputDevice.SOURCE_STYLUS,0)
            try { assertTrue(sheet.dispatchTouchEvent(down)) } finally { down.recycle() }
            assertTrue(sheet.writingStroke)
            follow("folio://stroke/${mark.id}")
            assertTrue(sheet.selected.isEmpty())
        }
        waitFor { doc.id == target.id && sheet.selected == setOf(mark.id) }
        act {
            assertEquals(target.strokes,doc.strokes)
            assertFalse(sheet.writingStroke)
        }
    }

    @Test fun newReturnsToItsOwnUntouchedNoteButNeverReusesOneYouChanged() = launch {
        var first=""
        // The note Folio opens with is still blank, so New has nothing to add.
        act { first=doc.id; quickCreate() }
        settle(400)
        act { assertEquals(first,doc.id); assertEquals(1,store.list().size) }
        // Leaving a blank note and pressing New comes back to it.
        var kept:Doc?=null
        act { work({ store.save(Doc(title="Plan")).doc }) { kept=it;open(it) } }
        waitFor { doc.id==kept?.id }
        act { quickCreate() }
        waitFor { doc.id==first }
        // Writing and then undoing still counts as a note worth keeping.
        act {
            edit(doc.copy(strokes=listOf(Stroke(samples=listOf(Sample(90f,90f),Sample(160f,130f,30))))))
            undo()
            assertTrue(doc.strokes.isEmpty())
            quickCreate()
        }
        waitFor { doc.id!=first && doc.id!=kept?.id }
        settle(300)
        // A blank note made on purpose in the chooser is not reused either.
        var blank:Doc?=null
        act { work({ store.save(Doc(title="Quick note")).doc }) { blank=it;open(it) } }
        waitFor { doc.id==blank?.id }
        act { quickCreate() }
        waitFor { doc.id!=blank?.id }
        act { assertEquals(4,store.list().size); assertTrue(store.get(first)!!.strokes.isEmpty()) }
    }

    @Test fun rapidCaptureAndStructuralUndo() = launch {
        var id=""
        val mark=Stroke(samples=listOf(Sample(90f,90f),Sample(160f,130f,30)))
        act { id=doc.id; edit(doc.copy(strokes=listOf(mark))); quickCreate();quickCreate() }
        waitFor { doc.id!=id }
        val done=CountDownLatch(1)
        act {
            assertEquals(1f, panel.alpha, 0f)
            work({store.list().size}) { assertEquals(2,it); done.countDown() }
            changePage(doc,0,PageEdit.INSERT,1)
            assertEquals(1,page)
            undo()
            assertEquals(0,page)
            undo(true)
            assertEquals(1,page)
        }
        settle()
        act {
            assertTrue(sheet.execute(PageAction.ZOOM_IN))
            changePage(doc,1,PageEdit.MOVE,0)
            assertEquals(0,page)
        }
        settle()
        act { assertEquals(125,sheet.zoomPercent); undo() }
        settle()
        act {
            assertEquals(1,page)
            assertEquals(125,sheet.zoomPercent)
            undo(true)
            assertEquals(0,page)
        }
        assertTrue(done.await(8,TimeUnit.SECONDS))
    }
}
