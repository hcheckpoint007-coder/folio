package folio.ink

import folio.Point
import kotlin.math.max
import kotlin.math.min

/**
 * The rules behind the focus writing strip: a magnified view of one area of a line. Ink written in
 * the strip goes into the page's single stroke stream through [Window.toPage]; nothing is kept in
 * strip coordinates. The window moves only between contacts, never during one, and never for a dot
 * or a correction written back over earlier ink.
 */
object FocusStrip {
    /** The page area the strip shows, in page units. */
    data class Window(val left: Float, val top: Float, val width: Float, val height: Float) {
        val right get() = left + width
        val bottom get() = top + height
        /** A point in the strip view, `viewWidth` pixels wide, to page units. Exact inverse of [toView]. */
        fun toPage(x: Float, y: Float, viewWidth: Float): Point {
            val scale = viewWidth / width
            return Point(left + x / scale, top + y / scale)
        }
        fun toView(x: Float, y: Float, viewWidth: Float): Point {
            val scale = viewWidth / width
            return Point((x - left) * scale, (y - top) * scale)
        }
    }

    /** The writable part of the page. `height` is null for an unbounded canvas. */
    data class Page(val left: Float, val right: Float, val height: Float?, val spacing: Float)

    enum class Step { STAY, SHIFT, NEXT_LINE, PAGE_END }
    data class Advance(val step: Step, val window: Window)

    /** Where the strip starts for a line whose top is at `top`. */
    fun start(page: Page, top: Float, width: Float): Window =
        Window(page.left, top, min(width, page.right - page.left), page.spacing)

    /** Moves to the start of the next line, or reports the end of the page without moving. */
    fun nextLine(window: Window, page: Page): Advance {
        val next = Window(page.left, window.top + page.spacing, window.width, window.height)
        return if (page.height != null && next.bottom > page.height) Advance(Step.PAGE_END, window)
        else Advance(Step.NEXT_LINE, next)
    }

    /**
     * Called once a contact has ended. `written` is that stroke's extent on the page; `before` is the
     * right edge of the ink already written in this window, or null for none.
     */
    fun afterContact(window: Window, written: Box, before: Float?, page: Page, auto: Boolean): Advance {
        if (!auto) return Advance(Step.STAY, window)
        val dot = written.width < .15f * window.height && written.height < .15f * window.height
        if (dot) return Advance(Step.STAY, window)
        val correction = before != null && written.right < before - .1f * window.width
        if (correction) return Advance(Step.STAY, window)
        if (written.right < window.left + .8f * window.width) return Advance(Step.STAY, window)
        if (window.right >= page.right - .5f) return nextLine(window, page)
        // Keep the last few letters in view at the left so the line reads on.
        val left = min(max(window.left, written.right - .2f * window.width), page.right - window.width)
        return Advance(Step.SHIFT, window.copy(left = left))
    }
}
