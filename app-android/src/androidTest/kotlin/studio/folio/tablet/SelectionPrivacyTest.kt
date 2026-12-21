package studio.folio.tablet

import android.graphics.Color
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Test

class SelectionPrivacyTest {
    private val selected=Stroke(transcript="selected",samples=listOf(Sample(30f,90f),Sample(110f,40f,40)))
    private val other=Stroke(transcript="private",color=Color.RED,samples=listOf(Sample(40f,42f),Sample(105f,88f,40)))
    private val source=Doc(strokes=listOf(selected,other))
    @Test fun overlappingInkAndMetadataNeverEnterIsolatedPreview() {
        val payload=inkPayload(source.strokes.filter { it.id==selected.id })
        val expected=listOf(selected.copy(transcript="",link="folio://doc/test")).raster()
        val combined=source.strokes.raster()
        assertTrue(payload.sameAs(expected))
        assertFalse(payload.sameAs(combined))
        assertThrows(IllegalArgumentException::class.java) { inkPayload(listOf(selected,other.copy(page=1))) }
    }
    @Test fun generatedOutlinesAppendAsOneUndoableGroupWithoutModifyingInk() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val profile=uid()
        val intent=Intent(context,DeskFixtureActivity::class.java).putExtra("fixture",profile).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val updated=source.marginAnswer(listOf(selected),"Review tomorrow.\n[link](folio://doc/other)",1024f)
        val marks=updated.strokes.drop(2)
        assertEquals(source.strokes,updated.strokes.take(2))
        assertTrue(marks.first().transcript.startsWith("AI"))
        assertTrue(marks.all { it.link==null && it.group==marks.first().group && it.outlines.isNotEmpty() })
        assertFalse(android.graphics.RectF.intersects(marks.extent(),source.strokes.extent()))
        ActivityScenario.launch<DeskFixtureActivity>(intent).use { run ->
            var ready=false
            for(i in 1..120) {
                run.onActivity { ready=it.status!=null }
                if(ready) break
                android.os.SystemClock.sleep(50)
            }
            assertTrue(ready)
            run.onActivity { host ->
                val original=source.copy(id=host.doc.id)
                host.edit(original)
                host.edit(updated.copy(id=host.doc.id))
                host.undo()
                assertEquals(original,host.doc)
                host.undo(true)
                assertEquals(updated.strokes,host.doc.strokes)
                assertTrue(host.directAI.choices().isEmpty())
                host.askSelection(listOf(selected))
            }
            // Asking opens beside the page once what was written is saved.
            val end=android.os.SystemClock.uptimeMillis()+8000
            var open=false
            while(!open && android.os.SystemClock.uptimeMillis()<end) { run.onActivity { open=it.evidence?.step is EvidencePanel.Step.Ask };android.os.SystemClock.sleep(40) }
            assertTrue(open)
            run.onActivity { host ->
                val fields=mutableListOf<String>();val offered=mutableListOf<String>()
                fun look(view:android.view.View) {
                    if(view is android.widget.EditText) fields.add(view.text.toString()) else if(view is android.widget.TextView) offered.add(view.text.toString())
                    if(view is android.view.ViewGroup) for(i in 0 until view.childCount) look(view.getChildAt(i))
                }
                look(host.window.decorView)
                assertTrue(fields.contains(""))
                // Words read for more than what is selected are offered, never filled in and never sent by themselves.
                assertFalse(fields.contains(selected.transcript));assertTrue(offered.any { it.startsWith("Use “selected”") });assertTrue(offered.none { "private" in it })
            }
        }
    }
}
