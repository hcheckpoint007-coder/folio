package studio.folio.tablet

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Rect
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import androidx.core.view.ViewCompat
import folio.Doc
import folio.Kind
import folio.Sample
import folio.Stroke
import folio.Tool
import kotlin.math.roundToInt
import kotlin.math.sin

internal fun MainActivity.dismissInspector(): Boolean {
    val inks = quickInks; if (inks != null) { inks.leave(); if (inspector == null) return true }
    val window = inspector ?: return false
    // It is closed from here on, also while it is still seen going.
    inspector = null; inspectorAnchor = null
    window.dismiss()
    return true
}

internal fun MainActivity.recentInks() =
    prefs.getString("recentInks", null).orEmpty().split(',').mapNotNull { it.toIntOrNull() }

internal fun MainActivity.rememberInk(color: Int) {
    val colors = (listOf(color or Color.BLACK) + recentInks()).distinct().take(4)
    prefs.edit { putString("recentInks", colors.joinToString(",")) }
}

private fun View.boundsInWindow(): Rect {
    val p = IntArray(2)
    getLocationInWindow(p)
    return Rect(p[0], p[1], p[0] + width, p[1] + height)
}

// The interceptor handles only ACTION_OUTSIDE. Actual clicks stay with buttons.
// The quick view picks a width or color with no second ink surface. The test pad,
// exact sliders, pressure, reset and custom colors live under Advanced.
@android.annotation.SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.inspectNib(anchor: View, index: Int, widthOnly: Boolean = false,
                                     advanced: Boolean = false, toggle: Boolean = true) {
    val same = inspector?.contentView?.tag == anchor.tag
    if (dismissInspector() && same && toggle || !anchor.isAttachedToWindow) return
    val quick = !advanced && !widthOnly && index >= 0
    val fontScale = resources.configuration.fontScale

    val controls = column().apply {
        // Quick: 12dp around four rows. The Advanced row's 48dp target reaches 4dp
        // into the bottom padding, so the panel is 208dp at normal text size.
        if (quick) setPadding(dp(12), dp(12), dp(12), dp(4)) else setPadding(dp(12), dp(4), dp(12), dp(8))
    }
    if (index < 0) {
        controls.mount(inspectorTitle("Eraser"), FILL)
        for ((mode, name) in listOf(Mode.ERASE to "Whole stroke", Mode.CUT to "Partial stroke")) {
            controls.mount(button(name, settings.mode == mode) {
                dismissInspector()
                chooseMode(mode)
            }, FILL)
        }
    } else brushControls(controls, index, widthOnly, quick) { deeper ->
        inspectNib(anchor, index, widthOnly, advanced = deeper, toggle = false)
    }

    val page = panel.boundsInWindow().apply { right -= leaf.overRight }
    val target = anchor.boundsInWindow()
    val gap = dp(8)
    page.inset(gap, gap)
    // Large text widens the quick view instead of clipping. Taller content scrolls.
    val wide = when {
        index < 0 -> 232
        quick -> (QUICK_WIDTH * fontScale.coerceIn(1f, 1.6f)).roundToInt()
        fontScale > 1.35f -> 446
        else -> 328
    }
    val width = minOf(page.width(), dp(wide))
    if (width <= 0 || page.height() <= 0) return
    val scroll = object : ScrollView(this) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode != KeyEvent.KEYCODE_ESCAPE) return super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_UP) dismissInspector()
            return true
        }
    }.apply {
        tag = anchor.tag
        background = round(colors.surface, 20, colors.rule)
        clipToOutline = true
        addView(controls)
        isFocusable = true
    }
    scroll.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(page.height(), View.MeasureSpec.AT_MOST))
    val side = shelf?.let { it.height > it.width } == true
    val right = target.right + gap + dp(4)
    val left = target.left - gap - dp(4) - width
    val below = target.bottom + gap
    val above = target.top - gap
    val constrained = page.width() < dp(515)
    val beside = !constrained && side && (left >= page.left || right + width <= page.right)
    val down = page.bottom - below >= above - page.top
    val space = if (down) page.bottom - below else above - page.top
    val height = if (beside || space < dp(132)) scroll.measuredHeight else minOf(scroll.measuredHeight, space)
    // Stay attached to the tool, and among the positions that do, cover the least recent ink.
    val written = sheet.recentBounds()?.let { ink ->
        val at = sheet.boundsInWindow()
        Rect(at.left + ink.left.toInt(), at.top + ink.top.toInt(), at.left + ink.right.toInt(), at.top + ink.bottom.toInt())
    }
    fun covered(left: Int, top: Int): Int {
        val box = Rect(left, top, left + width, top + height)
        return if (written == null || !box.intersect(written)) 0 else box.width() * box.height()
    }
    val hold = dp(28)
    val rows = when {
        constrained && down -> listOf(page.bottom - height)
        beside -> listOf(target.centerY() - height / 2, target.centerY() - hold, target.centerY() + hold - height)
        down -> listOf(below)
        else -> listOf(above - height)
    }.map { it.coerceIn(page.top, page.bottom - height) }
    val hand = if (prefs.getBoolean("leftHand", false)) -1 else 1
    val columns = when {
        constrained -> listOf(page.centerX() - width / 2)
        beside -> listOf(if (left >= page.left) left else right)
        else -> listOf(target.centerX() + hand * dp(52) - width / 2, target.centerX() - hold, target.centerX() + hold - width)
    }.map { it.coerceIn(page.left, page.right - width) }
    val (x, y) = columns.flatMap { x -> rows.map { y -> x to y } }.minBy { (x, y) -> covered(x, y) }

    val popup = Popover(this, scroll, width, height, Rect(target)).apply {
        // Between the short and the long form only the content changes.
        still = !toggle
        setBackgroundDrawable(round(colors.surface, 20))
        elevation = dp(8).toFloat()
        isOutsideTouchable = true
        setTouchModal(false)
        // The activity handles the real down, including the anchor's
        // own toggle. Never close twice for the same pointer.
        setTouchInterceptor { _, e -> e.actionMasked == MotionEvent.ACTION_OUTSIDE }
        setOnDismissListener {
            if (inspector === this) {
                inspector = null
                inspectorAnchor = null
            }
        }
    }
    inspectorAnchor = anchor
    inspector = popup
    val start = if (panel.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        window.decorView.width - x - width else x
    popup.showAtLocation(panel, Gravity.TOP or Gravity.START, start, y)
}

