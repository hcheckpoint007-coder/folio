package studio.folio.tablet

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.edit
import folio.ink.pagePoints
import java.io.File
import kotlin.math.floor

/** Opens the pen check. It never touches the library: it has its own empty profile. */
internal fun MainActivity.penCheck() {
    if (this is PenCheckActivity) return
    startActivity(Intent(this, PenCheckActivity::class.java))
}

/**
 * A blank page in the real editor with the real palette, for finding where pen contacts are lost.
 *
 * It counts each stage a contact passes, from the window to ink shown on the page, and the reasons
 * a contact legitimately did not become ink. It keeps no coordinates, timings or ink beyond this
 * screen: its notes live in a scratch profile that is wiped when the check opens, resets and closes,
 * and the exported report holds counts only. Writing settings and the palette's place are copied
 * from the library so the check behaves like the person's own setup.
 */
internal class PenCheckActivity : MainActivity() {
    override val profileName = "pen-check"
    override fun libraryRoot() = File(noBackupFilesDir, "pen-check")
    private val ui = Handler(Looper.getMainLooper())
    private var board: TextView? = null
    private var cells: Cells? = null
    private var screenResult = ""
    private val tick = object : Runnable {
        override fun run() { update(); ui.postDelayed(this, 500) }
    }

    override fun onCreate(state: Bundle?) {
        if (state == null) {
            File(noBackupFilesDir, "pen-check").deleteRecursively()
            File(noBackupFilesDir, "derived/pen-check").deleteRecursively()
            copySetup(this)
        }
        PenTrace.start(detail = false)
        super.onCreate(state)
        ui.postDelayed({ attach() }, 600)
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        PenTrace.stop()
        super.onDestroy()
        if (isFinishing) {
            File(noBackupFilesDir, "pen-check").deleteRecursively()
            File(noBackupFilesDir, "derived/pen-check").deleteRecursively()
        }
    }

    private fun attach() {
        if (isFinishing || isDestroyed) return
        if (!pageReady) { ui.postDelayed({ attach() }, 300); return }
        val root = window.decorView as ViewGroup
        root.findViewWithTag<View>("pen-check")?.let { root.removeView(it) }
        val overlay = FrameLayout(this).apply { tag = "pen-check" }
        cells = Cells(this).also { overlay.addView(it, FrameLayout.LayoutParams(FILL, FILL)) }
        val text = label("", 14).apply { setPadding(dp(4), 0, dp(4), dp(4)) }
        board = text
        // Two rows when the text is large or the window narrow, so nothing is clipped.
        val wide = resources.configuration.fontScale <= 1.15f && resources.configuration.screenWidthDp >= 720
        val first = row(); val second = if (wide) first else row()
        first.mount(button("Reset") { reset() })
        first.mount(button("Hide palette") { minimize(!collapsed); update() }.apply { tag = "palette" })
        first.mount(button("Check screen") { checkScreen() })
        second.mount(button("Export counts") { exportCounts() })
        second.mount(button("Done", true) { notice("Pen check closed. Its page and counts were cleared."); finish() })
        val actions = column().apply { mount(first); if (!wide) mount(second) }
        val card = column().apply {
            background = round(colors.surface, 16, colors.rule)
            elevation = dp(6).toFloat()
            setPadding(dp(12), dp(8), dp(12), dp(4))
            accessibilityPaneTitle = "Pen check"
            val head = row().apply { gravity = Gravity.CENTER_VERTICAL }
            head.mount(label("Pen check · write anywhere, with the palette shown and hidden", 15, colors.accent), 0, WRAP, 1f)
            head.mount(button("Move card") { atTop = !atTop; place(this) }.apply {
                contentDescription = "Move the pen check card to the other edge of the screen"
            })
            mount(head, FILL)
            mount(text)
            mount(actions)
            isClickable = true
        }
        overlay.addView(card, FrameLayout.LayoutParams(WRAP, WRAP))
        root.addView(overlay, ViewGroup.LayoutParams(FILL, FILL))
        place(card)
        // Only the card takes touches. The grid draws and lets every contact through to the page.
        overlay.setOnTouchListener(null)
        ui.post(tick)
    }

