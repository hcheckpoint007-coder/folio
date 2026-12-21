package studio.folio.tablet

import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import android.view.*
import android.widget.*
import androidx.core.content.edit
import androidx.core.graphics.PathParser
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import folio.Doc
import folio.Kind
import folio.Revision

internal fun MainActivity.surfacePanel(root: View, floating: Boolean): Full {
    val theme = if (settings.night) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar
    return Full(this, theme).apply {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val window = requireNotNull(window)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setBackgroundDrawable((if (floating) Color.TRANSPARENT else colors.desk).toDrawable())
        window.setLayout(FILL, FILL)
        window.setDimAmount(0f)
        window.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        window.setWindowAnimations(0)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val pad = if (floating) dp(12) else 0
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(i.left + pad, i.top + pad, i.right + pad, i.bottom + pad)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(root)
        // The panel's own colour shows behind the navigation buttons, without the grey band Android adds.
        window.isNavigationBarContrastEnforced = false
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        @Suppress("DEPRECATION") run { window.navigationBarColor = Color.TRANSPARENT; window.statusBarColor = Color.TRANSPARENT }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !settings.night
            isAppearanceLightNavigationBars = !settings.night
            // Over a page without a status bar this window has none either. Otherwise it would come down with this window and push the page away under it.
            if (!textMode) { systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; hide(WindowInsetsCompat.Type.statusBars()) }
        }
        setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_ESCAPE) false
            else { if (event.action == KeyEvent.ACTION_UP) cancel(); true }
        }
    }
}

private val Kind.caption get() = when (this) {
    Kind.NOTE -> "Handwriting"
    Kind.DRAFT -> "Text draft"
    Kind.CANVAS -> "Canvas"
    Kind.PDF -> "Import PDF"
}

private fun MainActivity.writeKind() = if (prefs.getBoolean("quickCanvas", false)) Kind.CANVAS else Kind.NOTE

/** A note nobody asked for by name. It is remembered until the first change to it. */
internal fun MainActivity.blankNote(value: Doc = Doc(title = "Quick note")): Revision =
    store.save(value).also { prefs.edit { putString(DRAFT_KEY, it.doc.id) } }

// Any edit makes the note the owner's, even if Undo later leaves it blank.
internal fun MainActivity.keepDraft() {
    if (prefs.getString(DRAFT_KEY, null) == doc.id) prefs.edit { remove(DRAFT_KEY) }
}
/** A new document of a chosen kind, opened at once. */
internal fun MainActivity.startFrom(value: Doc) = startDocument(value)
private const val DRAFT_KEY = "draft.untouched"

internal fun MainActivity.quickCreate() {
    val value = Doc(title = "Quick note", kind = writeKind(), localOnly = doc.localOnly)
    startDocument(value, prepare = {
        // Return to the blank note New already made instead of leaving a trail of them.
        // Older notes and those made in the chooser are never considered.
        val draft = prefs.getString(DRAFT_KEY, null)?.let(store::get)
        if (draft != null && draft == value.copy(id = draft.id)) null to draft else blankNote(value) to null
    })
}

// Serialize capture taps, including while the outgoing page is still flushing.
private fun MainActivity.startDocument(value: Doc,
    prepare: () -> Pair<Revision?, Doc?> = { store.save(value) to null }, onSaved: () -> Unit = {}) = saved {
    if (creatingNote) return@saved
    val origin = doc
    creatingNote = true
    work(prepare, failure = {
        creatingNote = false
        notice("Couldn’t create the note. Check available storage and try again.")
    }) { (revision, existing) ->
        creatingNote = false
        if (origin === doc && existing?.id == doc.id) {
            librarySheet?.dismiss()
            notice("This note is still blank.")
            return@work
        }
        val created = existing ?: requireNotNull(revision).doc
        if (origin === doc) {
            if (created.kind == Kind.NOTE || created.kind == Kind.CANVAS) prefs.edit { putBoolean("quickCanvas", created.kind == Kind.CANVAS) }
            onSaved()
            // The new ink surface must be ready at full opacity on its first frame.
            // Keep motion on the chooser, outside the writing panel.
            open(created, modifiedAt = revision?.timestamp ?: System.currentTimeMillis())
        } else notice("Saved in ${created.project}")
    }
}

