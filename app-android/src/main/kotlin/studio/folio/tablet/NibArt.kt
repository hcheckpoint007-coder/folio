package studio.folio.tablet

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.Shader
import androidx.core.graphics.ColorUtils.blendARGB
import androidx.core.graphics.PathParser

/** A drawable placement. Animated controls blend two of these, settled ones use the end value exactly. */
internal class NibPose {
    var x = 0f
    var y = 0f
    var turn = 0f
    var mirror = false
    var unit = 0f
    var depth = 0f
    var scale = 1f
    var footing = 0f
    /** Turns the lasso loop on its own, so it stays level when the tools lie on their side. */
    var loop = 0f

    fun set(from: NibPose) {
        x = from.x; y = from.y; turn = from.turn; mirror = from.mirror
        unit = from.unit; depth = from.depth; scale = from.scale; footing = from.footing; loop = from.loop
    }

    /** The parts that move, in one fixed order. */
    fun write(to: DoubleArray) { to[0] = x.toDouble(); to[1] = y.toDouble(); to[2] = turn.toDouble(); to[3] = unit.toDouble(); to[4] = depth.toDouble(); to[5] = scale.toDouble(); to[6] = footing.toDouble(); to[7] = loop.toDouble() }
    fun read(from: DoubleArray) { x = from[0].toFloat(); y = from[1].toFloat(); turn = from[2].toFloat(); unit = from[3].toFloat(); depth = from[4].toFloat(); scale = from[5].toFloat(); footing = from[6].toFloat(); loop = from[7].toFloat() }
    /** This pose as a goal, through the shorter arc, so that an upright tool never spins past its dock. */
    fun aim(s: folio.motion.Springs) { write(s.goal); s.goal[2] = s.at[2] + ((s.goal[2] - s.at[2] + 540.0).mod(360.0)) - 180.0 }
    companion object { const val PARTS = 8 }
}

