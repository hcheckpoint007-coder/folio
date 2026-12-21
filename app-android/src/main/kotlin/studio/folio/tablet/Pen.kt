package studio.folio.tablet

import android.graphics.Matrix
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.Brush
import androidx.ink.brush.InputToolType
import androidx.ink.brush.StockBrushes
import androidx.ink.geometry.AffineTransform
import androidx.ink.geometry.MutableVec
import androidx.ink.geometry.Vec
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.StrokeInput
import androidx.ink.strokes.Stroke as InkStroke
import folio.Point
import folio.Kind
import folio.Sample
import folio.Stroke
import folio.Tool
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.pow

internal enum class Mode { WRITE, RULER, ERASE, CUT, LASSO, EXCERPT, PAN }
internal enum class PaperTone { AUTO, WHITE, IVORY, DARK }
internal enum class PaperRule { AUTO, PLAIN, RULED, GRID, DOTS }
internal data class Preset(val tool: Tool, val color: Int, val width: Float)
internal class PenSettings {
    var preset = Preset(Tool.FOUNTAIN, folio.design.Inks.presets[1], 2.4f)
    var mode = Mode.WRITE
    var finger = false
    var barrel = true
    var partialBarrel = false
    var gamma = .65f
    var night = false
    var paperTone = PaperTone.AUTO
    var paperRule = PaperRule.AUTO
    var ruleSpacing = 24

    fun darkPaper(kind: Kind) = kind != Kind.PDF &&
        (paperTone == PaperTone.DARK || paperTone == PaperTone.AUTO && night)

    fun paperColor(kind: Kind): Int = when {
        kind == Kind.PDF || paperTone == PaperTone.WHITE -> 0xffffffff.toInt()
        // A paper someone chose by name looks as it did. Only the one that follows the appearance follows the palette.
        paperTone == PaperTone.DARK -> 0xff1d201f.toInt()
        paperTone == PaperTone.IVORY -> 0xfffcfbf8.toInt()
        else -> folio.design.Token.PAPER.of(night)
    }
}

// Match the direction expected by Ink. Store original Android radians and uncalibrated
// pressure in the file so changing the display or calibration cannot destroy raw input.
private fun Sample.toInk(stylus: Boolean, gamma: Float, cm: Float): StrokeInput = StrokeInput().also {
    it.update(
        x, y, ms, if (stylus) InputToolType.STYLUS else InputToolType.TOUCH,
        strokeUnitLengthCm = cm,
        pressure = pressure?.coerceIn(0f, 1f)?.pow(gamma) ?: StrokeInput.NO_PRESSURE,
        tiltRadians = tilt?.coerceIn(0f, PI.toFloat() / 2) ?: StrokeInput.NO_TILT,
        orientationRadians = orientation?.let { a -> (a + 2.5f * PI.toFloat()).mod(2f * PI.toFloat()) }
            ?: StrokeInput.NO_ORIENTATION
    )
}

private fun createBrush(tool: Tool, color: Int, width: Float, night: Boolean): Brush = Brush.createWithColorIntArgb(
    if (tool == Tool.FOUNTAIN || tool == Tool.PENCIL) StockBrushes.pressurePen() else StockBrushes.marker(),
    displayColor(color, night), width, min(.075f, width / 4)
)

private fun InkStroke.outlines(): List<List<Point>> = buildList {
    val v = MutableVec()
    for (group in 0 until shape.getRenderGroupCount()) {
        for (loop in 0 until shape.getOutlineCount(group)) {
            val count = shape.getOutlineVertexCount(group, loop)
            if (count < 3) continue
            add(List(count) { i ->
                shape.populateOutlinePosition(group, loop, i, v)
                Point(v.x, v.y)
            })
        }
    }
}

// A brush depends on the preset and appearance, never on the input batch.
// Reuse the immutable native brush across adjacent strokes on one page.
internal class PageBrush {
    private var prior: Preset? = null
    private var dark = false
    private var brush: Brush? = null

    fun get(preset: Preset, night: Boolean): Brush {
        brush?.let { if (prior == preset && dark == night) return it }
        return createBrush(preset.tool, preset.color, preset.width, night).also {
            prior = preset
            dark = night
            brush = it
        }
    }
}