internal fun MainActivity.creationPalette(anchor: View) = chooser(anchor, false)
internal fun MainActivity.paperSettings(anchor: View) = chooser(anchor, true)

private fun MainActivity.chooser(anchor: View, settingsOnly: Boolean) {
    val root = object : FrameLayout(this) {
        private val pos = IntArray(2)
        private val offset = IntArray(2)
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            val child = getChildAt(0)
            anchor.getLocationOnScreen(pos)
            getLocationOnScreen(offset)
            val x = pos[0] - offset[0] + anchor.width / 2
            val y = pos[1] - offset[1]
            val top = if (height - paddingBottom - y - anchor.height >= child.height + dp(8))
                y + anchor.height + dp(8) else y - dp(8) - child.height
            child.x = (x - child.width / 2).coerceAtMost(width - paddingRight - child.width).coerceAtLeast(paddingLeft).toFloat()
            child.y = top.coerceAtMost(height - paddingBottom - child.height).coerceAtLeast(paddingTop).toFloat()
            child.pivotX = x - child.x
            child.pivotY = (y - child.y).coerceIn(0f, child.height.toFloat())
        }
    }
    val popup = surfacePanel(root, true)
    val box = column()
    val sheet = ScrollView(this).apply {
        setBackgroundColor(colors.surface)
        elevation = dp(10).toFloat()
        isClickable = true
        addView(box)
    }
    val source = doc
    val project = field("Project", source.project)
    val notebook = field("Notebook")
    val name = field("Title")
    val local = switch(getString(R.string.keep_here), source.localOnly)
    val details = column().apply {
        for (v in listOf(name, project, notebook)) {
            mount(label(v.hint.toString(), 12, colors.soft).apply { identifyField(v) })
            mount(v, FILL)
        }
        mount(local, FILL)
        visibility = View.GONE
    }
    fun createNote(kind: Kind, paper: PenSettings? = null) {
        popup.dismiss()
        if (kind == Kind.PDF) {
            pick(false, PaperDestination(project.text.toString().trim().ifBlank { "Inbox" },
                notebook.text.toString().trim(), local.isChecked, name.text.toString().trim()))
            return
        }
        startDocument(Doc(kind = kind, title = name.text.toString().ifBlank {
            when (kind) {
                Kind.DRAFT -> "Untitled draft"
                Kind.CANVAS -> "Untitled canvas"
                else -> "Quick note"
            }
        }, project = project.text.toString().trim().ifBlank { "Inbox" },
            notebook = notebook.text.toString().trim(), localOnly = local.isChecked)) {
            if (paper != null) {
                settings.paperRule = paper.paperRule
                settings.paperTone = paper.paperTone
                settings.ruleSpacing = paper.ruleSpacing
            }
        }
    }
    val compact = resources.configuration.screenWidthDp < 590 || resources.configuration.fontScale >= 1.3f
    fun picker() {
        box.removeAllViews()
        sheet.scrollTo(0, 0)
        val title = row()
        title.mount(label("Create", 22).apply { isAccessibilityHeading = true }, 0, WRAP, 1f)
        title.mount(icon(Icon.CLOSE) { popup.dismiss() })
        box.mount(title, FILL)
        val types = listOf(Kind.NOTE, Kind.DRAFT, Kind.CANVAS, Kind.PDF)
        val columns = if (resources.configuration.screenWidthDp < 300 || resources.configuration.screenWidthDp < 260 * resources.configuration.fontScale) 1 else if (compact) 2 else 4
        for (group in types.chunked(columns)) {
            val strip = row()
            group.forEach { kind ->
                val entry = if (columns == 1) row() else column()
                val art = Cover(this, kind)
                entry.gravity = Gravity.CENTER
                entry.setPadding(dp(4), dp(8), dp(4), dp(12))
                entry.mount(art, if (columns == 1) dp(68) else FILL,
                    dp(if (columns == 1) 52 else if (compact) 96 else 134))
                entry.mount(label(kind.caption, 15).apply {
                    gravity = if (columns == 1) Gravity.CENTER_VERTICAL else Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }, FILL)
                entry.describeButton(kind.caption)
                entry.clickable { createNote(kind) }
                val lift = Moving(art, folio.motion.Role.PRESS, .1) { art.translationY = it.toFloat() }
                entry.setOnHoverListener { _, event -> lift.to(if (event.actionMasked != MotionEvent.ACTION_HOVER_EXIT) -dp(4).toDouble() else 0.0); false }
                strip.mount(entry, 0, WRAP, 1f)
            }
            box.mount(strip, FILL)
        }
        box.mount(View(this).apply { setBackgroundColor(colors.rule) }, FILL, 1)
        val actions = if (compact) column() else row()
        actions.mount(button("Research templates") { popup.dismiss(); researchTemplates() })
        actions.mount(button("Paper and layout") {
            box.removeAllViews()
            sheet.scrollTo(0, 0)
            templates(box, { picker() }) { kind, paper -> createNote(kind, paper) }
        })
        if (!compact) actions.mount(View(this), 0, 1, 1f)
        actions.mount(button("Title and location") {
            details.isVisible = !details.isVisible
            if (details.isVisible) sheet.post { sheet.smoothScrollTo(0, details.top) }
        })
        box.mount(actions, FILL)
        box.mount(details, FILL)
    }
    box.accessibilityPaneTitle = "Create"
    box.setPadding(dp(20), dp(12), dp(20), dp(12))
    if (settingsOnly) {
        templates(box, { popup.dismiss() }, true) { _, paper ->
            popup.dismiss()
            settings.paperRule = paper.paperRule
            settings.paperTone = paper.paperTone
            settings.ruleSpacing = paper.ruleSpacing
            render()
        }
    } else picker()
    root.addView(sheet, FrameLayout.LayoutParams(WRAP, WRAP))
    val maxWidth = dp(if (compact && resources.configuration.fontScale >= 1.3f) 500 else if (compact) 388 else 608)
    root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        val next = minOf(maxWidth, v.width - v.paddingLeft - v.paddingRight)
        if (next > 0 && sheet.layoutParams.width != next) sheet.layoutParams = sheet.layoutParams.apply { width = next }
    }
    root.setOnClickListener { popup.cancel() }
    popup.piece = sheet; popup.origin = anchor
    popup.show()
}