// Artwork starts at the tip (0, 0). Barrels extend past the lip so lifting
// a selected tool or docking it on a shorter rail just changes the crop.
internal class NibArt(val index: Int, val color: Int, val dark: Boolean) {
    // A highlighter's felt is brighter than the translucent mark it leaves.
    private val ink = (color or Color.BLACK).let { if (index == 2) vivid(it) else it }
    private val layers = ArrayList<Pair<Path, Paint>>()
    private val outline = if (dark) 0x48ffffff else 0x5a3c403e
    private val satin = // Satin metal with its own shadow side, so that a barrel stands out from the light shelf.
        intArrayOf(0xa8aba8, 0xb8bab6, 0xd5d6d1, 0xedede8, 0xf8f8f4, 0xf3f3ee, 0xdfe0da, 0xbfc1bc, 0x9c9f9b)
    // The selected tool stands in a clear ring with a raised bar inside it.
    private val selectedFoot = Path().apply {
        addRoundRect(-38f, -20.5f, 38f, -1.5f, 9.5f, 9.5f, Path.Direction.CW)
    }
    private val footBar = Path().apply {
        addRoundRect(-32f, -14.4f, 32f, -7.2f, 3.6f, 3.6f, Path.Direction.CW)
    }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f
    }
    private val rimTint = if (dark) 0x9ce8e9ee.toInt() else 0xf2ffffff.toInt()
    private val footGlass = if (dark) 0x3affffff else 0x62ffffff
    private val foot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barShade = LinearGradient(0f, -14.4f, 0f, -7.2f,
        if (dark) intArrayOf(0xff8d8f95.toInt(), 0xffd7d8dc.toInt(), 0xff85878d.toInt())
        else intArrayOf(0xffa9aca9.toInt(), 0xfff1f1ec.toInt(), 0xff9c9f9b.toInt()),
        floatArrayOf(0f, .46f, 1f), Shader.TileMode.CLAMP)
    private var loopAt = -1

    init {
        when (index) {
            0 -> fine()
            1 -> monoline()
            2 -> marker()
            3 -> eraser()
            4 -> lasso()
            5 -> ruler()
            6 -> pencil()
        }
    }

    /**
     * Where the artwork sits inside a control, in control pixels.
     * [lift] is 0 at rest and 1 when selected. A press can settle between them.
     */
    fun place(width: Float, height: Float, side: String, lift: Float, pose: NibPose, cap: Float = Float.MAX_VALUE) = pose.apply {
        val edge = side == "left" || side == "right"
        val mini = side == "mini"
        // [cap] limits the art scale in compact docks, so the visible nib stays
        // about 30 to 38dp while its control keeps a full 48dp target.
        unit = when {
            mini -> minOf(width, height) / 102f
            edge -> minOf(width / 123f, height / 53f, cap)
            else -> minOf(width / 70f, height / 174f, cap)
        }
        x = when (side) { "left" -> 0f; "right" -> width; else -> width / 2 }
        y = when (side) {
            "left", "right" -> height / 2 + height * railOffset[index]
            "top" -> unit * 5
            "mini" -> height
            else -> height - unit * 5
        }
        turn = when (side) { "left" -> 90f; "right" -> -90f; "top" -> 180f; else -> 0f }
        mirror = side == "top"
        depth = when {
            mini -> if (index in 3..5) 85f else 97f
            edge -> railDepth[index] + 10f * lift
            else -> trayDepth[index] + 23f * lift
        }
        scale = when {
            mini -> .91f
            edge -> railScale[index]
            else -> 1f
        }
        footing = if (edge || mini) 0f else lift.coerceIn(0f, 1f)
        loop = if (edge) -45f else 0f
    }

    fun draw(canvas: Canvas, pose: NibPose) {
        if (pose.unit <= 0) return
        canvas.save()
        canvas.translate(pose.x, pose.y)
        canvas.rotate(pose.turn)
        canvas.scale(if (pose.mirror) -pose.unit else pose.unit, pose.unit)
        canvas.clipRect(-51f, -174f, 51f, 0f)
        canvas.translate(0f, -pose.depth)
        canvas.scale(pose.scale, pose.scale)
        for (i in layers.indices) {
            val (path, paint) = layers[i]
            if (i == loopAt && pose.loop != 0f) {
                canvas.save()
                canvas.rotate(pose.loop, 0f, 18f)
                canvas.drawPath(path, paint)
                canvas.restore()
            } else canvas.drawPath(path, paint)
        }
        if (pose.footing > 0f) {
            canvas.translate(0f, pose.depth / pose.scale)
            fun faded(tint: Int) = (tint and 0xffffff) or (((tint ushr 24) * pose.footing).toInt() shl 24)
            rim.color = faded(0x14000000)
            rim.strokeWidth = 5f
            canvas.drawPath(selectedFoot, rim)
            foot.shader = null
            foot.color = faded(footGlass)
            canvas.drawPath(selectedFoot, foot)
            rim.color = faded(rimTint)
            rim.strokeWidth = 2.6f
            canvas.drawPath(selectedFoot, rim)
            foot.shader = barShade
            foot.alpha = (pose.footing * 235).toInt()
            canvas.drawPath(footBar, foot)
        }
        canvas.restore()
    }

    private fun layer(path: Path, tint: Int = Color.WHITE, line: Float = 0f, shader: Shader? = null): Paint {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            this.shader = shader
            if (line > 0) {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                strokeWidth = line
            }
        }
        layers += path to paint
        return paint
    }

    private fun shape(data: String) = PathParser.createPathFromPathData(data)

    private fun gloss(radius: Float, vararg colors: Int) =
        LinearGradient(-radius, 0f, radius, 0f, IntArray(colors.size) { colors[it] or Color.BLACK },
            null, Shader.TileMode.CLAMP)

    /**
     * The soft contact shadow on both sides of a straight body, fading out above [top].
     * One gradient quad has no visible steps and costs less than stacked strokes.
     */
    private fun contact(radius: Float, top: Float, depth: Int = 0x1c) {
        val reach = 12f
        val far = radius + reach
        val stops = floatArrayOf(0f, .34f, .66f, 1f)
        val tones = intArrayOf(0, depth * 14 / 100, depth * 48 / 100, depth)
        val at = FloatArray(8) { i ->
            val k = if (i < 4) -far + stops[i] * reach else radius + (1f - stops[7 - i]) * reach
            (k + far) / (2 * far)
        }
        val across = LinearGradient(-far, 0f, far, 0f,
            IntArray(8) { i -> (tones[if (i < 4) i else 7 - i] shl 24) or 0x0e0c0a }, at, Shader.TileMode.CLAMP)
        val along = LinearGradient(0f, top - 16f, 0f, top + 30f, 0, Color.BLACK, Shader.TileMode.CLAMP)
        layer(Path().apply { addRect(-far, top - 16f, far, 174f, Path.Direction.CW) },
            shader = ComposeShader(across, along, PorterDuff.Mode.DST_IN))
    }

    private fun barrel(path: Path, radius: Float, top: Float) {
        contact(radius, top)
        layer(path, shader = gloss(radius, *satin))
        layer(path, outline, .75f)
    }

    private fun point() {
        val tip = shape("M-4.3 16L-1.1 1Q0 -1 1.1 1L4.3 16Z")
        layer(tip, shader = gloss(4.3f, ink, ink, blendARGB(ink, Color.WHITE, .31f), ink, ink))
        layer(tip, outline, .6f)
    }

    private fun band(radius: Float, y: Float, height: Float) {
        val shade = blendARGB(ink, Color.BLACK, .14f)
        val light = blendARGB(ink, Color.WHITE, if (index == 2) .16f else .14f)
        val strip = Path().apply { addRect(-radius, y, radius, y + height, Path.Direction.CW) }
        layer(strip, shader = gloss(radius, shade, ink, light, light, shade))
        layer(strip, outline, .5f)
    }

    private fun fine() {
        barrel(shape("M-15.7 166V65Q-15.7 57 -13 48L-4.2 15H4.2L13 48Q15.7 57 15.7 65V166Z"), 15.7f, 44f)
        layer(shape("M-14.8 60L-4.2 15H4.2L14.8 60Z"), shader =
            LinearGradient(0f, 15f, 0f, 60f, 0x2e868686, 0x00868686, Shader.TileMode.CLAMP))
        point()
        band(15.7f, 63.4f, 6.8f)
    }

    private fun monoline() {
        barrel(shape("M-16 166V67Q-16 64 -13.4 63C-13.4 52 -9.4 45 -7 23H7C9.4 45 13.4 52 13.4 63Q16 64 16 67V166Z"), 16f, 62f)
        layer(shape("M-13.4 63C-13.4 52 -9.4 45 -7 23H7C9.4 45 13.4 52 13.4 63Z"), shader = gloss(13.4f, *satin))
        layer(shape("M-13.4 63.4H13.4"), 0x2c6f6f6f, 1f)
        layer(shape("M-14 64.8H14"), 0xb0ffffff.toInt(), 1.1f)
        layer(shape("M-5 23V16H5V23Z"), shader = gloss(5f, 0xb3b3b3, 0xf7f7f7, 0xbababa, 0x969696))
        val point = shape("M-4 16L-1 1Q0 -1 1 1L4 16Z")
        layer(point, shader = gloss(4f, 0xbbbbbb, 0xeeeeee, 0xaaaaaa))
        layer(point, 0x40606060, .6f)
        // Silver like the rest of the nib, with just enough of its ink to tell it apart.
        layer(shape("M-1.5 5L-.8 1Q0 -.4 .8 1L1.5 5Z"), blendARGB(ink, 0xff8f8f8f.toInt(), .45f))
    }

    private fun marker() {
        barrel(shape("M-20 166V61C-20 51 -11.5 47 -11.5 35V23Q-11.5 19 -9 19H9Q11.5 19 11.5 23V35C11.5 47 20 51 20 61V166Z"), 20f, 58f)
        layer(shape("M-11.5 35V21L-9 19H9L11.5 21V35C11.5 47 20 51 20 61H-20C-20 51 -11.5 47 -11.5 35Z"),
            shader = gloss(16f, *satin))
        val felt = shape("M-9 19V8Q-9 6 -7 5.5L6 0.5Q9 -1 9 2V19Z")
        layer(felt, shader = gloss(9f, blendARGB(ink, Color.BLACK, .11f), ink, ink, blendARGB(ink, Color.WHITE, .17f), ink))
        layer(felt, shader = LinearGradient(0f, 2f, 0f, 19f, 0x4affffff, 0x0d000000, Shader.TileMode.CLAMP))
        layer(felt, outline, .8f)
        layer(shape("M-7 6L7 1"), 0x55ffffff, 1.3f)
        band(20f, 66f, 12.5f)
    }

    private fun eraser() {
        barrel(shape("M-22.5 166V32Q-22.5 28 -20 28H20Q22.5 28 22.5 32V166Z"), 22.5f, 34f)
        val rubber = shape("M-21 31V11C-21 2 -14 0 0 0C14 0 21 2 21 11V31Z")
        layer(rubber, shader = gloss(21f, 0xe3acad, 0xf0bcbc, 0xf9cecc, 0xefc1c0, 0xce9a9b))
        layer(rubber, shader = LinearGradient(0f, 0f, 0f, 30f,
            intArrayOf(0x48ffffff, 0x00ffffff, 0x00ffffff, 0x28984b48), null, Shader.TileMode.CLAMP))
        layer(shape("M-17 6Q-14 2 -3 2"), 0x72ffffff, 1.6f)
        val ferrule = shape("M-22.5 56V32Q-22.5 30 -20.5 29Q0 24 20.5 29Q22.5 30 22.5 32V56Q0 54 -22.5 56Z")
        layer(ferrule, shader = gloss(22.5f, 0x9a9a9a, 0xdedede, 0xc9c9c9, 0xfcfcfc, 0xebebeb,
            0xd8d8d8, 0xb9b9b9, 0xa2a2a2, 0xdcdcdc, 0xa6a6a6))
        // Four raised rings. Each has a soft trough and one bright crest.
        repeat(4) {
            val y = 35.5f + it * 5.6f
            val seam = Path().apply { moveTo(-22f, y); quadTo(0f, y - 2.6f, 22f, y) }
            layer(seam, 0x24000000, 2.8f)
            layer(seam, 0x30000000, 1f)
            layer(Path(seam).apply { offset(0f, 2.1f) }, 0x8cffffff.toInt(), 1.5f)
        }
        layer(ferrule, outline, .7f)
    }

    private fun lasso() {
        val thread = if (dark) Color.WHITE else Color.BLACK
        val loop = shape("M-21 31C-29 13 8 -10 20 5C32 24 -8 54 -21 31Z")
        loopAt = layers.size
        layer(loop, thread, 1.9f).pathEffect = DashPathEffect(floatArrayOf(6.3f, 7f), 1f)
        barrel(shape("M-3.5 166V68L-2 56H2L3.5 68V166Z"), 3.5f, 74f)
        layer(shape("M-3.5 69L-2 55H2L3.5 69Z"), shader = gloss(3.5f, 0xaaaaaa, 0xd1d1d1, 0x9c9c9c))
        layer(shape("M0 55V49"), thread, 2.2f)
    }

    private fun ruler() {
        val panel = shape("M-26.5 166V4Q-26.5 0 -22.5 0H22.5Q26.5 0 26.5 4V166Z")
        contact(26.5f, 6f, if (dark) 0x16 else 0x10)
        // Clear plastic: light enters along one long edge and gathers at the other.
        val glass = if (dark) intArrayOf(0x5ea6abb4, 0x30757b84, 0x24757b84, 0x48999ea8)
            else intArrayOf(0xa8f9f9f9.toInt(), 0x9aeeeeee.toInt(), 0x92e9e9e9.toInt(), 0xb4f4f4f4.toInt())
        layer(panel, shader = LinearGradient(-26.5f, 0f, 26.5f, 0f, glass, floatArrayOf(0f, .18f, .78f, 1f), Shader.TileMode.CLAMP))
        layer(panel, if (dark) outline else 0x1f3c3c3c, 1.1f)
        val light = if (dark) 0x66ffffff else 0xd8ffffff.toInt()
        layer(shape("M-25 166V4Q-25 1.5 -22.5 1.5H22.5"), light, 1.4f)
        val ticks = Path()
        repeat(29) {
            val y = 4.5f + it * 5.8f
            val length = when (it % 8) { 0 -> 16f; 4 -> 9f; else -> 5.2f }
            ticks.moveTo(26f - length, y)
            ticks.lineTo(26f, y)
        }
        layer(ticks, if (dark) 0xbaffffff.toInt() else 0x780e0e0e, .95f)
    }

    private fun pencil() {
        val wood = shape("M-15.5 60L-4 15H4L15.5 60Z")
        layer(wood, shader = gloss(15.5f, 0xe6c59f, 0xd7b288, 0xe9c699, 0xf7dab2, 0xffeace, 0xecc598))
        layer(shape("M-12 57L-3 24L-7 58M-4 53L0 17L0 36M5 54L3 27L9 56"), 0x30fff9dd)
        layer(shape("M-9 50L-6 38M-3 55L-1 42M8 48L7 43M11 55L8 41"), 0x29b28256, .8f)
        barrel(shape("M-15.5 166V58Q-13 55 -9 59Q-5 55 0 59Q5 55 9 59Q13 55 15.5 58V166Z"), 15.5f, 62f)
        point()
    }

    private companion object {
        fun vivid(color: Int): Int {
            val hsv = FloatArray(3)
            Color.colorToHSV(color, hsv)
            hsv[1] = minOf(1f, hsv[1] * 1.13f)
            hsv[2] += (1f - hsv[2]) * .75f
            return Color.HSVToColor(hsv)
        }
        val trayDepth = floatArrayOf(120f, 118f, 121f, 104f, 99f, 115f, 119f)
        // Align the smaller rail profiles optically without moving their touch bounds.
        val railOffset = floatArrayOf(-.03f, 0f, 0f, .04f, .07f, .07f, .145f)
        val railDepth = floatArrayOf(89f, 98f, 89f, 81f, 89f, 110f, 99f)
        val railScale = floatArrayOf(.94f, .94f, .84f, .79f, .8f, .76f, .94f)
    }
}
