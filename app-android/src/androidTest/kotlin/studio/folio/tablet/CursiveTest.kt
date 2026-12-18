package studio.folio.tablet

import androidx.test.platform.app.InstrumentationRegistry
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizerOptions
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit
import folio.Sample
import folio.Stroke
import folio.Tool
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class CursiveTest {
    private val ink = Stroke(samples=listOf(Sample(2f,3f),Sample(5f,7f,14)))
    @Test fun geometryAndTiming() {
        val sample = Cursive.ink(listOf(ink.copy(order=2),ink.copy(tool=Tool.HIGHLIGHTER),
            ink.copy(order=1,scale=3f,dx=-10f,dy=7f)))
        assertEquals(2,sample.strokes.size)
        val first = sample.strokes.first().pointsInGlobalCoordinates
        assertEquals(-4f, first.first().x,0.01f)
        assertEquals(16f, first.first().y,0.01f)
        assertTrue(first.last().timestamp!! < sample.strokes.last().pointsInGlobalCoordinates.first().timestamp!!)
        assertTrue(runCatching { Cursive.ink(listOf(ink.copy(tool=Tool.HIGHLIGHTER))) }.isFailure)
        val highlight = ink.copy(tool=Tool.HIGHLIGHTER, transcript="separate note")
        assertEquals(listOf(ink),listOf(highlight,ink).transcriptionTargets())
        assertEquals(listOf(highlight),listOf(highlight).transcriptionTargets())
        Cursive.model("te")
        Cursive.model("en-US")
    }

    // Explicit network opt-in on a disposable test emulator. Synthetic handwritten "hello".
    @Test fun downloadedModels() {
        val phase = InstrumentationRegistry.getArguments().getString("models")
        assumeTrue(phase in setOf("yes","keep","offline"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        if (phase == "offline") {
            val connections = context.getSystemService(android.net.ConnectivityManager::class.java)
            assertNull("Disconnect this disposable emulator before the offline test", connections.activeNetwork)
        }
        val coords = listOf(0,61, 11,42, 19,17, 19,7, 14,5, 9,14, 7,31, 5,56, 4,68,
            11,48, 19,39, 26,38, 29,41, 27,58, 28,65, 34,68, 46,59,
            54,48, 55,43, 52,39, 46,40, 40,46, 39,55, 43,64, 49,68, 58,64,
            72,47, 83,23, 85,9, 81,4, 76,8, 70,25, 67,53, 69,64, 75,68, 81,65,
            94,48, 104,24, 106,9, 103,4, 98,8, 92,24, 89,48, 90,61, 94,68, 101,67,
            111,57, 119,42, 129,39, 133,45, 132,56, 126,65, 117,67, 111,61, 112,50,
            117,42, 125,39, 132,44, 141,48, 148,43)
        val line = listOf(Stroke(samples=coords.chunked(2).mapIndexed { i,p ->
            Sample(p[0].toFloat(), p[1].toFloat(), i*15L)
        }))
        fun trace(vararg xy: Int) = Stroke(samples=xy.toList().chunked(2).mapIndexed { i,p ->
            Sample(p[0].toFloat(),p[1].toFloat(),i*14L)
        })
        // Two letters, three paths. The secondary tick is a separate pen contact.
        val dream = listOf(
            trace(41,35,40,29,35,24,26,22,17,24,11,29,10,36,13,41,21,45,33,48,40,53,42,60,39,67,33,71,22,73,13,71,8,66,7,61),
            trace(13,10,23,21,30,12,39,1),
            trace(73,37,81,42,90,41,96,35,96,28,91,22,83,20,76,23,71,31,70,43,73,54,81,64,91,69,105,70,118,67,127,60,131,51,132,39,129,30,122,23,113,21)
        )
        for (tag in listOf("en-US","te")) {
            val strokes = if (tag=="te") dream else line
            val present = Cursive.run(context,tag,strokes,Cursive.Action.READ)
            val installed = if (phase == "offline") present else Cursive.run(context,tag,strokes,Cursive.Action.INSTALL)
            val read = Cursive.run(context,tag,strokes,Cursive.Action.READ)
            assertFalse(installed.isNullOrEmpty())
            assertEquals(installed,read)
            val expected = if (tag=="en-US") "hello" else "కల"
            val rank = read!!.indexOfFirst { it.trim().equals(expected,true) } + 1
            android.util.Log.i("FolioFixture","$tag synthetic match rank $rank")
            if (phase == "offline") compareReadings(tag, strokes, expected)
            if (phase == "yes" && present == null) {
                Cursive.run(context,tag,strokes,Cursive.Action.REMOVE)
                assertNull(Cursive.run(context,tag,strokes,Cursive.Action.READ))
            }
            assertTrue("No $tag match in synthetic candidates: $read", rank > 0)
        }
    }

    // Compare identical synthetic inputs on the installed model. The baseline
    // feeds the whole selection as one line, exactly as the previous release did.
    private fun compareReadings(tag: String, word: List<Stroke>, expected: String) {
        val options = DigitalInkRecognizerOptions.builder(Cursive.model(tag)).build()
        DigitalInkRecognition.getClient(options).use { client ->
            var old = 0
            var current = 0
            var correctSingles = 0
            for (k in 0..5) {
                val scale = .5f + .25f*k
                fun row(y: Float, order: Int) = word.mapIndexed { i,s ->
                    s.copy(order=(order+i).toLong(), scale=scale, dx=20f+5*k, dy=y,
                        samples=s.samples.mapIndexed { j,p ->
                            p.copy(x=p.x + (k-2)*.04f*p.y,ms=j*(10L+k))
                        })
                }
                val single = row(20f,10)
                val input = row(20f+120*scale,0) + single
                val raw = Tasks.await(client.recognize(Cursive.ink(input)),30,TimeUnit.SECONDS)
                    .candidates.firstOrNull()?.text.orEmpty()
                val target = "$expected\n$expected"
                val lines = folio.ink.HandwritingLines.split(input)
                assertEquals(2,lines.size)
                val readings = lines.map { Cursive.readLine(client,it) }
                if (readings.first().firstOrNull()?.equals(expected,true)==true) correctSingles++
                val best = folio.ink.HandwritingLines.alternatives(readings).firstOrNull().orEmpty()
                if (raw.trim().equals(target,true)) old++
                if (best.equals(target,true)) current++
            }
            android.util.Log.i("FolioFixture","$tag six layouts, single=$correctSingles, two-line old=$old new=$current")
            assertTrue("Lost line recognition for $tag",current >= old && current > 0)
        }
    }
}