private fun MainActivity.templates(box: LinearLayout, back: () -> Unit, settingsOnly: Boolean = false, start: (Kind, PenSettings) -> Unit) {
    val paper = PenSettings().also {
        it.night = settings.night
        it.paperTone = settings.paperTone
        it.paperRule = settings.paperRule
        it.ruleSpacing = settings.ruleSpacing
    }
    // A short specimen shows what line spacing and ink contrast will feel like.
    val sample = PathParser.createPathFromPathData(
        "M6 40Q16 20 26 5Q21 27 29 42Q35 20 49 4M55 24C41 17 36 47 49 39Q61 28 53 24Q52 33 68 24M76 10Q57 51 73 38L82 29M60 22L88 19M78 34C93 31 94 18 85 24C68 45 93 44 106 24Q119 14 107 23C95 29 119 36 103 41Q93 41 102 37L124 33"
    )
    val samplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    var kind = if (settingsOnly) doc.kind.takeIf { it == Kind.CANVAS } ?: Kind.NOTE else writeKind()
    val title = row()
    if (settingsOnly) title.mount(icon(Icon.CLOSE) { back() })
    else title.mount(icon(Icon.PREV) { back() }.apply { contentDescription = "Back to document types"; tooltipText = contentDescription })
    title.mount(label("Paper", 21), 0, WRAP, 1f)
    title.mount(button(if (settingsOnly) "Apply" else "Create", true) { start(kind, paper) })
    box.mount(title, FILL)
    val preview = object : View(this) {
        private val area = RectF()
        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(paper.paperColor(kind))
            val pageWidth = minOf(450f, 115f * width / height.coerceAtLeast(1))
            val scale = width / pageWidth
            if (scale <= 0f) return
            canvas.scale(scale, scale)
            area.set(0f, 0f, pageWidth, height / scale)
            paper.drawRuling(canvas, kind, area, scale)
            canvas.translate(area.centerX() - 66f, area.centerY() - 26f)
            samplePaint.color = 0x82ffcf54.toInt()
            samplePaint.strokeWidth = 12f
            canvas.drawLine(4f, 34f, 118f, 32f, samplePaint)
            samplePaint.color = displayColor(0xff253e65.toInt(), paper.darkPaper(kind))
            samplePaint.strokeWidth = 1.8f
            canvas.drawPath(sample, samplePaint)
        }
    }.apply {
        background = round(colors.desk, 12)
        clipToOutline = true
        elevation = dp(2).toFloat()
    }
    box.mount(View(this), 1, dp(12))
    box.mount(preview, FILL, dp(144))
    box.mount(label("Paper appearance applies to all writing pages on this tablet.", 13, colors.soft)
        .apply { setPadding(0, dp(12), 0, dp(8)) }, FILL)
    fun <T> options(target: LinearLayout, values: List<T>, current: T, change: (T) -> Unit) {
        val line = row()
        for (v in values) {
            val text = v.toString().lowercase().replaceFirstChar { it.uppercase() }
            line.mount(button(text) {
                for (i in values.indices) line.getChildAt(i).isSelected = v == values[i]
                change(v)
                preview.invalidate()
            }.apply { isSelected = v == current })
        }
        target.mount(HorizontalScrollView(this).apply { addView(line) }, FILL)
    }
    val samples = row()
    for (rule in PaperRule.entries) {
        val titleText = rule.name.lowercase().replaceFirstChar { it.uppercase() }
        val tile = column().apply {
            setPadding(dp(8), dp(8), dp(8), dp(4))
            mount(object : View(this@templates) {
                val surface = PenSettings().apply { paperRule = rule }
                private val area = RectF()
                override fun onDraw(c: Canvas) {
                    surface.night = paper.night
                    surface.paperTone = paper.paperTone
                    surface.ruleSpacing = paper.ruleSpacing
                    c.drawColor(surface.paperColor(kind))
                    val zoom = width / 182f
                    if (zoom <= 0f) return
                    c.scale(zoom, zoom)
                    area.set(0f, 0f, 182f, height / zoom)
                    surface.drawRuling(c, kind, area, zoom.coerceAtLeast(1f))
                }
            }.apply {
                background = round(colors.desk, 5)
                clipToOutline = true
                elevation = dp(2).toFloat()
            }, FILL, dp(42))
            mount(label(titleText, 14).apply { gravity = Gravity.CENTER }, FILL, dp(32))
            describeButton(titleText)
            isSelected = paper.paperRule == rule
            clickable {
                for (i in PaperRule.entries.indices) samples.getChildAt(i).isSelected = rule.ordinal == i
                paper.paperRule = rule
                preview.invalidate()
            }
        }
        samples.mount(tile, maxOf(dp(96), (dp(66) * resources.configuration.fontScale).toInt()))
    }
    fun invalidateSamples() {
        for (i in PaperRule.entries.indices) (samples.getChildAt(i) as LinearLayout).getChildAt(0).invalidate()
    }
    if (!settingsOnly) options(box, listOf("Pages", "Canvas"), if (kind == Kind.NOTE) "Pages" else "Canvas") {
        kind = if (it == "Pages") Kind.NOTE else Kind.CANVAS
        invalidateSamples()
    }
    box.mount(HorizontalScrollView(this).apply { addView(samples) }, FILL)
    val extra = column()
    box.mount(button("Color and spacing") {
        extra.isVisible = !extra.isVisible
    })
    options(extra, PaperTone.entries, paper.paperTone) { paper.paperTone = it; invalidateSamples() }
    extra.mount(label("Spacing in page units", 13, colors.soft))
    options(extra, (listOf(16, 24, 32, 40, 48) + paper.ruleSpacing).distinct().sorted(), paper.ruleSpacing) { paper.ruleSpacing = it; invalidateSamples() }
    extra.visibility = View.GONE
    box.mount(extra, FILL)
}

