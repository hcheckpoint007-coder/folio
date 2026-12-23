package studio.folio.tablet

import folio.research.gist
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toDrawable
import folio.*
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import kotlin.math.abs

/*
 * Home: where Folio opens. What you were doing, what is worth doing today, a way to start, and your projects as books.
 * Everything on it is read from the library on this tablet. It makes nothing up: a card without something behind it is left out.
 */

/** Cloth colours. A project keeps its own everywhere, worked out from its name, so every device shows the same. */
private val cloths = intArrayOf(0xff27447f.toInt(), 0xff7a2e3a.toInt(), 0xff2f5d50.toInt(), 0xff8a5a1f.toInt(), 0xff54407f.toInt(), 0xff1f5f73.toInt(), 0xff6b4a3a.toInt(), 0xff4d5b2a.toInt())
internal fun clothFor(project: String): Int = if (project.equals("Inbox", true)) 0xff5b6473.toInt() else cloths[abs(project.lowercase().fold(7) { h, c -> h * 31 + c.code }) % cloths.size]

/** A bound book, small: flat cloth and a darker spine. It tells projects apart at a glance and takes no more room than that. */
internal class BookCover(private val cloth: Int, private val radius: Float, private val unit: Float) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(c: Canvas) {
        val b = RectF(bounds); p.shader = null; p.color = cloth; c.drawRoundRect(b, radius, radius, p)
        val save = c.save(); c.clipRect(b.left, b.top, b.left + unit * 5, b.bottom); p.color = ColorUtils.blendARGB(cloth, Color.BLACK, .26f); c.drawRoundRect(b, radius, radius, p); c.restoreToCount(save)
    }
    override fun getOutline(o: android.graphics.Outline) = o.setRoundRect(bounds, radius)
    override fun setAlpha(a: Int) { p.alpha = a }
    override fun setColorFilter(f: ColorFilter?) { p.colorFilter = f }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal class HomeItem(val doc: Doc, val stamp: Long)
/** The page to show of a document: the one last open if something is on it, otherwise the one with the most writing. */
internal fun MainActivity.faceOf(d: Doc): Int {
    val last = prefs.getInt("page.${d.id}", 0).coerceIn(0, d.pages - 1)
    if (d.kind == Kind.PDF || d.strokes.isEmpty() || d.strokes.any { it.page == last }) return last
    return d.strokes.groupingBy { it.page }.eachCount().maxBy { it.value }.key.coerceIn(0, d.pages - 1)
}
internal fun ago(stamp: Long): String { val now = System.currentTimeMillis(); return if (now - stamp < DateUtils.MINUTE_IN_MILLIS) "Just now" else DateUtils.getRelativeTimeSpanString(stamp, now, DateUtils.MINUTE_IN_MILLIS).toString() }
internal class HomeData(val recent: List<HomeItem>, val projects: List<Pair<String, Int>>, val cards: Int, val tasks: Int, val reading: Int)

/** Runs on the worker. */
internal fun MainActivity.homeData(): HomeData {
    val all = store.gallery(GalleryFilter()); val blank = prefs.getString("draft.untouched", null)
    val recent = ArrayList<HomeItem>()
    for (e in all.entries.sortedByDescending { it.stamp }) {
        if (recent.size == 11) break
        if (e.id == blank) continue
        val d = store.getWhole(e.id) ?: continue
        if (d.strokes.isEmpty() && d.text.isBlank() && d.pdfHash == null) continue
        recent += HomeItem(d, e.stamp)
    }
    val drafts = store.gallery(GalleryFilter(kind = Kind.DRAFT)).entries.sortedByDescending { it.stamp }.take(40).mapNotNull { store.getWhole(it.id) }
    return HomeData(recent, all.projects.take(12).map { it to store.gallery(GalleryFilter(project = it)).entries.size }, dueCards().size,
        drafts.sumOf { d -> d.text.lineSequence().count { it.trimStart().startsWith("- [ ] ") } }, store.gallery(GalleryFilter(scope = GalleryScope.READING)).entries.size)
}

private val Kind.word get() = when (this) { Kind.NOTE -> "Handwriting"; Kind.DRAFT -> "Draft"; Kind.PDF -> "Paper"; Kind.CANVAS -> "Canvas" }