internal const val QUICK_WIDTH = 272

private fun MainActivity.inspectorTitle(name: String, back: (() -> Unit)? = null) = row().apply {
    if (back != null) mount(icon(Icon.PREV) { back() }.apply {
        contentDescription = "Back to quick pen settings"
        tooltipText = contentDescription
    }, dp(48), dp(48))
    mount(label(name, 17).apply {
        setPadding(dp(6), 0, 0, 0)
        isAccessibilityHeading = true
    }, 0, WRAP, 1f)
    mount(icon(Icon.CLOSE) { dismissInspector() }, dp(48), dp(48))
}

private fun MainActivity.range(name: String, limit: Int, value: Int, change: (Int) -> Unit) =
    SeekBar(this).apply {
        contentDescription = name
        max = limit
        progress = value
        keyProgressIncrement = 1
        thumbTintList = ColorStateList.valueOf(colors.accent)
        progressTintList = thumbTintList
        progressBackgroundTintList = ColorStateList.valueOf(colors.soft)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, n: Int, user: Boolean) {
                if (user) change(n)
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
    }

// A selected preset shows a ring or bar as well as a tint, so the choice survives
// color blindness, glare and grayscale.
@android.annotation.SuppressLint("ViewConstructor")
private class Choice(host: MainActivity, private val art: Choice.(Canvas, Paint) -> Unit) : View(host) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val mark = host.colors.ink
    val density = resources.displayMetrics.density
    override fun onDraw(c: Canvas) = art(c, paint)
    override fun getAccessibilityClassName(): CharSequence = android.widget.Button::class.java.name
}

