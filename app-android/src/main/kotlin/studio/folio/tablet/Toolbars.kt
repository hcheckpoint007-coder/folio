package studio.folio.tablet

import androidx.core.content.edit
import androidx.core.graphics.drawable.toDrawable
import android.graphics.*
import android.view.*
import android.widget.*
import folio.*
import kotlin.math.*

internal fun MainActivity.wideToolbar() = with(resources.configuration) {
    screenWidthDp >= 740 + (fontScale - 1f).coerceAtLeast(0f) * 240
}

internal fun MainActivity.bottomBar() {
    bottom.setPadding(dp(8),0,dp(8),0)
    bottom.mount(icon(Icon.WRITE) { toggleText() })
    bottom.mount(icon(Icon.PREVIEW,preview) {
        rememberCursor()
        preview = !preview
        prefs.edit { putBoolean("preview.${doc.id}",preview) }
        render()
    })
    bottom.mount(button("Outline") { outline() })
    bottom.mount(button("Insert") { insert() })
    bottom.mount(icon(Icon.ASK) { choices("Ask about selected text",listOf(
        "Ask Folio" to { askText(true) }, "Offline or Mac" to { askText() }
    )) })
    count = label("",13,colors.soft).apply { setPadding(dp(8),0,dp(12),0) }
    bottom.mount(requireNotNull(count))
    updateWordCount()
}

internal fun MainActivity.toggleText() {
    flush()
    rememberCursor()
    textMode = !textMode
    preview = false
    prefs.edit { putBoolean("text.${doc.id}", textMode).putBoolean("preview.${doc.id}", false) }
    render()
}

internal fun MainActivity.defaultFavorite(index: Int) = when (index) {
    3 -> Preset(Tool.PEN, 0xff202622.toInt(), 1.8f)
    1 -> Preset(Tool.PENCIL, 0xae24599a.toInt(), 2.6f)
    2 -> Preset(Tool.HIGHLIGHTER, 0x68f4cd3b, 18f)
    else -> Preset(Tool.FOUNTAIN, 0xff202622.toInt(), 2.4f)
}

internal fun MainActivity.favorite(index: Int): Preset {
    val default = defaultFavorite(index)
    return Preset(Tool.valueOf(prefs.getString("tool$index", default.tool.name)!!),
        prefs.getInt("color$index", default.color), prefs.getFloat("width$index", default.width))
}

internal fun MainActivity.chooseMode(mode: Mode) {
    if (mode != Mode.LASSO) clearSelection()
    if (mode == Mode.CUT || mode == Mode.ERASE) prefs.edit { putBoolean("partial",mode == Mode.CUT) }
    settings.mode = mode
    // Choosing a tool that marks the page is a request to write. With Markup off the pen would do
    // nothing, so Markup comes back on, visibly, through its own button.
    if (!textMode && !markupOn && mode != Mode.PAN) setMarkup(true)
    sheet.invalidate()
    penShelf()
}

internal val penColors = listOf(0xff202622.toInt() to "Ink", 0xff24599a.toInt() to "Blue",
    0xff17675c.toInt() to "Pine", 0xffac453d.toInt() to "Clay", 0xff824390.toInt() to "Violet",
    0xfff4cd3b.toInt() to "Gold")

internal fun MainActivity.dockKey(): String {
    val size = if ((panel.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) < dp(650)) "compact" else "wide"
    return "dock.$size.${prefs.getBoolean("leftHand",false)}"
}

internal fun MainActivity.setDock(side:String) {
    dismissInspector()
    collapsed=false
    prefs.edit { putBoolean("collapsed",false); if (side == "reset") remove(dockKey()) else putString(dockKey(),side) }
    penShelf()
}

internal fun MainActivity.positionMenu() {
    choices("Shelf position",listOf("Top","Bottom","Left","Right","Reset position").map { name ->
        name to { setDock(name.substringBefore(" ").lowercase()) }
    })
}