/** The first words of a document, as someone would read them: no marks, no links, nothing the page itself does not say. */
private fun opening(d: Doc): String = when (d.kind) {
    Kind.PDF -> listOfNotNull(d.source?.author?.ifBlank { null }, d.source?.date?.ifBlank { null }, "${d.pages} ${if (d.pages == 1) "page" else "pages"}").joinToString(", ")
    else -> d.gist() ?: (if (d.text.isNotBlank()) d.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.take(4).joinToString(" ") else d.strokes.sortedBy { it.order }.map { it.transcript }.filter { it.isNotBlank() }.distinct().take(3).joinToString(". "))
        .let(::readable).take(260)
}

/**
 * The desk: the date, where you were, what else you had open, and your projects. One quiet page, ruled like a contents
 * page. Everything on it is read from the library, and it makes nothing up.
 */
@SuppressLint("SetTextI18n")
internal fun MainActivity.home(): Unit = saved {
    endInkSession()
    if (librarySheet?.isShowing == true) return@saved
    val stage = FrameLayout(this).apply { accessibilityPaneTitle = "Home"; setBackgroundColor(colors.desk) }
    val page = column()
    val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true; clipToPadding = false; addView(page) }
    stage.addView(scroll, FrameLayout.LayoutParams(FILL, FILL))
    val menu = surfacePanel(stage, false)
    librarySheet = menu
    val config = resources.configuration; val large = config.fontScale >= 1.5f
    val wide = config.screenWidthDp >= 840 && !large; val middle = config.screenWidthDp >= 600 && !large
    val edge = dp(if (wide) Space.PAGE else if (middle) Space.XXL else 20)
    page.setPadding(edge, dp(if (wide) 28 else Space.L), edge, dp(Space.PAGE))
    fun leave(then: () -> Unit) { menu.dismiss(); then() }
    fun line() = View(this).apply { setBackgroundColor(colors.rule) }
    fun LinearLayout.space(v: Int) = mount(View(this@home), 1, dp(v))
    fun LinearLayout.heading(text: String, more: String? = null, action: () -> Unit = {}) {
        mount(row().apply { minimumHeight = dp(44)
            mount(label(text, Scale.ROW, colors.ink, true).apply { isAccessibilityHeading = true }, 0, WRAP, 1f)
            if (more != null) mount(button(more, action = action).apply { textSize = Scale.SMALL.toFloat(); setPadding(dp(Space.S), 0, 0, 0) }) }, FILL)
        mount(line(), FILL, 1)
    }

    // ---- The head stands where the page has its own, and the capsule in its middle searches
    val back = Ring(this, "Back to “${doc.title.ifBlank { "Untitled" }}”", Sign.BACK) { menu.dismiss() }; val fresh = Ring(this, "New note", Sign.PLUS) { leave { quickCreate() } }.apply { setOnLongClickListener { creationPalette(this); true } }
    val seek = Glass(this, folio.design.Glass.Surface.NAVIGATION).apply { contentDescription = "Search library"; isClickable = true; isFocusable = true; buttonRole(); setOnClickListener { leave { library() } }
        addView(label("Search notes and papers", Scale.CONTROL, colors.soft).apply { trimLine(); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), 0, dp(20), 0); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; setCompoundDrawablesRelative(SignDrawable(Sign.FIND, colors.soft, dp(20)).apply { setBounds(0, 0, dp(20), dp(20)) }, null, null, null); compoundDrawablePadding = dp(10) }, FrameLayout.LayoutParams(FILL, FILL)) }
    val crown = Crown(this, back, seek, listOf(Ring(this, "Settings", Sign.GEAR) { folioSettings() }, fresh)); stage.addView(crown, FrameLayout.LayoutParams(FILL, WRAP))
    page.setPadding(edge, crown.tall(panelStage.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) + dp(if (wide) 18 else 10), edge, dp(Space.PAGE))

    // ---- The date, and what you came to do
    val now = Date(); val masthead = column()
    masthead.mount(label(java.text.SimpleDateFormat("EEEE", java.util.Locale.getDefault()).format(now), if (wide) Scale.DISPLAY else Scale.PAGE, colors.ink, true).apply { isAccessibilityHeading = true })
    masthead.mount(label(DateFormat.getDateInstance(DateFormat.LONG).format(now), Scale.SMALL, colors.soft)); page.mount(masthead, FILL)

    // ---- Ways to begin: one ruled line, not four boxes
    page.space(if (wide) Space.XL else Space.L); page.mount(line(), FILL, 1)
    val starts = listOf(Triple("Handwriting", Sign.PEN, Doc(title = "Quick note", kind = Kind.NOTE)), Triple("Draft", Sign.TEXT, Doc(title = "Untitled", kind = Kind.DRAFT)), Triple("Canvas", Sign.SHAPES, Doc(title = "Canvas", kind = Kind.CANVAS)), Triple("Open a PDF", Sign.BOOK, null), Triple("Research", Sign.FIND, null))
    val across = if (middle) 5 else if (large) 1 else 2; var group = row()
    starts.forEachIndexed { i, (name, sign, fresh) ->
        if (i % across == 0) { group = row(); page.mount(group, FILL) }
        group.mount(signed(button(name) { if (name == "Research") leave { research() } else if (fresh == null) leave { pick(false) } else leave { startFrom(fresh.copy(localOnly = doc.localOnly)) } }, sign, colors.soft).apply {
            gravity = Gravity.CENTER_VERTICAL; setTextColor(colors.ink); typeface = Typeface.DEFAULT; minHeight = dp(52); compoundDrawablePadding = dp(Space.M); setPadding(dp(if (i % across == 0) Space.XS else Space.L), 0, dp(Space.M), 0) }, 0, WRAP, 1f)
    }
    page.mount(line(), FILL, 1)

    val body = (if (wide) row() else column()).apply { isBaselineAligned = false; gravity = Gravity.TOP }
    page.space(if (wide) Space.XXL else Space.XL); page.mount(body, FILL)
    val main = column(); val aside = column()
    body.addView(main, if (wide) LinearLayout.LayoutParams(0, WRAP, 1.7f) else LinearLayout.LayoutParams(FILL, WRAP))
    body.addView(aside, if (wide) LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(56) } else LinearLayout.LayoutParams(FILL, WRAP).apply { topMargin = dp(Space.XXL) })

    work({ homeData() }, failure = { if (menu.isShowing) main.mount(label("Your library is here, but this page could not be read.", Scale.BODY, colors.soft)) }) { data ->
        if (!menu.isShowing || librarySheet !== menu) return@work
        val pictures = ArrayList<Pair<ImageView, () -> Bitmap>>()
        fun openFrom(card: View, picture: ImageView, d: Doc) {
            val at = faceOf(d)
            work({ store.get(d.id)?.takeUnless { it.deleted } }) { now ->
                if (now == null) return@work notice("That note is no longer here.")
                growInto(stage, scroll, picture, menu) { shown -> open(now, at) { shown() } }
            }
            card.isEnabled = false
        }
        fun described(item: HomeItem, time: Boolean = true) = listOfNotNull(item.doc.kind.word, item.doc.project.takeIf { it != "Inbox" }, if (time) ago(item.stamp) else null).joinToString("  ·  ")
        // A page is shown as the page it is: upright, with a hairline round it.
        fun picture(item: HomeItem, w: Int, h: Int, near: Float = 1f) = ImageView(this).apply {
            scaleType = ImageView.ScaleType.MATRIX; background = round(settings.paperColor(item.doc.kind), 3, colors.rule); clipToOutline = true; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            foreground = round(0, 3, colors.rule); tag = near; pictures += this to { preview(item.doc, faceOf(item.doc), w, h) }
        }

        // ---- Where you were
        val first = data.recent.firstOrNull()
        if (first != null) {
            val card = row().apply { gravity = Gravity.TOP; contentDescription = "Continue ${first.doc.title}. ${described(first)}" }
            val tall = if (wide) 236 else if (middle) 196 else 148; val image = picture(first, 560, 728)
            card.mount(image.apply { elevation = dp(2).toFloat() }, dp(tall * 10 / 13), dp(tall))
            val words = column().apply { setPadding(dp(if (middle) 28 else Space.L), 0, dp(Space.S), 0) }
            words.mount(label("Continue", Scale.CAPTION, colors.accent).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
            words.mount(label(first.doc.title, if (middle) Scale.PAGE else Scale.TITLE, colors.ink, true).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(Space.XS), 0, dp(Space.XS)) }, FILL)
            words.mount(label(described(first), Scale.SMALL, colors.soft).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, FILL)
            opening(first.doc).takeIf { it.isNotBlank() && it != first.doc.title }?.let { words.mount(label(it, Scale.BODY, colors.ink, true).apply { maxLines = if (wide) 4 else 3; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(Space.M), 0, 0) }, FILL) }
            card.mount(words, 0, WRAP, 1f)
            card.clickable { openFrom(card, image, first.doc) }; main.mount(card, FILL)
            // Opening goes back to the last position as always; a recap is only ever asked for.
            if (catchUpAvailable(first.doc.id)) main.mount(button("Catch me up") { leave { catchUp(first.doc.id) } }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, WRAP)
        } else {
            main.mount(label("A quiet place to think", Scale.PAGE, colors.ink, true), FILL)
            main.mount(label("Write by hand, read a paper, or start a draft. Everything stays on this tablet until you decide otherwise.", Scale.BODY, colors.soft).apply { setPadding(0, dp(Space.S), 0, dp(Space.M)) }, FILL)
            main.mount(button("Look around with a sample") { leave { samples() } }.apply { setPadding(0, 0, dp(Space.M), 0) })
        }

        // ---- What else was open
        val rest = data.recent.drop(1).take(if (wide) 7 else 5)
        if (rest.isNotEmpty()) {
            main.space(Space.XXL); main.heading("Recent", "All documents") { leave { library() } }
            rest.forEachIndexed { i, item ->
                val entry = row().apply { minimumHeight = dp(64); setPadding(dp(Space.XS), dp(Space.S), dp(Space.XS), dp(Space.S)); contentDescription = "${item.doc.title}. ${described(item)}" }
                // At this size a whole page is a blank; its first lines, nearer, can be told apart.
                val image = picture(item, 420, 546, 2.1f)
                entry.mount(image, dp(44), dp(49))
                val names = column().apply { setPadding(dp(Space.L), 0, dp(Space.M), 0) }
                names.mount(label(item.doc.title, Scale.BODY, colors.ink).apply { trimLine() }, FILL)
                names.mount(label(described(item, false), Scale.CAPTION, colors.soft).apply { trimLine() }, FILL)
                entry.mount(names, 0, WRAP, 1f); entry.mount(label(ago(item.stamp), Scale.CAPTION, colors.soft))
                entry.clickable { openFrom(entry, image, item.doc) }; main.mount(entry, FILL)
                if (i < rest.lastIndex) main.mount(line(), FILL, 1)
            }
        }

        // ---- Waiting for you, only when something is
        val waiting = listOfNotNull(
            if (data.cards > 0) Waiting(Sign.CARDS, "${data.cards} ${if (data.cards == 1) "card" else "cards"} to review") { reviewDue() } else null,
            if (data.tasks > 0) Waiting(Sign.CHECK, "${data.tasks} open ${if (data.tasks == 1) "task" else "tasks"}") { leave { reviewQueuePanel() } } else null,
            if (data.reading > 0) Waiting(Sign.BOOK, "${data.reading} in the reading queue") { leave { library("", -1, "Reading queue") } } else null)
        fun item(view: View, last: Boolean) { aside.mount(view, FILL); if (!last) aside.mount(line(), FILL, 1) }
        if (waiting.isNotEmpty()) {
            aside.heading("Waiting for you")
            waiting.forEachIndexed { i, w -> item(signed(button(w.title) { w.action() }, w.sign, colors.soft).apply { gravity = Gravity.CENTER_VERTICAL; setTextColor(colors.ink); typeface = Typeface.DEFAULT; textSize = Scale.BODY.toFloat(); minHeight = dp(52); setPadding(dp(Space.XS), 0, 0, 0) }, i == waiting.lastIndex) }
            aside.space(Space.XXL)
        }
        if (data.projects.isNotEmpty()) {
            val shown = data.projects.take(if (wide) 9 else 6)
            aside.heading("Projects")
            shown.forEachIndexed { i, (name, count) ->
                item(row().apply {
                    minimumHeight = dp(52); setPadding(dp(Space.XS), dp(6), dp(Space.XS), dp(6)); contentDescription = "Project $name, $count ${if (count == 1) "document" else "documents"}"
                    mount(View(this@home).apply { background = BookCover(clothFor(name), dp(3).toFloat(), dp(1).toFloat()) }, dp(24), dp(32))
                    mount(label(name, Scale.BODY, colors.ink).apply { trimLine(); setPadding(dp(Space.L), 0, dp(Space.S), 0) }, 0, WRAP, 1f); mount(label("$count", Scale.SMALL, colors.soft))
                    clickable { leave { library("", -1, "All documents", name) } }
                }, i == shown.lastIndex)
            }
            if (data.projects.size > shown.size) aside.mount(button("All projects") { leave { library() } }.apply { textSize = Scale.SMALL.toFloat(); setPadding(dp(Space.XS), 0, dp(Space.M), 0) })
        }
        Motion.arrive(body, dy = dp(8).toFloat())

        // Pictures arrive one at a time, behind any save, and fade in.
        fun next(i: Int) {
            val (view, make) = pictures.getOrNull(i) ?: return
            work(make, failure = { if (menu.isShowing) next(i + 1) }) { image ->
                if (!menu.isShowing) return@work
                view.setImageBitmap(image)
                fun fit() { if (view.width > 0) view.imageMatrix = android.graphics.Matrix().apply { val near = view.tag as? Float ?: 1f; val s = view.width * near / image.width; setScale(s, s); if (near > 1f) postTranslate(-view.width * (near - 1f) * .04f, -view.height * (near - 1f) * .04f) } }
                fit(); view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fit() }
                if (!Motion.still) { Moving(view, folio.motion.Role.FADE, .004) { view.imageAlpha = (it * 255).toInt().coerceIn(0, 255) }.to(1.0) }
                next(i + 1)
            }
        }
        next(0)
    }
    menu.show()
}
private class Waiting(val sign: Sign, val title: String, val action: () -> Unit)