private fun MainActivity.brushControls(box: LinearLayout, index: Int, widthOnly: Boolean, quick: Boolean,
                                       open: (advanced: Boolean) -> Unit) {
    var nib = favorite(index)
    val title = when (nib.tool) {
        Tool.FOUNTAIN -> "Fountain pen"
        Tool.HIGHLIGHTER -> "Highlighter"
        Tool.PEN -> "Fine pen"
        Tool.PENCIL -> "Pencil"
    }
    val highlight = nib.tool == Tool.HIGHLIGHTER
    val test = PenSettings().apply {
        finger = true
        preset = nib
        gamma = settings.gamma
        night = settings.night
        paperTone = if (doc.kind == Kind.PDF) PaperTone.WHITE else settings.paperTone
    }
    val sample = BrushSample(this, test, slim = quick)
    var scratch = Doc(kind = Kind.CANVAS)
    // Only Advanced creates the temporary pressure test pad.
    val pad = if (quick) null else InkPage(this, test).apply {
        calibration = true
        show(scratch, 0)
        onEdit = { scratch = it; show(it, 0) }
        onContact = { sample.visibility = View.INVISIBLE }
    }
    fun reading(name: String): Pair<LinearLayout, TextView> {
        val value = label("", 14, colors.ink).apply {
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            // The slider speaks this value as its own state.
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val line = row().apply {
            minimumHeight = dp(32)
            setPadding(dp(6), 0, dp(12), 0)
            mount(label(name, 14, colors.soft).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, 0, WRAP, 1f)
            mount(value)
        }
        return line to value
    }
    val (sizeLine, size) = reading("Exact width")
    val (shadeLine, shade) = reading("Opacity")
    var shadeSlider: SeekBar? = null
    var slider: SeekBar? = null
    var custom: View? = null
    val widths = linkedMapOf<Float, View>()
    val swatches = linkedMapOf<Int, View>()
    fun refresh() {
        size.text = getString(R.string.width_units, nib.width)
        slider?.let {
            ViewCompat.setStateDescription(it, size.text)
            it.progress = (nib.width * 10).roundToInt() - 5
        }
        shade.text = getString(R.string.pen_percent, ((nib.color ushr 24) * 100f / 255).roundToInt())
        shadeSlider?.let {
            ViewCompat.setStateDescription(it, shade.text)
            it.progress = (nib.color ushr 24) - 12
        }
        widths.forEach { (weight, view) -> view.isSelected = nib.width == weight; view.invalidate() }
        swatches.forEach { (rgb, view) -> view.isSelected = (nib.color or Color.BLACK) == rgb }
        custom?.let { it.isSelected = (nib.color or Color.BLACK) !in swatches.keys; it.invalidate() }
        test.preset = nib
        if (scratch.strokes.isNotEmpty()) {
            scratch = scratch.copy(strokes = emptyList())
            pad?.show(scratch, 0)
        }
        sample.visibility = View.VISIBLE
        sample.refresh()
    }
    fun applyPreset(value: Preset) {
        if (nib.color != value.color) rememberInk(value.color)
        nib = value
        prefs.edit {
            putString("tool$index", nib.tool.name)
            putInt("color$index", nib.color)
            putFloat("width$index", nib.width)
        }
        if (prefs.getInt("favorite", 0) == index) settings.preset = nib
        penShelf()
        refresh()
    }
    fun recolor(ink: Int) = applyPreset(nib.copy(color = (nib.color and Color.BLACK) or (ink and 0xffffff)))
    fun samplePaper() = FrameLayout(this).apply {
        background = round(test.paperColor(Kind.CANVAS), if (quick) 8 else 10, colors.rule)
        clipToOutline = true
        pad?.let { addView(it, FILL, FILL) }
        addView(sample, FILL, FILL)
    }
    if (quick) {
        // Header: tool name, a slim live sample, the width in points, close.
        val roomy = resources.configuration.fontScale <= 1.15f
        val name = label(title, 15).apply {
            isAccessibilityHeading = true
            setPadding(dp(4), 0, dp(8), 0)
            if (roomy) trimLine()
        }
        sizeLine.removeView(size)
        size.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        size.setPadding(dp(8), 0, dp(4), 0)
        sample.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val close = icon(Icon.CLOSE) { dismissInspector() }
        if (roomy) box.mount(row().apply {
            minimumHeight = dp(48)
            mount(name)
            mount(samplePaper(), 0, dp(30), 1f)
            mount(size)
            mount(close, dp(48), dp(48))
        }, FILL)
        else {
            // Large text reflows to two lines rather than clipping the name or the value.
            box.mount(row().apply { mount(name, 0, WRAP, 1f); mount(close, dp(48), dp(48)) }, FILL)
            box.mount(row().apply {
                minimumHeight = dp(48)
                mount(samplePaper(), 0, dp(34), 1f)
                mount(size)
            }, FILL)
        }
    } else {
        box.mount(inspectorTitle(if (widthOnly) title else "$title · Advanced",
            if (widthOnly) null else ({ open(false) })), FILL)
        box.mount(samplePaper(), FILL, dp(76))
        box.mount(row().apply {
            setPadding(dp(6), 0, 0, 0)
            mount(label("Test pad · write above, nothing is saved", 13, colors.soft), 0, WRAP, 1f)
            mount(button("Clear") { refresh() }.apply { contentDescription = "Clear test pad" })
        }, FILL)
        box.mount(sizeLine, FILL)
    }
    // Five presets drawn at their real width and in the current ink.
    val marks = if (highlight) listOf(4f, 8f, 12f, 18f, 26f) else listOf(.5f, 1f, 2f, 3.5f, 6f)
    val weights = row()
    for (n in marks) {
        val choice = Choice(this) { c, paint ->
            val tone = displayColor(nib.color, settings.night && !highlight)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = if (highlight) Paint.Cap.BUTT else Paint.Cap.ROUND
            paint.strokeWidth = (density * n.coerceAtLeast(1.25f)).coerceAtMost(height * .5f)
            paint.color = if (highlight) tone else tone or Color.BLACK
            c.drawLine(width * .28f, height / 2f, width * .72f, height / 2f, paint)
            if (isSelected) {
                paint.strokeCap = Paint.Cap.ROUND
                paint.color = mark
                paint.strokeWidth = 2 * density
                c.drawLine(width * .38f, height - 5 * density, width * .62f, height - 5 * density, paint)
            }
        }.apply {
            contentDescription = "Width " + getString(R.string.width_units, n)
            clickable { applyPreset(nib.copy(width = n)) }
        }
        widths[n] = choice
        weights.mount(choice, dp(48), dp(48), 1f)
    }
    fun strip(items: LinearLayout) = box.mount(HorizontalScrollView(this).apply {
        isFillViewport = true
        addView(items)
    }, FILL)
    if (quick) box.mount(weights, FILL, dp(48)) else strip(weights)
    if (!quick) {
        slider = range("Exact width", if (highlight) 315 else 95, 0) {
            applyPreset(nib.copy(width = (it + 5) / 10f))
        }
        box.mount(slider, FILL, dp(48))
    }
    if (!widthOnly) {
        if (!quick && (highlight || nib.tool == Tool.PENCIL)) {
            val limit = if (highlight) 180 else 255
            box.mount(shadeLine, FILL)
            shadeSlider = range("Opacity", limit - 12, ((nib.color ushr 24) - 12).coerceIn(0, limit - 12)) {
                applyPreset(nib.copy(color = (nib.color and 0xffffff) or ((it + 12) shl 24)))
            }
            box.mount(shadeSlider!!, FILL, dp(48))
        }
        if (!quick) {
            // Pressure is shared by every pen. The test pad above uses it at once.
            val (pressureLine, pressure) = reading("Pressure response · all pens")
            fun describe(bar: SeekBar) {
                pressure.text = getString(R.string.pen_percent, (settings.gamma * 100).roundToInt())
                ViewCompat.setStateDescription(bar, pressure.text)
            }
            lateinit var bar: SeekBar
            bar = range("Pressure response", 175, (settings.gamma * 100).roundToInt() - 25) {
                settings.gamma = (it + 25) / 100f
                test.gamma = settings.gamma
                prefs.edit { putFloat("gamma", settings.gamma) }
                describe(bar)
            }
            describe(bar)
            box.mount(pressureLine, FILL)
            box.mount(bar, FILL, dp(48))
        }
        fun inkCell(ink: Int, name: String, quickCell: Boolean) = Choice(this) { c, paint ->
            val r = dp(if (quickCell) SWATCH else 28) / 2f
            paint.style = Paint.Style.FILL
            paint.color = ink or Color.BLACK
            c.drawCircle(width / 2f, height / 2f, r, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = density
            paint.color = colors.soft
            c.drawCircle(width / 2f, height / 2f, r, paint)
            if (isSelected) {
                paint.strokeWidth = 2 * density
                paint.color = mark
                c.drawCircle(width / 2f, height / 2f, r + 4 * density, paint)
            }
        }.apply {
            contentDescription = name
            clickable { recolor(ink) }
        }
        fun rowOfInks(options: List<Pair<Int, String>>, recent: Boolean) {
            val inks = row()
            if (recent) inks.mount(label("Recent", 14, colors.soft).apply { setPadding(dp(6), 0, dp(6), 0) })
            options.forEach { (ink, name) ->
                val swatch = inkCell(ink, name, quick)
                swatches[ink or Color.BLACK] = swatch
                inks.mount(swatch, dp(48), dp(48), 1f)
            }
            if (quick) {
                // The spectrum opens the custom mixer. It is marked when the ink is none of the four.
                val spectrum = Choice(this) { c, paint ->
                    val r = dp(SWATCH) / 2f
                    val cx = width / 2f
                    val cy = height / 2f
                    paint.style = Paint.Style.FILL
                    paint.shader = android.graphics.SweepGradient(cx, cy, intArrayOf(Color.RED, Color.MAGENTA,
                        Color.BLUE, Color.CYAN, Color.GREEN, Color.YELLOW, Color.RED), null)
                    c.drawCircle(cx, cy, r, paint)
                    paint.shader = null
                    if (isSelected) {
                        paint.color = nib.color or Color.BLACK
                        c.drawCircle(cx, cy, r * .52f, paint)
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = 2 * density
                        paint.color = mark
                        c.drawCircle(cx, cy, r + 4 * density, paint)
                    }
                }.apply {
                    contentDescription = "Custom color"
                    clickable { mixColor(nib.color, ::recolor) }
                }
                custom = spectrum
                inks.mount(spectrum, dp(48), dp(48), 1f)
                box.mount(inks, FILL, dp(48))
            } else strip(inks)
        }
        if (quick) {
            rowOfInks(if (highlight) listOf(penColors.last()) + penColors.subList(1, 4) else penColors.take(4), false)
        } else {
            rowOfInks(penColors, false)
            val recent = recentInks().filter { color -> penColors.none { it.first == color } }
            if (recent.isNotEmpty()) rowOfInks(recent.map { it to "Recent #%06X".format(it and 0xffffff) }, true)
            box.mount(row().apply {
                mount(button("Custom color") { mixColor(nib.color, ::recolor) }, 0, WRAP, 1f)
                mount(button("Edit pen") { dismissInspector(); customize(index) }, 0, WRAP, 1f)
                mount(button("Reset pen") {
                    dismissInspector()
                    applyPreset(defaultFavorite(index))
                }, 0, WRAP, 1f)
            }, FILL)
        }
    }
    if (quick) {
        // A 40dp row inside a 48dp target. The extra 4dp on each side is padding.
        box.mount(row().apply {
            setPadding(dp(8), 0, dp(4), 0)
            mount(label("Advanced", 15, colors.accent).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, 0, WRAP, 1f)
            mount(label("›", 20, colors.soft).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            contentDescription = "Advanced pen settings: test pad, exact width, opacity, pressure, reset and custom colors"
            clickable { open(true) }
            background = android.graphics.drawable.InsetDrawable(background, 0, dp(4), 0, dp(4))
            minimumHeight = dp(48)
        }, FILL)
    }
    refresh()
}

internal fun MainActivity.mixColor(start: Int, select: (Int) -> Unit) {
    val channels = intArrayOf(Color.red(start), Color.green(start), Color.blue(start))
    fun rgb() = Color.rgb(channels[0], channels[1], channels[2])
    val preview = label("", 16).apply { gravity = Gravity.CENTER }
    fun show() {
        val ink = rgb()
        preview.text = getString(R.string.ink_hex,ink and 0xffffff)
        preview.background = round(ink, 12)
        preview.setTextColor(if (ColorUtils.calculateLuminance(ink) > .18) Color.BLACK else Color.WHITE)
    }
    val box = column()
    box.mount(preview, FILL, dp(56))
    listOf("Red", "Green", "Blue").forEachIndexed { i, name ->
        val value = label("$name  ${channels[i]}", 14)
        box.mount(value, FILL)
        box.mount(range(name, 255, channels[i]) {
            channels[i] = it
            value.text = getString(R.string.channel_value,name,it)
            show()
        }, FILL, dp(48))
    }
    show()
    dialog("Custom ink", box, "Use color") { select(rgb()) }
}

// The inspector supplies its private scratch settings at construction.
@android.annotation.SuppressLint("ViewConstructor")
private class BrushSample(host: MainActivity, val test: PenSettings, private val slim: Boolean = false) : View(host) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val scale = resources.displayMetrics.density
    private val paper = test.paperColor(Kind.CANVAS)
    private val dark = test.darkPaper(Kind.CANVAS)
    private val gesture = PathMeasure(PathParser.createPathFromPathData(
        "M0 45C60 48 85 -12 63 16S24 80 97 36S91 65 141 40S148 47 178 39Q208 30 240 33"), false)
    private lateinit var stroke: Stroke

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = refresh()

    fun refresh() {
        val nib = test.preset
        val span = (width / scale - 48).coerceAtLeast(1f)
        val samples = if (slim) {
            // One gentle wave across the header strip, with the same pressure swing.
            val mid = height / scale / 2
            val reach = (width / scale - 12).coerceAtLeast(1f)
            val swing = if (nib.tool == Tool.HIGHLIGHTER) 0f else (mid - nib.width / 2 - 3).coerceIn(0f, 7f)
            List(40) { i ->
                val t = i / 39f
                Sample(6 + t * reach, mid + swing * sin(t * 9.4f), i * 6L, .53f + .42f * sin(t * 18 - 1.5f))
            }
        } else if (nib.tool == Tool.HIGHLIGHTER) {
            listOf(Sample(24f, 38f), Sample(24f + span, 38f, 500))
        } else {
            val p = FloatArray(2)
            List(88) { i ->
                val t = i / 87f
                gesture.getPosTan(t * gesture.length, p, null)
                Sample(24 + p[0] * span / 240, p[1] + 2, i * 6L, .53f + .42f * sin(t * 18 - 1.5f))
            }
        }
        stroke = Stroke(tool = nib.tool, width = nib.width, color = nib.color, samples = samples)
            .withOutline(test.gamma)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.scale(scale, scale)
        val highlighter = stroke.tool == Tool.HIGHLIGHTER
        val ink = displayColor(stroke.color, dark && !highlighter)
        pen.color = if (dark) Color.WHITE else Color.BLACK
        pen.style = Paint.Style.FILL
        pen.textSize = 15f
        pen.textAlign = Paint.Align.CENTER
        if (highlighter && !slim) canvas.drawText("Attention and memory", width / scale / 2, 43f, pen)
        trace(canvas, stroke, pen, path, dark)
        if (ColorUtils.calculateContrast(ink, paper) < 1.5 && !highlighter && !slim) {
            pen.color = if (dark) Color.WHITE else Color.BLACK
            pen.textSize = 12f
            pen.style = Paint.Style.FILL
            canvas.drawText("Low contrast on this paper", width / scale / 2, 71f, pen)
        }
    }
}