internal fun MainActivity.toolMenu() {
    val index = prefs.getInt("favorite",0)
    val items = mutableListOf<Pair<String,()->Unit>>(); val pens = mutableListOf<Pair<String,()->Unit>>(); val view = mutableListOf<Pair<String,()->Unit>>(); val tray = mutableListOf<Pair<String,()->Unit>>()
    tray.add((if(collapsed) "Expand palette" else "Minimize palette") to { minimize(!collapsed) })
    tray.add((if(autoHide) "Auto-minimize · On" else "Auto-minimize · Off") to { toggleAuto() })
    tray.add("Palette position" to { positionMenu() })
    if (copiedInk != null) items.add("Paste ink" to { pasteSelection() })
    for (i in 0..3) {
        val preset = favorite(i)
        pens += "Favorite ${i+1} · ${preset.tool.name.lowercase()}" to {
            prefs.edit { putInt("favorite",i) }
            settings.preset = preset
            chooseMode(Mode.WRITE)
        }
    }
    pens.add("Edit favorite ${index+1}" to { customize(index) })
    items.add("Lasso" to { chooseMode(Mode.LASSO) })
    items.add("Ruler" to { chooseMode(Mode.RULER) })
    items.add("Pan with pen" to { chooseMode(Mode.PAN) })
    if (doc.kind == Kind.PDF) items.add("Select passage" to { chooseMode(Mode.EXCERPT) })
    items.add("Eraser" to { chooseMode(Mode.ERASE) })
    items.add("Pen and hand" to { penSettings() })
    items.add("Write text" to { toggleText() })
    view.add("Undo" to { undo() })
    view.add("Redo" to { undo(true) })
    view.add("Fit handwriting" to {
        val strokes = doc.strokes.filter { it.page == page }
        if (strokes.isEmpty()) sheet.resetView() else sheet.focus(strokes.extent())
    })
    view.add("Reset zoom · ${sheet.zoomPercent}%" to { sheet.resetView() })
    // Debug and Trial builds only. Counts where pen contacts stop, with no positions, text or names.
    if (PenTrace.available) {
        tray.add((if (PenTrace.on) "Stop pen diagnostics" else "Record pen diagnostics") to {
            if (PenTrace.on) PenTrace.stop() else PenTrace.start()
            notice(if (PenTrace.on) "Recording pen diagnostics. Write, then share the report from this menu." else "Pen diagnostics stopped.")
        })
        tray.add("Share pen diagnostics" to {
            startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_SUBJECT, "Folio pen diagnostics")
                putExtra(android.content.Intent.EXTRA_TEXT, PenTrace.report())
            }, "Share pen diagnostics"))
        })
    }
    groupedMenu("Writing tools", emptyList(), listOf("Tools" to items, "Pens" to pens, "View" to view, "Pen tray" to tray), near = shelf?.takeIf { it.isShown })
}

private fun MainActivity.manageFavorite(index: Int) {
    val active = prefs.getInt("favorite",0)
    val source = favorite(index)
    fun apply(changes: Map<Int,Preset>) {
        prefs.edit {
            for ((i,p) in changes) {
                putString("tool$i",p.tool.name)
                putInt("color$i",p.color)
                putFloat("width$i",p.width)
            }
        }
        settings.preset = favorite(active)
        penShelf()
    }
    val menu = mutableListOf<Pair<String,()->Unit>>()
    for (i in (0..3).filterNot { it == index }) {
        menu.add("Swap with favorite ${i+1}" to { apply(mapOf(index to favorite(i), i to source)) })
        menu.add("Copy to favorite ${i+1}" to { apply(mapOf(i to source)) })
    }
    menu.add("Restore default" to { apply(mapOf(index to defaultFavorite(index))) })
    choices("Favorite ${index+1}",menu)
}

