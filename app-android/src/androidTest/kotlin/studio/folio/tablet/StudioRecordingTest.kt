package studio.folio.tablet

import android.content.Intent
import android.graphics.PathMeasure
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.PathParser
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.*

/** Optional, instrumented review of the actual writing surface. Invoked by the recording script. */
class StudioRecordingTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val context = ins.targetContext
    private fun pause(ms:Long) = SystemClock.sleep(ms)
    private fun pointer(x:Float, y:Float, first:Long, action:Int) {
        val p=MotionEvent.PointerProperties().apply { id=1; toolType=MotionEvent.TOOL_TYPE_STYLUS }
        val point=MotionEvent.PointerCoords().apply {
            this.x=x; this.y=y; pressure=.68f+.18f*sin((x+y)/41)
        }
        val event=MotionEvent.obtain(first,SystemClock.uptimeMillis(),action,1,arrayOf(p),arrayOf(point),
            0,0,1f,1f,1,0,InputDevice.SOURCE_STYLUS,0)
        try { assertTrue(ins.uiAutomation.injectInputEvent(event,true)) } finally { event.recycle() }
    }
    private fun tap(v:View) {
        val pos=IntArray(2)
        v.getLocationOnScreen(pos)
        val t=SystemClock.uptimeMillis()
        val x=pos[0]+v.width/2f
        val y=pos[1]+v.height/2f
        pointer(x,y,t,MotionEvent.ACTION_DOWN)
        pause(95)
        pointer(x,y,t,MotionEvent.ACTION_UP)
        pause(430)
    }
    private fun trace(sheet: InkPage, data:String) {
        val pos=IntArray(2)
        sheet.getLocationOnScreen(pos)
        val area=sheet.visibleBox()
        val scale=sheet.width/area.width()
        val path=PathMeasure(PathParser.createPathFromPathData(data),false)
        val a=FloatArray(2)
        do {
            val down=SystemClock.uptimeMillis()
            val count=max(2,ceil(path.length/7).toInt())
            for(n in 0..count) {
                path.getPosTan(path.length*n/count,a,null)
                val action=when(n) { 0->MotionEvent.ACTION_DOWN;count->MotionEvent.ACTION_UP;else->MotionEvent.ACTION_MOVE }
                pointer(pos[0]+(a[0]-area.left)*scale,pos[1]+(a[1]-area.top)*scale,down,action)
                pause(8)
            }
            pause(95)
        } while(path.nextContour())
    }
    private fun View.lookup(name:String):View? {
        if(contentDescription==name || tag==name) return this
        if(this is ViewGroup) for(n in 0 until childCount) getChildAt(n).lookup(name)?.let { return it }
        return null
    }
    @Test fun writeAndReopen() {
        val args=InstrumentationRegistry.getArguments()
        if(args.getString("record")!="true") return
        val fixture=uid()
        val launch=Intent(context,DeskFixtureActivity::class.java)
            .putExtra("fixture",fixture).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        lateinit var value:Doc
        ActivityScenario.launch<DeskFixtureActivity>(launch).use { run ->
            lateinit var host:DeskFixtureActivity
            run.onActivity { host=it }
            fun waitFor(test:()->Boolean) {
                repeat(100) {
                    var ok=false
                    run.onActivity { ok=test() }
                    if(ok) return
                    pause(75)
                }
                error("Unmet editor state")
            }
            waitFor { host.creationAnchor?.isLaidOut==true }
            val original=host.doc.id
            fun find(name:String)=requireNotNull((host.inspector?.contentView ?: host.desk).lookup(name)) { name }
            val flag=File(context.filesDir,"recording")
            flag.writeText("ready")
            pause(1900)
            run.onActivity { it.creationAnchor!!.performLongClick() }
            pause(900)
            ins.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            pause(420)
            tap(requireNotNull(host.creationAnchor))
            waitFor { host.doc.id!=original && host.sheet.isLaidOut }
            val sheet=host.sheet
            trace(sheet,"M210 203 Q243 96 259 83 Q264 100 277 204 M223 161 L281 155")
            trace(sheet,"M306 152 Q317 178 300 245 M307 185 C353 99 377 191 319 198 M358 152 L357 199 Q362 145 391 151")
            trace(sheet,"M407 155 Q393 228 433 181 M410 125 L412 122")
            trace(sheet,"M457 150 Q417 262 493 166 Q542 98 510 72 Q470 243 552 175")
            pause(480)
            tap(find("favorite0"))
            tap(find("Width 6.0 pt"))
            pause(280)
            ins.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            pause(380)
            tap(find("Blue ink"))
            trace(sheet,"M195 269 Q335 258 557 268")
            pause(350)
            tap(find("favorite2"))
            trace(sheet,"M192 177 L552 171")
            pause(420)
            val count=host.doc.strokes.size
            tap(find("eraser"))
            trace(sheet,"M360 254 L366 282")
            waitFor { host.doc.strokes.size < count }
            pause(380)
            tap(requireNotNull(host.undoButton))
            waitFor { host.doc.strokes.size==count && host.status?.contentDescription?.startsWith("Saved")==true }
            value=host.doc
            pause(500)
            tap(find("Library and search"))
            waitFor { host.librarySheet?.isShowing==true }
            pause(1150)
            fun tile(v:View):View? {
                if((v.tag as? GalleryEntry)?.id == value.id && v.isClickable) return v
                if(v is ViewGroup) for(i in 0 until v.childCount) tile(v.getChildAt(i))?.let { return it }
                return null
            }
            val root=host.librarySheet!!.window!!.decorView
            waitFor { tile(root)!=null }
            tap(requireNotNull(tile(root)))
            waitFor { host.librarySheet==null && host.doc==value }
            pause(1200)
            flag.writeText("done")
            pause(800)
        }
        ActivityScenario.launch<DeskFixtureActivity>(launch).use { run ->
            for(i in 0..99) {
                var ready=false
                run.onActivity { ready=it.status!=null }
                if(ready) break
                pause(75)
            }
            run.onActivity { assertEquals(value,it.doc) }
        }
    }
}
