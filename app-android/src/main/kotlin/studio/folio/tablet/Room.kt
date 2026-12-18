package studio.folio.tablet

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.widget.ImageView
import folio.Kind
import folio.Stroke
import folio.ink.MakeRoom
import folio.ink.box
import kotlin.math.max
import kotlin.math.roundToInt

private const val MOVED_TINT = 0xff2f6fd6.toInt()
private const val BLOCKED_TINT = 0xffc8402f.toInt()

/**
 * Opens or closes space above selected handwriting. Shows the page as it would be, with the ink
 * that moves in blue and anything in the way in red, and applies nothing until the person agrees.
 * One edit, so one undo restores the exact original.
 */
internal fun MainActivity.makeRoom(items: List<Stroke>) {
    if (textMode || items.isEmpty()) return
    if (doc.kind == Kind.PDF || doc.pdfHash != null) {
        notice("PDF pages keep their layout. Make room works on notes and canvases.")
        return
    }
    val origin = doc
    val here = page
    val selected = items.map { it.id }.toSet()
    val finite = origin.kind != Kind.CANVAS
    val height: Float? = if (finite) pageHeight else null
    val step = settings.ruleSpacing.coerceIn(8, 96).toFloat()
    var lines = 1
    var scope = MakeRoom.Scope.SELECTION_AND_BELOW
    var dialog: AlertDialog? = null
    val picture = ImageView(this).apply {
        adjustViewBounds = true
        scaleType = ImageView.ScaleType.FIT_CENTER
        maxHeight = dp(300)
        background = round(android.graphics.Color.WHITE, 8, colors.rule)
        setPadding(dp(1), dp(1), dp(1), dp(1))
        contentDescription = "Preview after the change. Blue ink moves. Red ink is in the way."
    }
    val summary = label("", 15)
    val warning = label("", 14, BLOCKED_TINT)
    val amount = label("", 15).apply { minWidth = dp(120); gravity = android.view.Gravity.CENTER }
    lateinit var close: android.view.View
    lateinit var open: android.view.View
    lateinit var below: android.widget.TextView
    lateinit var only: android.widget.TextView
    fun plan() = MakeRoom.plan(origin.strokes, here, selected, lines * step, scope, height)

    fun preview(plan: MakeRoom.Plan) {
        val onPage = origin.strokes.filter { it.page == here }
        val after = onPage.map { s ->
            val moved = if (s.id in plan.moved) s.copy(dy = s.dy + plan.delta) else s
            when (s.id) {
                in plan.collisions, in plan.overflow -> moved.copy(color = BLOCKED_TINT)
                in plan.moved -> moved.copy(color = MOVED_TINT)
                else -> moved
            }
        }
        // Show the lines around the change at a readable size, not the whole page.
        val boxes = after.mapNotNull { it.box() }
        if (boxes.isEmpty()) return
        val movedBottom = after.filter { it.id in plan.moved }.mapNotNull { it.box()?.bottom }.maxOrNull() ?: plan.cut
        var top = minOf(plan.cut, plan.cut + plan.delta) - 4 * step
        var bottom = movedBottom + 2 * step
        if (bottom - top < 8 * step) bottom = top + 8 * step
        if (height != null) { top = top.coerceAtLeast(0f); bottom = bottom.coerceAtMost(height) }
        val left = boxes.minOf { it.left } - 24f
        val right = boxes.maxOf { it.right } + 24f
        val area = RectF(if (height != null) left.coerceAtLeast(0f) else left, top,
            if (height != null) right.coerceAtMost(PAGE_WIDTH) else right, bottom)
        if (area.isEmpty) return
        val bitmap = after.raster(area)
        // Tint the band that opens (or closes), behind nothing: the ink stays on top of it.
        val ratio = bitmap.width / area.width()
        val band = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        Canvas(band).apply {
            drawColor(android.graphics.Color.WHITE)
            val y0 = (minOf(plan.cut, plan.cut + plan.delta) - area.top) * ratio
            val y1 = (maxOf(plan.cut, plan.cut + plan.delta) - area.top) * ratio
            drawRect(0f, y0, bitmap.width.toFloat(), y1, Paint().apply {
                color = if (plan.delta >= 0) 0x262f6fd6 else 0x26c8402f
            })
            drawBitmap(bitmap, 0f, 0f, Paint().apply {
                xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.MULTIPLY)
            })
        }
        bitmap.recycle()
        picture.setImageBitmap(band)
    }

    fun refresh() {
        val plan = plan()
        val points = (lines * step).roundToInt()
        amount.text = when {
            lines > 0 -> "Add ${lines} ${if (lines == 1) "line" else "lines"} of space"
            lines < 0 -> "Remove ${-lines} ${if (lines == -1) "line" else "lines"} of space"
            else -> "No change"
        }
        amount.contentDescription = "${amount.text}, $points points"
        summary.text = buildString {
            append("${plan.moved.size} ${if (plan.moved.size == 1) "stroke" else "strokes"} will move.")
            append(if (scope == MakeRoom.Scope.SELECTION_AND_BELOW) " Everything below the selection moves too." else " Only the selection moves.")
        }
        warning.text = buildList {
            if (plan.overflow.isNotEmpty()) add("${plan.overflow.size} ${if (plan.overflow.size == 1) "stroke" else "strokes"} would leave the page. Add a page or use less space.")
            if (plan.collisions.isNotEmpty()) add("Red ink would overlap other ink. Use less space or select different ink.")
            if (plan.crossing.isNotEmpty()) add("${plan.crossing.size} ${if (plan.crossing.size == 1) "stroke crosses" else "strokes cross"} the line and stays where it is.")
        }.joinToString("\n")
        warning.visibility = if (warning.text.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        val room = MakeRoom.closable(origin.strokes, here, selected, scope, finite)
        close.isEnabled = (lines - 1) * step >= -room - .01f && lines - 1 >= -12
        open.isEnabled = lines < 12
        below.isSelected = scope == MakeRoom.Scope.SELECTION_AND_BELOW
        only.isSelected = scope == MakeRoom.Scope.SELECTION_ONLY
        dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = plan.possible
        preview(plan)
    }

    close = button("Less space") { lines--; if (lines == 0) lines--; refresh() }
    open = button("More space") { lines++; if (lines == 0) lines++; refresh() }
    below = button("Selection and everything below") { scope = MakeRoom.Scope.SELECTION_AND_BELOW; refresh() }
    only = button("Selection only") { scope = MakeRoom.Scope.SELECTION_ONLY; refresh() }
    // Large text stacks the controls rather than squeezing words into columns of letters.
    val large = resources.configuration.fontScale > 1.3f || resources.configuration.screenWidthDp < 560
    val reach = (if (large) column() else row()).apply {
        background = round(colors.surface, 12, colors.rule)
        mount(below); mount(only)
    }
    val stepper = if (large) column().apply {
        background = round(colors.surface, 12, colors.rule)
        mount(amount.apply { gravity = android.view.Gravity.START; setPadding(dp(12), dp(8), dp(12), 0) })
        mount(row().apply { mount(close); mount(open) })
    } else row().apply {
        background = round(colors.surface, 12, colors.rule)
        gravity = android.view.Gravity.CENTER_VERTICAL
        mount(close); mount(amount); mount(open)
    }
    val content = column().apply {
        mount(picture, FILL)
        mount(stepper)
        mount(summary, FILL)
        mount(warning, FILL)
        mount(reach)
    }
    refresh()
    dialog = dialog("Make room", content, "Apply") {
        val plan = plan()
        // The page may have changed while the preview was open: a sync, an undo, another window.
        if (doc !== origin || page != here) {
            notice("The page changed. Nothing was moved.")
            return@dialog
        }
        if (!plan.possible) return@dialog
        clearSelection()
        edit(origin.copy(strokes = MakeRoom.apply(origin.strokes, plan)))
        notice(if (plan.delta > 0) "Space added. Undo puts it back." else "Space removed. Undo puts it back.")
    }
    dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = plan().possible
}
