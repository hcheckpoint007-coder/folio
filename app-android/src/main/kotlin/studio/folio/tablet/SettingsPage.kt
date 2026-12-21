package studio.folio.tablet

import android.content.res.Configuration
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.view.ViewCompat

/** How Folio looks: as the tablet does, always light or always dark. Who had chosen one before keeps it. */
internal enum class Shade(val title: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark") }
internal val MainActivity.shade: Shade get() = prefs.getString("look", null)?.let { n -> Shade.entries.firstOrNull { it.name == n } } ?: if (prefs.contains("night")) (if (prefs.getBoolean("night", false)) Shade.DARK else Shade.LIGHT) else Shade.SYSTEM
internal fun MainActivity.nightNow(config: Configuration = resources.configuration) = when (shade) { Shade.DARK -> true; Shade.LIGHT -> false; Shade.SYSTEM -> config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES }
internal fun MainActivity.shade(to: Shade) { prefs.edit { putString("look", to.name); if (to == Shade.SYSTEM) remove("night") else putBoolean("night", to == Shade.DARK) }; val night = nightNow(); if (night != settings.night) { settings.night = night; rememberCursor(); render() } }

/** Everything that is Folio's and not the page's, on one page: each line says how it stands now, and what has only two or three answers is answered here. */
internal fun MainActivity.folioSettings() {
    val box = column(); val edge = dp(4); var sheet: android.app.AlertDialog? = null
    // A choice that changes the look builds the screen anew. The page is opened again in the same place.
    fun again() { sheet?.dismiss(); panel.post { folioSettings() } }
    fun group(name: String, rows: List<View>) {
        box.mount(label(name, Scale.CAPTION, colors.soft).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setPadding(edge, dp(Space.L), edge, dp(6)); ViewCompat.setAccessibilityHeading(this, true) }, FILL)
        box.mount(column().apply { background = round(colors.inset, 18); rows.forEachIndexed { i, v -> if (i > 0) mount(View(context).apply { setBackgroundColor(colors.rule) }, FILL, 1).also { (getChildAt(childCount - 1).layoutParams as LinearLayout.LayoutParams).marginStart = dp(16) }; mount(v, FILL) } }, FILL)
    }
    fun row(name: String, now: String? = null, bad: Boolean = false, go: () -> Unit) = row().apply {
        minimumHeight = dp(52); setPadding(dp(16), dp(8), dp(12), dp(8)); gravity = Gravity.CENTER_VERTICAL; isFocusable = true; buttonRole(); contentDescription = listOfNotNull(name, now).joinToString(". "); clickable { go() }
        // With very large type the state stands under the name and neither is cut.
        val tall = resources.configuration.fontScale >= 1.4f; val words = LinearLayout(context).apply { orientation = if (tall) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL; gravity = if (tall) Gravity.START else Gravity.CENTER_VERTICAL }
        words.addView(label(name, Scale.CONTROL).apply { maxLines = 2 }, LinearLayout.LayoutParams(if (tall) FILL else 0, WRAP, if (tall) 0f else 1f)); if (now != null) words.addView(label(now, Scale.CAPTION, if (bad) colors.warn else colors.soft).apply { maxLines = if (tall) 3 else 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = dp(if (tall) 900 else 170); gravity = Gravity.END.takeIf { !tall } ?: Gravity.START }, LinearLayout.LayoutParams(if (tall) FILL else WRAP, WRAP).apply { if (!tall) marginStart = dp(10) })
        addView(words, LinearLayout.LayoutParams(0, WRAP, 1f)); addView(ImageView(context).apply { setImageDrawable(SignDrawable(Sign.NEXT, colors.faint, dp(18), 2f)) }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(6) })
    }
    fun flip(name: String, on: Boolean, change: (Boolean) -> Unit) = switch(name, on).apply { setPadding(dp(16), 0, dp(12), 0); textSize = Scale.CONTROL.toFloat(); setOnCheckedChangeListener { _, v -> change(v) } }
    fun choice(name: String, names: List<String>, at: () -> Int, pick: (Int) -> Unit) = column().apply { setPadding(dp(16), dp(10), dp(10), dp(10)); mount(label(name, Scale.CONTROL), FILL); mount(well(names, name, at) { n -> pick(n) }.first, FILL); (getChildAt(1).layoutParams as LinearLayout.LayoutParams).topMargin = dp(8) }

    group("Appearance", listOf(
        choice("Light and dark", Shade.entries.map { it.title }, { shade.ordinal }) { n -> val was = settings.night; shade(Shade.entries[n]); if (settings.night != was) again() },
        choice("Instruments", listOf("Glass", "Tinted", "Solid"), { when (prefs.getString("glass", null)) { "tinted" -> 1; "solid" -> 2; else -> 0 } }) { n -> prefs.edit { if (n == 0) remove("glass") else putString("glass", if (n == 1) "tinted" else "solid") }; header?.let { h -> for (v in listOf(h.library, h.ask, h.more, h.ways, h.steps)) v.invalidate() }; shelf?.invalidate() },
        row("Paper", (if (settings.paperTone == PaperTone.AUTO) "Ivory" else settings.paperTone.name.lowercase().replaceFirstChar { it.uppercase() }) + ", " + if (settings.paperRule == PaperRule.AUTO) "plain" else settings.paperRule.name.lowercase()) { sheet?.dismiss(); paperSettings(overflowAnchor ?: panel) }))
    group("Pen", listOf(
        row("Pen and hand", if (prefs.getBoolean("leftHand", false)) "Left hand" else "Right hand") { penSettings() },
        row("Shelf", if (collapsed) "Small" else side().replaceFirstChar { it.uppercase() }) { positionMenu() },
        flip("All tools on the shelf", comfortable) { useComfortable(it) }, flip("Make the shelf small after writing", autoHide) { if (it != autoHide) toggleAuto() },
        flip("Scribble to erase", scribbleErase) { if (it != scribbleErase) toggleScribbleErase() }, row("Check the pen", "Finds missed touches") { sheet?.dismiss(); penCheck() }))
    if (Reports.mayGenerate) group("AI", listOf(row("Outside AI", if (folio.assistant.Outside.allowed) "Allowed" else "Never contacted") { outsideSettings() }, row("Accounts") { directAI.show() }))
    group("Search", listOf(row("Handwriting") { handwritingSearch() }, row("Scanned pages") { scannedPageSearch() }))
    group("Library", listOf(flip("Open with Home", prefs.getBoolean("startHome", true)) { on -> prefs.edit { putBoolean("startHome", on) } }, row("Pair and sync", (if (failed) "Could not save" else services.syncLabel()) ?: "Only on this tablet", failed) { sheet?.dismiss(); saved { services.sync() } },
        row("Import a PDF") { sheet?.dismiss(); pick(false) }, row("Import a Folio archive") { sheet?.dismiss(); pick(true) }, row("Keep this project on this tablet") { protectWorkspace() }))
    group("Help", listOf(row("Learn Folio", "Eight short lessons") { sheet?.dismiss(); PracticeActivity.open(this) }, row("Search help") { sheet?.dismiss(); helpSearch() }, row("Keyboard shortcuts") { shortcuts() }, row("Try a sample study") { sheet?.dismiss(); samples() }, row("Folio", BuildConfig.VERSION_NAME) { dialog("Folio ${BuildConfig.VERSION_NAME}", label("Your notes are on this tablet. Nothing leaves it unless you pair another of your devices, export, or allow an outside AI and ask it something.", Scale.BODY, colors.soft)) }))
    sheet = dialog("Settings", box)
}

