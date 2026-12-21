package studio.folio.tablet

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import folio.Kind
import folio.motion.Role
import kotlin.math.min

/** The library, close at hand: what was open last, what one is looking for, and the way to everything. A second tap on its key, a touch beside it or Back closes it. */
internal fun MainActivity.quickLibrary() { val now = drawer; if (now?.open == true) now.leave() else { dismissInspector(); if (rooms.at == Room.WRITE && evidence != null && resources.configuration.screenWidthDp < 840) evidence?.close(); flush(); Drawer(this).come() } }

@SuppressLint("ViewConstructor")
internal class Drawer(private val app: MainActivity) : FrameLayout(app) {
    var open = false; private set
    private val d = resources.displayMetrics.density; private val list = app.column(); private var turn = 0
    private val t = Moving(this, Role.PANEL, .003, 0.0) { v -> val a = v.toFloat(); alpha = a.coerceIn(0f, 1f); translationX = -(1 - a) * (width + 22 * d) * if (layoutDirection == LAYOUT_DIRECTION_RTL) -1 else 1 }
    val search: EditText = app.field("Search notes, papers and ink", "").apply { background = app.round(app.colors.inset, 27); setPadding(app.dp(20), 0, app.dp(20), 0); gravity = Gravity.CENTER_VERTICAL; setSingleLine(); textSize = 15f; imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
    init {
        accessibilityPaneTitle = "Library"; background = app.round(app.colors.surface, 29, if (app.settings.night) app.colors.rule else null); elevation = app.dp(10).toFloat(); clipToOutline = true; val tone = if (app.settings.night) 0xff000000.toInt() else 0xff203751.toInt(); outlineAmbientShadowColor = tone; outlineSpotShadowColor = tone
        val c = app.column().apply { setPadding(app.dp(14), app.dp(14), app.dp(14), app.dp(10)) }; c.addView(search, LinearLayout.LayoutParams(FILL, app.dp(54)))
        c.addView(ScrollView(app).apply { isVerticalScrollBarEnabled = false; addView(list) }, LinearLayout.LayoutParams(FILL, 0, 1f).apply { topMargin = app.dp(8) })
        val foot = app.row().apply { gravity = Gravity.CENTER_VERTICAL }; fun way(n: String, go: () -> Unit) = app.button(n) { leave(); go() }.apply { setTextColor(app.colors.accent); minWidth = 0; minimumWidth = 0; setPadding(app.dp(6), 0, app.dp(6), 0); maxLines = 1; setAutoSizeTextTypeUniformWithConfiguration(11, (15 * resources.configuration.fontScale).toInt().coerceAtLeast(12), 1, android.util.TypedValue.COMPLEX_UNIT_DIP) }
        app.creationAnchor = way("New") { }.apply { tag = "new"; setOnClickListener { app.creationPalette(this) } }; foot.addView(app.creationAnchor, LinearLayout.LayoutParams(0, app.dp(48), 1f)); foot.addView(way("Everything") { app.library(search.text.toString().trim()) }, LinearLayout.LayoutParams(0, app.dp(48), 1.5f)); foot.addView(way("Home") { app.home() }, LinearLayout.LayoutParams(0, app.dp(48), 1f)); c.addView(foot, LinearLayout.LayoutParams(FILL, WRAP).apply { topMargin = app.dp(4) }); addView(c, LayoutParams(FILL, FILL))
        search.doAfterTextChanged { look(it.toString().trim()) }; search.setOnEditorActionListener { _, _, _ -> val q = search.text.toString().trim(); if (q.isNotEmpty()) { leave(); app.library(q) }; true }
    }
    fun come() {
        layoutDirection = app.reading; val stage = app.panelStage; val phone = stage.width < 550 * d; val top = app.dp(if (phone) 128 else 89); app.drawer = this; open = true
        stage.addView(this, LayoutParams(min(app.dp(322), stage.width - app.dp(24)), min(app.dp(445), stage.height - top - app.dp(15)), if (app.reading == LAYOUT_DIRECTION_RTL) Gravity.RIGHT else Gravity.LEFT).apply { leftMargin = app.dp(12); rightMargin = app.dp(12); topMargin = top }); t.jump(0.0); t.to(1.0); look("")
    }
    fun leave() { if (!open) return; open = false; if (app.drawer === this) app.drawer = null; if (app.creationAnchor?.tag == "new") app.creationAnchor = null; if (search.hasFocus()) { (app.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(windowToken, 0); search.clearFocus() }; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS; t.to(0.0) { (parent as? ViewGroup)?.removeView(this) } }
    override fun dispatchTouchEvent(e: MotionEvent) = open && super.dispatchTouchEvent(e)
    @SuppressLint("ClickableViewAccessibility") override fun onTouchEvent(e: MotionEvent) = true
    private fun look(q: String) {
        val mine = ++turn
        app.work({ if (mine != turn) null else if (q.isEmpty()) app.homeData().recent.map { Row(it.doc.id, it.doc.title, it.doc.kind, it.doc.project, ago(it.stamp), null) } else app.store.search(q, 12).map { h -> Row(h.doc.id, h.doc.title, h.doc.kind, h.doc.project, null, h.page) } }, { if (mine == turn) { list.removeAllViews(); list.addView(app.label("The library could not be read. Your notes are unchanged.", 14, app.colors.danger).apply { setPadding(app.dp(8), app.dp(12), app.dp(8), 0) }) } }) { rows ->
            if (rows == null || mine != turn || !open) return@work; list.removeAllViews()
            if (rows.isEmpty()) { list.addView(app.label(if (q.isEmpty()) "What you write will be here." else "Nothing here says “$q”.", 15, app.colors.soft, true).apply { setPadding(app.dp(8), app.dp(14), app.dp(8), 0) }); return@work }
            for (r in rows) list.addView(row(r), LinearLayout.LayoutParams(FILL, WRAP)); if (q.isNotEmpty()) list.announceForAccessibility("${rows.size} found")
        }
    }
    private class Row(val id: String, val title: String, val kind: Kind, val project: String, val time: String?, val page: Int?)
    private fun row(r: Row): View {
        val here = r.id == app.doc.id; val v = app.row().apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = app.dp(56); setPadding(app.dp(8), app.dp(6), app.dp(8), app.dp(6)); background = app.round(if (here) app.colors.selected else 0, 14); isFocusable = true; isSelected = here; buttonRole(); gives(.98f) }
        v.addView(ImageView(app).apply { setImageDrawable(BookCover(clothFor(r.project), 3 * d, d)) }, LinearLayout.LayoutParams(app.dp(22), app.dp(30)))
        val words = app.column().apply { setPadding(app.dp(12), 0, 0, 0) }; words.addView(app.label(r.title.ifBlank { "Untitled" }, 15, app.colors.ink, true).apply { trimLine() }, LinearLayout.LayoutParams(FILL, WRAP)); val under = listOfNotNull(when (r.kind) { Kind.PDF -> "Paper"; Kind.DRAFT -> "Draft"; Kind.CANVAS -> "Canvas"; else -> "Note" }, r.project.takeIf { it != "Inbox" }, r.time, r.page?.let { "p. ${it + 1}" }).joinToString("  ·  "); words.addView(app.label(under, 12, app.colors.soft).apply { trimLine() }, LinearLayout.LayoutParams(FILL, WRAP)); v.addView(words, LinearLayout.LayoutParams(0, WRAP, 1f))
        v.contentDescription = "${r.title}. $under" + if (here) ". Open now" else ""; v.setOnClickListener { leave(); if (here) { app.rooms.go(Room.WRITE); r.page?.let { p -> if (!app.textMode && p != app.page) app.open(app.doc, p) } } else app.saved { app.work({ app.store.get(r.id)?.takeUnless { it.deleted } }) { now -> if (now == null) app.notice("That note is no longer here.") else app.open(now, r.page) } } }; return v
    }
}

/** A short word about something that is done, inside Folio and above the shelf. It leaves by itself; what needs an answer or went wrong is never said this way only. */
internal fun MainActivity.say(words: String, way: String? = null, go: () -> Unit = {}) {
    if (!staged || panelStage.width == 0) { android.widget.Toast.makeText(this, words, android.widget.Toast.LENGTH_SHORT).show(); return }; said?.let { (it.parent as? ViewGroup)?.removeView(it) }
    val v = row().apply { gravity = Gravity.CENTER_VERTICAL; background = round(colors.surface, 24, if (settings.night) colors.rule else null); elevation = dp(8).toFloat(); minimumHeight = dp(48); setPadding(dp(20), 0, dp(if (way == null) 20 else 6), 0); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    v.addView(label(words, 14, colors.ink).apply { maxLines = 3 }, LinearLayout.LayoutParams(WRAP, WRAP)); said = v; var gone = false; val rise = 12 * resources.displayMetrics.density
    val t = Moving(v, Role.FADE, .004, 0.0) { x -> v.alpha = x.toFloat().coerceIn(0f, 1f); v.translationY = ((1 - x) * rise).toFloat() }
    fun leave() { if (gone) return; gone = true; if (said === v) said = null; t.to(0.0) { (v.parent as? ViewGroup)?.removeView(v) } }
    if (way != null) v.addView(button(way) { if (!gone) { leave(); go() } }.apply { setTextColor(colors.accent); typeface = Typeface.create(Typeface.DEFAULT, 600, false) }, LinearLayout.LayoutParams(WRAP, dp(48)))
    v.layoutDirection = reading; panelStage.addView(v, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(if (textMode || collapsed) 108 else 116); marginStart = dp(16); marginEnd = dp(16) }); t.jump(0.0); t.to(1.0)
    // Someone who needs longer to read, or reaches it another way, gets that time.
    val time = getSystemService(AccessibilityManager::class.java).getRecommendedTimeoutMillis(if (way == null) 2200 else 5000, AccessibilityManager.FLAG_CONTENT_TEXT or if (way == null) 0 else AccessibilityManager.FLAG_CONTENT_CONTROLS); v.postDelayed({ leave() }, time.toLong())
}