private fun MainActivity.newButton(action: () -> Unit) = primary("New", action).apply {
    contentDescription = "New quick note in Inbox"; setPadding(dp(18), dp(4), dp(22), dp(4))
    setCompoundDrawablesRelative(SignDrawable(Sign.PLUS, currentTextColor, dp(20), 2.2f).apply { setBounds(0, 0, dp(20), dp(20)) }, null, null, null); compoundDrawablePadding = dp(6)
}

/** The page grows out of its picture, to the place where the note opens behind it meanwhile. Then the picture gives way to the page. */
private fun MainActivity.growInto(stage: FrameLayout, content: View, picture: ImageView, menu: Full, start: (() -> Unit) -> Unit) {
    val image = (picture.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
    if (Motion.still || image == null) { start {}; menu.dismiss(); return }
    val at = IntArray(2); val base = IntArray(2); picture.getLocationInWindow(at); stage.getLocationInWindow(base); val x = (at[0] - base[0]).toFloat(); val y = (at[1] - base[1]).toFloat()
    var opened = false; menu.held = true
    // A draft has no page of its own size. Its picture takes the width of the window.
    fun page(): RectF? { if (!opened) return null; if (textMode || !sheet.isLaidOut) return RectF(); val a = IntArray(2); val b = IntArray(2); sheet.getLocationOnScreen(a); stage.getLocationOnScreen(b); val p = sheet.screenPoint(0f, 0f); val q = sheet.screenPoint(PAGE_WIDTH, 0f); return RectF(p.x, p.y, q.x, p.y + (q.x - p.x) * image.height / image.width).apply { offset((a[0] - b[0]).toFloat(), (a[1] - b[1]).toFloat()) } }
    Unfold(this, stage, image, RectF(x, y, x + picture.width, y + picture.height), ::page, { p -> content.alpha = (1f - p * 2.2f).coerceIn(0f, 1f) }) { menu.held = false; if (menu.isShowing) menu.dismiss() }.go()
    start { opened = true }
    // Never leave a picture in front of the page, whatever happens behind it.
    stage.postDelayed({ menu.held = false; if (menu.isShowing) menu.dismiss() }, 1600)
}