// Original small-format illustrations. Coordinates share a 120 × 122 artboard.
// Constructed programmatically with a required document kind.
@android.annotation.SuppressLint("ViewConstructor")
private class Cover(activity: MainActivity, val kind: Kind) : View(activity) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val line = 0xff243854.toInt()
    private val red = 0xffbb483a.toInt()

    override fun onDraw(canvas: Canvas) = with(canvas) {
        val scale = minOf(width / 120f, height / 122f)
        translate((width - 120f * scale) / 2, (height - 122f * scale) / 2)
        scale(scale, scale)
        val left = if (kind == Kind.CANVAS) 6f else 19f
        val top = if (kind == Kind.CANVAS) 18f else 6f
        fun shape(points: String, color: Int, width: Float = 0f) {
            p.color = color
            p.style = if (width == 0f) Paint.Style.FILL else Paint.Style.STROKE
            p.strokeWidth = width
            drawPath(PathParser.createPathFromPathData(points), p)
        }
        p.style = Paint.Style.FILL
        for (i in 3 downTo 1) {
            p.color = 0x0c192b43
            drawRoundRect(left - i, top + 2 - i, 120f - left + i, 118f - top + i, 6f, 6f, p)
        }
        p.color = if (kind == Kind.NOTE) 0xfffffae9.toInt() else Color.WHITE
        drawRoundRect(left, top, 120f - left, 116f - top, 5f, 5f, p)
        when (kind) {
            Kind.NOTE -> {
                p.color = 0xffd3dce5.toInt()
                for (y in 29..102 step 12) drawRect(20f, y.toFloat(), 100f, y + .75f, p)
                shape("M29 32Q40 8 37 29Q46 5 44 28Q54 15 50 27Q60 27 60 23Q56 17 55 27Q62 29 69 16Q54 35 79 23",line,1.8f)
                shape("M29 42Q36 32 34 41Q40 32 38 40L49 36Q52 45 60 34Q53 43 70 37 M29 54Q38 45 34 53L44 49Q42 55 55 49 M29 64L49 62",line,1.2f)
                shape("M29 76Q48 72 62 73",0xa3ffcb39.toInt(),5f)
                shape("M59 91L64 74L74 66L86 76L78 86Z",0xffc48f47.toInt())
                shape("M59 91L70 80",line,1f)
                shape("M71 68L103 29Q110 25 117 40L84 79Z",line)
                shape("M76 63L88 73",0xffffda82.toInt(),2f)
                shape("M89 53L106 34",0xff859bb8.toInt(),2f)
                shape("M58 91Q40 89 36 99",line,1.2f)
            }
            Kind.CANVAS -> {
                p.color = 0xffb9c6d1.toInt()
                for (x in 12..110 step 7) for (y in 23..95 step 7) drawCircle(x.toFloat(), y.toFloat(), .7f, p)
                shape("M19 35L47 31L51 57L22 61Z", 0xffffda74.toInt())
                shape("M24 47L30 40L34 50L40 43L45 50", line, 1.6f)
                shape("M49 43Q74 26 80 49M74 45L81 50L83 42 M29 63Q25 80 48 76M42 72L49 76L43 81",line,1.6f)
                p.style = Paint.Style.FILL
                p.color = 0xffb3dfd6.toInt()
                drawCircle(85f, 66f, 14f, p)
                shape("M78 66L84 72L93 61",line,2f)
                shape("M54 78Q62 61 60 75Q71 70 77 83Q82 86 90 86",red,1.5f)
            }
            else -> {
                val pdf = kind == Kind.PDF
                p.color = line
                p.typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                p.textSize = if (pdf) 9f else 13f
                drawText(if (pdf) "Perception" else "Prelude", 28f, 27f, p)
                p.typeface = Typeface.SERIF
                p.textSize = 4.6f
                drawText("A study of light and form", 28f, 35f, p)
                if (pdf) shape("M30 56L74 56", 0xbcffd641.toInt(),6f)
                p.strokeWidth = 1.2f
                p.color = 0xff788598.toInt()
                for (i in 0..9) {
                    val y = 44f + i * 6
                    drawLine(28f, y, if (i % 4 == 3) 61f else 92f - (i % 3) * 4, y, p)
                }
                if (pdf) {
                    shape("M79 50Q107 58 77 66M86 52L91 56L102 43 M28 82L60 81",red,1.7f)
                } else shape("M74 91V103",0xff296bcd.toInt(),1.6f)
            }
        }
    }
}