internal fun Stroke.withOutline(gamma: Float = .65f): Stroke {
    if (samples.isEmpty() || tool == Tool.HIGHLIGHTER) return this
    return try {
        val batch = MutableStrokeInputBatch()
        for (s in samples) batch.add(s.toInk(true, gamma, StrokeInput.NO_STROKE_UNIT_LENGTH))
        copy(outlines = InkStroke(createBrush(tool, color, width, false), batch).outlines())
    } catch (_: IllegalArgumentException) {
        this // Nonuniform imported axes still retain a fully editable centerline.
    }
}

/**
 * AndroidX Ink 1.0 starts two pairs of its geometry classes in halves that wait for each other:
 * Vec with ImmutableVec, and AffineTransform with ImmutableAffineTransform. When the first stroke
 * of a session reaches the page and the live layer's drawing thread in the same instant, each
 * thread holds one half and the app freezes. Starting both pairs here, on one thread, before any
 * stroke exists, leaves nothing to wait for.
 */
internal object InkGeometry {
    private val started: List<Any> = listOf(Vec.ORIGIN, AffineTransform.IDENTITY)
    fun start() = started.size
}

/**
 * AndroidX hands strokes to the page the moment none is still being drawn, and then holds the next
 * group back for half a second. Handwriting is bursts of short strokes, so that would be several
 * hand-overs to a word and a wait whenever the page needs the last strokes at once. One stroke
 * that draws nothing, far off the paper, and is not finished until the page says so keeps a burst
 * together on the live layer. Every real stroke is still finished the moment the pen lifts.
 */
internal class LiveHold(private val wet: InProgressStrokesView) {
    private val brush = Brush.createWithColorIntArgb(StockBrushes.marker(), 0, 1f, .25f)
    private val place = Matrix()
    private var id: InProgressStrokeId? = null
    val held get() = id != null

    fun begin() {
        if (id != null) return
        id = wet.startStroke(StrokeInput().also { it.update(-4096f, -4096f, 0L, InputToolType.STYLUS) }, brush, place)
    }
    /** Lets the live layer hand over what it has. */
    fun end() {
        id?.let { wet.cancelStroke(it) }
        id = null
    }
    /** The live layer is not to be called. It is told with everything else when the screen is back. */
    fun forget() { id = null }
}

/**
 * Keep the durable path independent of asynchronous surface handoff. Real samples feed
 * the authoring view and an identical batch. The second batch finalizes on ACTION_UP,
 * even when the app pauses before the next frame. No prediction data enters either.
 */
internal class LiveStroke(
    private val wet: InProgressStrokesView,
    val stroke: Stroke,
    private val transform: Matrix,
    private val stylus: Boolean,
    private val gamma: Float,
    private val cm: Float,
    private val brush: Brush
) {
    private val batch = MutableStrokeInputBatch()
    private val packet = MutableStrokeInputBatch()
    private val raw = ArrayList<Sample>()
    var wetId: InProgressStrokeId? = null
        private set

    fun add(input: Sample, final: Boolean = false) {
        val prev = raw.lastOrNull()
        val repeated = prev != null && prev.x == input.x && prev.y == input.y && prev.ms == input.ms
        if (repeated && !final) return
        val sample = if (repeated) input.copy(ms = input.ms + 1) else input
        val next = sample.toInk(stylus, gamma, cm)
        batch.add(next)
        if (!repeated) raw.add(input)
        val id = wetId
        if (id == null) {
            wetId = wet.startStroke(next, brush, transform)
        } else if (final) {
            flush()
            wet.finishStroke(next, id)
        } else packet.add(next)
    }

    fun flush() {
        if (packet.size > 0) {
            wet.addToStroke(packet, requireNotNull(wetId))
            packet.clear()
        }
    }

    fun cancel() { wetId?.let { wet.cancelStroke(it) } }

    // A barrel-button press ends the segment at its last real point. The
    // duplicate end event is only for AndroidX and never enters raw samples.
    fun finishSegment() = add(raw.last(), final = true)

    fun finished(): Stroke {
        val paths = try { InkStroke(brush, batch).outlines() } catch (_: IllegalArgumentException) { emptyList() }
        return stroke.copy(samples = raw.toList(), outlines = paths)
    }
}