internal fun MainActivity.shortcuts() {
    val box = column(); val keys = listOf(
        "Anywhere" to listOf("Ctrl N" to "Quick note", "Ctrl P" to "Library", "Ctrl Shift F" to "Search the library", "Ctrl K" to "Settings and more", "Ctrl 1  2  3" to "Write, Research, Explore", "Ctrl S" to "Save", "Ctrl Z" to "Undo", "Ctrl Y  or  Ctrl Shift Z" to "Redo", "Esc" to "Back, or clear the selection"),
        "Writing" to listOf("Ctrl T" to "Ink or text", "Ctrl F" to "Find", "Ctrl C  V" to "Copy or paste ink", "Ctrl A" to "Select the ink in view", "Enter" to "Page actions", "Page Up  Down" to "Turn the page"),
        "Looking" to listOf("Ctrl arrows" to "Move the page", "Ctrl +  −" to "Zoom", "Ctrl 0" to "Reset the zoom", "Shift ←  →" to "Resize panes, on the divider"))
    for ((name, list) in keys) {
        box.mount(label(name, Scale.CAPTION, colors.soft).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setPadding(0, dp(Space.L), 0, dp(4)); ViewCompat.setAccessibilityHeading(this, true) }, FILL)
        for ((k, what) in list) box.mount(row().apply { minimumHeight = dp(34); contentDescription = "$what: $k"; mount(label(what, Scale.SMALL), 0, WRAP, 1f); mount(label(k, Scale.CAPTION, colors.soft).apply { background = round(colors.inset, Corner.CHIP); setPadding(dp(8), dp(3), dp(8), dp(3)) }) }, FILL)
    }
    box.mount(label("The Meta key works in place of Ctrl.", Scale.CAPTION, colors.soft).apply { setPadding(0, dp(Space.L), 0, 0) }, FILL); dialog("Keyboard shortcuts", box)
}
