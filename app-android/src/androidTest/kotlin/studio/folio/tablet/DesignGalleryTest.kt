package studio.folio.tablet

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Test
import org.junit.Assert.*

class DesignGalleryTest {
    @Test fun gallery() {
        val args = InstrumentationRegistry.getArguments()
        val capture = args.getString("gallery") ?: return
        val ins = InstrumentationRegistry.getInstrumentation()
        val context = ins.targetContext
        val scene = if(capture.startsWith("kit")) kitPage() else attentionPage()
        val intent = Intent(context, DeskFixtureActivity::class.java)
            .putExtra("fixture",uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<DeskFixtureActivity>(intent).use { run ->
            fun settle(duration:Long=360) {
                ins.waitForIdleSync()
                SystemClock.sleep(duration)
            }
            fun act(fn: DeskFixtureActivity.()->Unit) {
                run.onActivity { it.fn() }
            }
            fun snap(name:String,delay:Long=400) {
                settle(delay)
                if (capture.startsWith("kit")) {
                    val committed = CountDownLatch(1)
                    act {
                        val root = window.decorView
                        fun afterMotion() {
                            if ((shelf as? Palette)?.inMotion == true) {
                                root.postOnAnimation { afterMotion() }
                            } else {
                                root.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
                                root.invalidate()
                            }
                        }
                        afterMotion()
                    }
                    assertTrue("Frame not submitted for $name", committed.await(5,TimeUnit.SECONDS))
                }
                val image = ins.uiAutomation.takeScreenshot()
                File(context.filesDir,"gallery").apply { mkdirs() }.resolve("$name.png").outputStream().use {
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))
                }
                image.recycle()
            }
            fun back() {
                ins.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                settle(260)
            }
            var ready = false
            for (n in 1..80) {
                settle(100)
                act { ready = status != null }
                if (ready) break
            }
            assertTrue(ready)
            val loaded = CountDownLatch(1)
            lateinit var pdf:Doc
            lateinit var draft:Doc
            act {
                work({
                    store.sample()
                    pdf = store.list().first { it.kind == Kind.PDF }
                    draft = store.list().first { it.kind == Kind.DRAFT }
                    store.save(scene).doc
                }) {
                    open(it,6)
                    loaded.countDown()
                }
            }
            assertTrue(loaded.await(12,TimeUnit.SECONDS))
            settle()
            act { assertEquals(6,page); assertEquals(scene.strokes.size,doc.strokes.size) }
            if (capture.startsWith("kit")) {
                act {
                    noteTime=java.util.Calendar.getInstance().apply { set(2026,11,17,22,42,0) }.timeInMillis
                    refreshDate()
                    setDock("bottom")
                }
                if(capture=="kit-film") {
                    val flag=File(context.filesDir,"recording")
                    settle()
                    flag.writeText("ready")
                    settle(2500)
                    act {setDock("left")}
                    settle(1800)
                    act {minimize(true)}
                    settle(1650)
                    act {shelf!!.findViewWithTag<View>("expand").performClick()}
                    settle(1850)
                    act {setDock("bottom")}
                    settle(2100)
                    act { assertEquals(scene.strokes,doc.strokes); assertEquals(100,sheet.zoomPercent) }
                    flag.writeText("done")
                    settle(900)
                    return
                }
                snap("A",820)
                act { setDock("left") }
                snap("B",660)
                act { minimize(true) }
                snap("C",660)
                act { shelf!!.findViewWithTag<View>("expand").performClick() }
                snap("B2",600)
                act { setDock("bottom") }
                snap("A2",600)
                if(capture!="kit-short") {
                    act { minimize(true) }
                    snap("C2",550)
                    act { minimize(false) }
                    settle()
                    act { shelf!!.findViewWithTag<View>("favorite0").performClick() }
                    snap("options")
                    act { dismissInspector();chooseMode(Mode.RULER) }
                    snap("ruler")
                    act { chooseMode(Mode.LASSO);sheet.execute(PageAction.SELECT) }
                    snap("lasso")
                    act { askSelection(doc.strokes.filter { it.id in sheet.selected }) }
                    snap("ask-selection",800)
                    back()
                    act { clearSelection();chooseMode(Mode.WRITE); settings.night=true; render() }
                    snap("nightA")
                    act {setDock("left")}
                    snap("nightB")
                    act {minimize(true)}
                    snap("nightC")
                }
                return
            }
            if (capture=="materials") {
                fun papers(prefix:String) {
                    for (dock in listOf("bottom","left","right")) { act { setDock(dock) }; snap("$prefix-$dock",560) }
                    act { minimize(true) }; snap("$prefix-mini",560); act { minimize(false) }
                }
                for (tone in listOf(PaperTone.WHITE,PaperTone.IVORY)) {
                    act { settings.paperTone=tone; render() }
                    papers(tone.name.lowercase())
                }
                // A crowded page under the translucent surface.
                val crowded=scene.copy(id=uid(),strokes=(0..9).flatMap { n -> scene.strokes.map { it.copy(id=uid(),page=0,dy=it.dy+n*92f) } },pages=1)
                act { settings.paperTone=PaperTone.AUTO; open(crowded) }
                papers("dense")
                act { open(pdf) }
                settle(900)
                papers("pdf")
                act { settings.night=true; render() }
                papers("pdfnight")
                return
            }
            if (capture=="routes") {
                fun pop(name:String,open: DeskFixtureActivity.()->Unit) {
                    act(open)
                    snap(name,660)
                    back()
                }
                pop("details") { metadata() }
                pop("writing") { writingSettings() }
                pop("tools") { toolMenu() }
                pop("favorite") { customize(1) }
                pop("arrange") { arrangePage(doc,page) }
                pop("history") { history() }
                pop("empty-evidence") { evidence() }
                pop("page-actions") { pageMenu(sheet) }
                pop("search") { library("memory") }
                pop("empty-search") { library("impossiblematchZZZ") }
                act { chooseMode(Mode.ERASE) }
                pop("eraser") { shelf!!.findViewWithTag<View>("eraser").performClick() }
                act { shelf!!.findViewWithTag<View>("favorite2").performClick() }
                snap("marker")
                pop("marker-inspector") { shelf!!.findViewWithTag<View>("favorite2").performClick() }
                pop("marker-advanced") { inspectNib(shelf!!.findViewWithTag<View>("favorite2"),2,advanced=true) }
                act { shelf!!.findViewWithTag<View>("favorite0").performClick() }
                pop("width") { inspectNib(shelf!!.findViewWithTag<View>("favorite0"),0,true) }
                act { open(scene,6,withPaper=pdf) }
                snap("split",900)
                act { open(draft) }
                pop("outline") { outline() }
                pop("insert") { insert() }
                pop("find") { find() }
                act { preview=true;render() }
                snap("reading")
                act { open(pdf) }
                settle(600)
                pop("evidence") { evidence() }
                pop("project") { projectAssistant() }
                if (pdf.excerpts.isNotEmpty()) pop("passage") { passageDetails(pdf,pdf.excerpts.first()) }
                act { open(scene.copy(kind=Kind.CANVAS,pages=1,strokes=scene.strokes.map { it.copy(page=0) })) }
                snap("canvas")
                pop("frames") { frames() }
                return
            }
            if(capture=="size") {
                snap("editor")
                act { requireNotNull(shelf).findViewWithTag<View>("favorite0").performClick() }
                snap("inspector")
                act { dismissInspector(); toggleFocus() }
                snap("focus")
                act { toggleFocus() }
                settle()
                act { creationPalette(creationAnchor ?: requireNotNull(overflowAnchor)) }
                snap("creation")
                back()
                act { library() }
                snap("library",900)
                back()
                act { settings.night=true; render() }
                snap("dark")
                act { toggleFocus() }
                snap("dark-focus")
                return
            }
            for (night in listOf(false,true)) {
                val prefix=if(night)"dark-" else ""
                act { settings.night=night; open(scene,6) }
                snap(prefix+"editor")
                act { setDock("left") }
                snap(prefix+"rail")
                act { setDock("bottom") }
                settle()
                act { requireNotNull(shelf).findViewWithTag<View>("favorite0").performClick() }
                snap(prefix+"inspector")
                back()
                act { chooseMode(Mode.LASSO); sheet.execute(PageAction.SELECT) }
                snap(prefix+"selection")
                act { clearSelection(); chooseMode(Mode.WRITE); penSettings() }
                snap(prefix+"settings")
                back()
                act { library() }
                snap(prefix+"library",850)
                back()
                act { creationPalette(creationAnchor ?: requireNotNull(overflowAnchor)) }
                snap(prefix+"creation")
                back()
                act { pagePicker() }
                snap(prefix+"pages")
                back()
                act { more() }
                snap(prefix+"more")
                back()
                act { exports() }
                snap(prefix+"export")
                back()
                act { services.ask(doc, "What if I wait a day?") }
                snap(prefix+"ask")
                back()
                act { paperSettings(creationAnchor ?: requireNotNull(overflowAnchor)) }
                snap(prefix+"paper")
                back()
                act { focusMode=true;render() }
                snap(prefix+"focus")
                act { open(pdf) }
                snap(prefix+"pdf",700)
                act { open(draft) }
                snap(prefix+"draft",600)
                act { focusMode=true; render() }
                snap(prefix+"draft-focus")
            }
        }
    }
}