internal fun MainActivity.customize(index: Int) {
    var preset = favorite(index)
    val box = column()
    val kinds = column()
    val inks = row()
    val size = label("", 14, colors.soft)
    val slider = SeekBar(this).apply {
        contentDescription = "Pen width"
        progressTintList = android.content.res.ColorStateList.valueOf(colors.accent)
        thumbTintList = progressTintList
        progressBackgroundTintList = android.content.res.ColorStateList.valueOf(colors.soft)
    }
    // Keep the same button nodes while a user explores colors with a screen
    // reader. Replacing the rows after each tap discards accessibility focus.
    val tools = linkedMapOf<Tool, View>()
    val swatches = linkedMapOf<Int, View>()
    fun refreshControls() {
        tools.forEach { (tool, view) -> view.isSelected = preset.tool == tool }
        swatches.forEach { (rgb, view) -> view.isSelected = (preset.color or -0x1000000) == rgb }
        slider.max = if (preset.tool == Tool.HIGHLIGHTER) 315 else 95
        slider.progress = (preset.width * 10).toInt() - 5
        size.text = getString(R.string.pen_width, preset.width)
        androidx.core.view.ViewCompat.setStateDescription(slider, size.text)
    }
    for (tool in Tool.entries) {
        val name = when (tool) {
            Tool.PEN -> "Fine pen"
            Tool.FOUNTAIN -> "Pressure fountain pen"
            Tool.PENCIL -> "Soft pencil"
            Tool.HIGHLIGHTER -> "Straight highlighter"
        }
        val option = button(name) {
            val alpha = when (tool) { Tool.PENCIL -> 174; Tool.HIGHLIGHTER -> 100; else -> 255 }
            preset = Preset(tool, (preset.color and 0xffffff) or (alpha shl 24),
                if (tool == Tool.HIGHLIGHTER) 18f else 2f)
            refreshControls()
        }
        tools[tool] = option
        kinds.mount(option, FILL)
    }
    penColors.forEach { (rgb, name) ->
        val chip = FrameLayout(this).apply {
            clickable {
                preset = preset.copy(color = (preset.color and -0x1000000) or (rgb and 0xffffff))
                refreshControls()
            }
            contentDescription = name
            addView(View(this@customize).apply { background = round(rgb, 14) },
                FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
        }
        swatches[rgb] = chip
        inks.mount(chip, dp(48), dp(48), 1f)
    }
    slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar, n: Int, user: Boolean) {
            if (user) preset = preset.copy(width = (n + 5) / 10f)
            size.text = getString(R.string.pen_width, preset.width)
            androidx.core.view.ViewCompat.setStateDescription(slider, size.text)
        }
        override fun onStartTrackingTouch(bar: SeekBar) {}
        override fun onStopTrackingTouch(bar: SeekBar) {}
    })
    box.mount(kinds, FILL)
    box.mount(HorizontalScrollView(this).apply { isFillViewport = true; addView(inks) }, FILL)
    box.mount(size, FILL)
    box.mount(slider, FILL, dp(48))
    refreshControls()
    lateinit var favoriteDialog: android.app.AlertDialog
    box.mount(button("Organize saved favorites") {
        favoriteDialog.dismiss()
        manageFavorite(index)
    }, FILL)
    favoriteDialog = dialog("Favorite ${index + 1}", box, "Use pen") {
        prefs.edit { putInt("favorite", index).putString("tool$index", preset.tool.name)
            .putInt("color$index", preset.color).putFloat("width$index", preset.width) }
        settings.preset = preset
        chooseMode(Mode.WRITE)
    }
}

internal fun MainActivity.penSettings() {
    val box = column()
    fun toggle(caption: String, active: Boolean, change: (Boolean) -> Unit) {
        box.mount(switch(caption, active).apply { setOnCheckedChangeListener { _, checked -> change(checked) }
        }, FILL)
    }
    toggle("Write with a finger", settings.finger) { settings.finger = it; prefs.edit { putBoolean("finger", it) } }
    toggle("Barrel button erases", settings.barrel) { settings.barrel = it; prefs.edit { putBoolean("barrel", it) } }
    toggle("Partial eraser on barrel press", settings.partialBarrel) { settings.partialBarrel = it; prefs.edit { putBoolean("partialBarrel",it) } }
    toggle("Left-handed layout", prefs.getBoolean("leftHand", false)) {
        prefs.edit { putBoolean("leftHand", it) }
        penShelf()
    }
    // Compact controls are the default. This restores the larger 8.1 shelf, rail and bubble.
    toggle("Comfortable tool sizes", comfortable) { useComfortable(it) }
    val test = PenSettings().apply { finger = true; night = settings.night; gamma = settings.gamma }
    val pad = InkPage(this, test)
    pad.calibration = true
    var scratch = Doc(kind = Kind.CANVAS)
    pad.show(scratch, 0)
    pad.onEdit = { scratch = it; pad.show(it, 0) }
    box.mount(label("Pressure response", 17, colors.ink), FILL)
    box.mount(label("Try the fountain pen below. Move left for a lighter touch. This pad is temporary.", 14, colors.soft), FILL)
    box.mount(SeekBar(this).apply {
        minHeight = dp(48)
        progressTintList = android.content.res.ColorStateList.valueOf(colors.accent)
        thumbTintList = progressTintList
        progressBackgroundTintList = android.content.res.ColorStateList.valueOf(colors.soft)
        max = 175
        progress = (settings.gamma * 100).toInt() - 25
        contentDescription = "Pressure response"
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, n: Int, user: Boolean) {
                settings.gamma = (n + 25) / 100f
                test.gamma = settings.gamma
                prefs.edit { putFloat("gamma", settings.gamma) }
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
    }, FILL, dp(48))
    box.mount(pad, FILL, dp(168))
    box.mount(button("Clear pad") { scratch = scratch.copy(strokes = emptyList()); pad.show(scratch, 0) })
    dialog("Pen & hand", box)
}