    private var atTop = true

    /** Below the top controls, or above the system bar: never under either. */
    private fun place(card: View) {
        val insets = androidx.core.view.ViewCompat.getRootWindowInsets(window.decorView)
            ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        val at = IntArray(2).also(bar::getLocationInWindow)
        card.layoutParams = FrameLayout.LayoutParams(WRAP, WRAP,
            (if (atTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL).apply {
            if (atTop) topMargin = at[1] + bar.height + dp(8)
            else bottomMargin = (insets?.bottom ?: 0) + dp(12)
        }
    }

    private fun reset() {
        PenTrace.start(detail = false)
        screenResult = ""
        if (doc.strokes.isNotEmpty()) edit(doc.copy(strokes = emptyList()), record = false)
        cells?.clear()
        update()
    }

    private fun covered(): Set<Long> {
        if (!pageReady || sheet.width == 0) return emptySet()
        val view = sheet.visibleBox()
        val scale = sheet.width / view.width()
        val at = IntArray(2).also(sheet::getLocationInWindow)
        val size = dp(48).toFloat()
        val out = HashSet<Long>()
        for (s in doc.strokes) {
            if (s.page != page) continue
            // The areas the ink itself passes through, not its bounding box.
            for (p in s.pagePoints()) {
                val x = floor((at[0] + (p.x - view.left) * scale) / size).toInt()
                val y = floor((at[1] + (p.y - view.top) * scale) / size).toInt()
                out.add(x.toLong() shl 32 or (y.toLong() and 0xffffffffL))
            }
        }
        return out
    }

    private var shown: Any? = null

    private fun update() {
        val text = board ?: return
        val c = PenTrace.Stage.entries.associateWith { PenTrace.reached(it) }
        val lost = PenTrace.lost()
        // Nothing redraws unless something changed: this screen must not disturb what it measures.
        val state = listOf(c, lost, screenResult, collapsed, doc, if (pageReady) sheet.visibleBox() else null)
        if (state == shown) return
        shown = state
        text.text = buildString {
            append("Pen touches: ${c[PenTrace.Stage.WINDOW]} reached the screen, ${c[PenTrace.Stage.CANVAS]} reached the page, ")
            append("${c[PenTrace.Stage.WET]} showed live ink, ${c[PenTrace.Stage.COMMITTED]} were saved, ${c[PenTrace.Stage.DRY]} are drawn on the page\n")
            append(if (lost.isEmpty()) "Touches that did not become ink: none" else "Touches that did not become ink: " + lost.entries.joinToString(", ") { "${it.key} ${it.value}" })
            val controls = (c[PenTrace.Stage.WINDOW] ?: 0) - (c[PenTrace.Stage.CANVAS] ?: 0)
            if (controls > 0) append("\n$controls ${if (controls == 1) "touch" else "touches"} started on a control or panel, not on the page")
            val gap = (c[PenTrace.Stage.CANVAS] ?: 0) - (c[PenTrace.Stage.COMMITTED] ?: 0) - lost.values.sum()
            if (gap > 0) append("\n$gap ${if (gap == 1) "touch" else "touches"} reached the page and ${if (gap == 1) "has" else "have"} not been saved or explained yet.")
            if (screenResult.isNotEmpty()) append("\n").append(screenResult)
        }
        text.contentDescription = text.text
        (window.decorView as ViewGroup).findViewWithTag<TextView>("palette")?.text = if (collapsed) "Show palette" else "Hide palette"
        cells?.show(covered())
    }

    /** Looks at the actual pixels of the window: a draw call alone does not prove ink is visible. */
    private fun checkScreen() {
        val want = covered()
        if (want.isEmpty()) { screenResult = "Write something first, then check the screen."; update(); return }
        val decor = window.decorView
        val overlay = (decor as ViewGroup).findViewWithTag<View>("pen-check")
        overlay?.visibility = View.INVISIBLE
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        ui.postDelayed({
            PixelCopy.request(window, bitmap, { result ->
                overlay?.visibility = View.VISIBLE
                if (result != PixelCopy.SUCCESS) { bitmap.recycle(); screenResult = "The screen could not be read. Nothing is wrong with the ink."; update(); return@request }
                val paper = bitmap.getPixel(bitmap.width / 2, (bitmap.height * .02f).toInt().coerceAtLeast(1))
                val size = dp(48)
                var seen = 0
                for (key in want) {
                    val x0 = (key shr 32).toInt() * size; val y0 = key.toInt() * size
                    var found = false
                    var x = x0
                    while (!found && x < x0 + size) {
                        var y = y0
                        while (!found && y < y0 + size) {
                            if (x in 0 until bitmap.width && y in 0 until bitmap.height && differs(bitmap.getPixel(x, y), paper)) found = true
                            y += 2
                        }
                        x += 2
                    }
                    if (found) seen++
                }
                bitmap.recycle()
                screenResult = "Screen check: ink visible in $seen of ${want.size} areas that hold saved strokes."
                update()
            }, ui)
        }, 120)
    }

    private fun differs(a: Int, b: Int) =
        Math.abs(Color.red(a) - Color.red(b)) + Math.abs(Color.green(a) - Color.green(b)) + Math.abs(Color.blue(a) - Color.blue(b)) > 120

    private fun exportCounts() {
        val report = PenTrace.report() + (if (screenResult.isEmpty()) "" else screenResult + "\n") +
            "Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}\n"
        dialog("Export counts", label("This file holds the counts above, the reasons and the device model. It has no ink, coordinates, timings or note content.\n\n$report", 14), "Save file") {
            export("text/plain", "Folio pen check.txt") { it.write(report.toByteArray()) }
        }
    }

    /** The 48 dp areas that hold saved strokes, outlined so missing regions stand out. Shows only; never touched. */
    private class Cells(context: Context) : View(context) {
        private var shown: Set<Long> = emptySet()
        private val fill = Paint().apply { color = 0x332f9e5f }
        private val line = Paint().apply { color = 0x14000000; strokeWidth = 1f }
        init { isClickable = false; isFocusable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        fun show(value: Set<Long>) { if (value != shown) { shown = value; invalidate() } }
        fun clear() = show(emptySet())
        override fun onTouchEvent(event: android.view.MotionEvent?) = false
        override fun onDraw(canvas: Canvas) {
            val size = 48 * resources.displayMetrics.density
            var x = 0f
            while (x < width) { canvas.drawLine(x, 0f, x, height.toFloat(), line); x += size }
            var y = 0f
            while (y < height) { canvas.drawLine(0f, y, width.toFloat(), y, line); y += size }
            for (key in shown) {
                val cx = (key shr 32).toInt() * size; val cy = key.toInt() * size
                canvas.drawRect(cx, cy, cx + size, cy + size, fill)
            }
        }
    }

    companion object {
        private val private = Regex("(?i)token|secret|credential|peer|pair|account|key|last|split\\.|page\\.|identity")

        /** Writing and palette settings only, so the check behaves like the person's own setup. */
        fun copySetup(context: Context) {
            val real = context.getSharedPreferences("folio", Context.MODE_PRIVATE).all
            context.getSharedPreferences("folio-pen-check", Context.MODE_PRIVATE).edit {
                clear()
                for ((k, v) in real) {
                    if (private.containsMatchIn(k)) continue
                    when (v) {
                        is Boolean -> putBoolean(k, v); is Int -> putInt(k, v); is Long -> putLong(k, v)
                        is Float -> putFloat(k, v); is String -> putString(k, v)
                    }
                }
            }
        }
    }
}
